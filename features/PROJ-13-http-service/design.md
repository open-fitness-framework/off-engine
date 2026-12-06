# Design: PROJ-13 HTTP Service (Job API, OpenAPI 3.1, Gateway JWT, JWKS and Evidence Endpoints)

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- OffEngine
|   +-- validate(order)              new: everything that can reject an order without downloading
|   |                                or running a check (corrects, profile, statements, location
|   |                                form, URL rules of PROJ-12); the service calls it synchronously
|   +-- assess(order, null, jobDir)  new overload: runs in a job directory the caller owns (the
|                                    service deletes it), without the CLI's own shutdown cleanup
+-- config ConfigKey                 new settings of the service (see B)

off-engine-server (Javalin adapter, only translates)
+-- OfeServer                        builds and starts the service; graceful stop (SIGTERM)
+-- ServiceSettings                  bind address, gateway, publicBaseUrl, job limits, runner mode,
|                                    read from the configuration and checked at startup
+-- internal
    +-- auth
    |   +-- GatewayJwks              fetches and caches the gateway's JWKS (5 min, once per unknown
    |   |                            kid, last good copy kept while unreachable)
    |   +-- GatewayTokenVerifier     ES256/RS256 compact JWS with JDK crypto, iss/aud/exp/nbf with
    |   |                            60 s tolerance, non-empty sub, the role claim; reads nothing else
    |   +-- Caller                   the subject (and whether it may submit); "local" without gateway
    +-- jobs
    |   +-- Job                      one job in memory (owner, status, times, result or problem)
    |   +-- JobStore / InMemoryJobStore   jobs by id, per owner, retention
    |   +-- JobService               bounded queue, fixed workers, per-subject limit, cancel,
    |   |                            shutdown with grace period
    |   +-- Assessments              the engine call for one job (an interface so tests can block it)
    |   +-- ReportStore              the signed reports in <data>/reports/<sha256>.jws (write-once)
    +-- http
        +-- Routes                   every endpoint: jobs, report, JWKS, evidence, openapi, livez/readyz
        +-- Problems                 RFC 9457 problem JSON with a stable code
        +-- Limits                   Jetty limits: body 1 MiB, headers 16 KiB, idle 30 s, 200
        |                            connections, no server header; nosniff on every response
        +-- EvidenceFiles            serves <data>/evidence/<sha256> after re-checking its digest

off-engine-server/src/main/resources/openapi/openapi.yaml    the contract, version 0.2.0

off-engine-cli
+-- ofe serve                        reads the service settings, refuses unsafe or incomplete
                                     configurations (exit 2), logs the decisions, starts the service

off-engine-e2e
+-- JobApiIT                         starts ofe.jar as a separate process with a test gateway (JWKS
|                                    served by the test, ES256 and RS256 keys generated at run time)
|                                    and an HTTPS data server; every response is validated against
|                                    the OpenAPI document
+-- *E2EIT (BASE_URL)                public endpoints of the compose test environment

deploy/compose.test.yml               ofe with test gateway values, test publicBaseUrl,
                                      checks.runner=local, a signing key generated at container start
```

## B) Data Model

**Settings** (configuration file / environment / option; defaults). All of them are new configuration keys, so they follow the existing order file → environment → option.

| Setting | Default |
|---|---|
| `bind` / `OFE_BIND` / `--bind` | `0.0.0.0` with a gateway, `127.0.0.1` without; without a gateway only a loopback address is accepted |
| `gatewayIssuer` / `OFE_GATEWAY_ISSUER` / `--gateway-issuer` | none (no gateway) |
| `gatewayAudience` / `OFE_GATEWAY_AUDIENCE` / `--gateway-audience` | none |
| `gatewayJwksUrl` / `OFE_GATEWAY_JWKS_URL` / `--gateway-jwks-url` | none; HTTPS, plain HTTP only for a loopback host (tests) |
| `gatewayRoleClaim` / `OFE_GATEWAY_ROLE_CLAIM` / `--gateway-role-claim` | `roles` |
| `gatewayRoleValue` / `OFE_GATEWAY_ROLE_VALUE` / `--gateway-role-value` | `ofe:submit` |
| `publicBaseUrl` / `OFE_PUBLIC_BASE_URL` / `--public-base-url` | required with a gateway (HTTPS, ending with `/`); without a gateway `http://127.0.0.1:<port>/` |
| `checksRunner` / `OFE_CHECKS_RUNNER` / `--checks-runner` | `remote` (refused until PROJ-14); `local` is the explicit opt-in |
| `jobQueueSize` / `OFE_JOB_QUEUE_SIZE` | 100 queued jobs |
| `jobWorkers` / `OFE_JOB_WORKERS` | 2 jobs at a time |
| `jobsPerSubject` / `OFE_JOBS_PER_SUBJECT` | 10 queued or running jobs per subject |
| `jobRetention` / `OFE_JOB_RETENTION` | `PT24H` |
| `shutdownGracePeriod` / `OFE_SHUTDOWN_GRACE_PERIOD` | `PT30S` |

The three gateway settings come together or not at all. The issuer configuration with a signing key is required for `serve` (the service signs reports and publishes the JWKS).

**A job** (memory only, gone after a restart):
- `id`: random UUIDv4; `owner`: the token's `sub` (never shown in responses);
- `status`: `queued` → `running` → `succeeded` | `failed` | `cancelled`; `createdAt`, `startedAt`, `finishedAt`;
- on success: report id, `ArtifactRef` of the JWS (id + SHA-256 of the JWS bytes), link to the report, record counts per outcome (`earl:passed`, …) and per execution status;
- on failure: a problem `code` and the violations (`code`, JSON Pointer into the order, message).
- A finished job is forgotten after the retention; its report and evidence stay on disk.

**Files** in the data directory: `reports/<sha256>.jws` (new, write-once) and `evidence/` (PROJ-8). Per job a directory `<job directory>/<job id>` for downloads and check files, deleted at the end of the job or when it is cancelled.

**Listing cursor:** opaque (base64url of the position of the last job: creation time and id); invalid cursor or `limit` outside 1–100 → `400`.

## C) Technical Decisions
- **Validate synchronously, run asynchronously:** the engine gets a `validate` call that runs every check the assessment would run before downloading (profile, statements, location form, URL rules). The client gets `422` with violations at once, and the job only fails later for what needs the data (download failures, `BINDING_MISMATCH`).
- **Local paths are refused by the adapter** (`LOCAL_PATH_NOT_ALLOWED`) before the engine sees the order, so the service never reads server files.
- **Own JWT check with JDK crypto, no JOSE library** (stack): only ES256 and RS256; the header may name only `alg`, `kid`, `typ`; the signature is checked before any claim is looked at; the claims read are exactly `iss`, `aud`, `exp`, `nbf`, `sub` and the role claim. `exp` is required, `nbf` is checked when present. Every failure gives the same `401 UNAUTHORIZED`.
- **JWKS cache:** fetched at startup in the background (startup never waits); refreshed after 5 minutes; an unknown `kid` triggers one refresh (at most one such refresh per 30 s, so random `kid`s cannot hammer the gateway). Without any copy, job endpoints answer `503 GATEWAY_JWKS_UNAVAILABLE`; public endpoints and `/readyz` are unaffected.
- **Cancellation:** queued jobs are taken out of the queue; running jobs are interrupted (workers are virtual threads, so blocking downloads end), the job directory is deleted. A report that is signed after the cancel is never stored or shown: the job stays `cancelled`.
- **Shutdown:** `SIGTERM` closes the job API (`503 SHUTTING_DOWN`), queued jobs are cancelled at once, running jobs get the grace period, then are cancelled; then Jetty stops.
- **Limits in Jetty:** request headers 16 KiB (`431`), idle/slow client 30 s (closed), more than 200 open connections (the new one is closed), body above 1 MiB (`413`, read with a hard cap). No `Server` header, `nosniff` on every response, no CORS headers, `Cache-Control: no-store` on job resources.
- **URLs:** every `Location` and link is built from `publicBaseUrl`. The issuer JWKS is served at `/.well-known/jwks.json`, and at the issuer's path when the issuer lies under `publicBaseUrl`; a path that collides with an API path stops the start. Evidence is served at the path of `evidenceBaseUrl` below `publicBaseUrl`; each file's bytes are hashed before they are sent, a mismatch is `500 EVIDENCE_STORE_CORRUPT` and never served.
- **OpenAPI both ways:** a unit test compares the routes Javalin actually registered with the document's paths and methods; the E2E test validates every response (status, content type, body schema, required headers) against the document.

## D) Dependencies
- No new runtime packages. `off-engine-server` now depends on `off-engine-core` (engine API). Tests use Nimbus JOSE+JWT (test scope, already in the parent POM) to make tokens, and the existing test TLS helpers of `off-engine-core`.

## E) Backend Needed?
Yes, this feature is the backend: the HTTP job API of the OFE. No database: jobs live in memory (stack).

## F) Operations
- **New dependencies → health check:** the gateway JWKS; its health component `gateway-jwks` (not critical) is built by PROJ-3. This feature only keeps the cache it will read.
- **New state → `state`:** `reports/` in the existing data directory (already backed up as part of the data volume); jobs and the JWKS cache are memory only (`docs/operations.md` lists them).
- **New secrets (names only):** none. The gateway settings and `publicBaseUrl` are configuration; the test environment generates its signing key at container start.
- **Feature flag:** none (configuration decides; `flags.enabled` stays `false`).

## Decision Log
- **Gateway settings get their own names** (`gatewayIssuer`, …) | **Alternative:** reuse `issuer` | **Trade-off:** more names, but no confusion with the OFE's own issuer (PROJ-5) (2026-12-06)
- **`serve` requires the issuer configuration and a signing key** | **Alternative:** start without and answer `503` on jobs | **Trade-off:** dev and test environments must generate a key first, but a misconfigured service fails at once instead of at the first job (2026-12-06)
- **Plain HTTP for the gateway JWKS only on loopback** | **Alternative:** HTTPS only, tests with their own CA | **Trade-off:** a narrow exception for local tests; any real gateway must use HTTPS (2026-12-06)
- **`nbf` optional, `exp` required** | **Alternative:** require both | **Trade-off:** follows RFC 7519 (nbf is optional); a token without expiry is never accepted (2026-12-06)
- **Reports stored by the SHA-256 of the JWS** | **Alternative:** by report id | **Trade-off:** write-once and content-addressed like evidence; serving by report id is out of scope (2026-12-06)
- **Per-job engine call in a caller-owned job directory** | **Alternative:** let the engine create a temporary directory | **Trade-off:** one more engine overload, but the service can delete the directory on cancel and the CLI's shutdown cleanup cannot delete directories of jobs still in their grace period (2026-12-06)

## Implementation notes (factory, 2026-12-06)
- **Engine API:** `OffEngine.validate(Order)` (everything before the download: corrects, profile, statements, location form, URL rules) and `OffEngine.assess(Order, byte[], Path jobDirectory)`. Interrupting the worker now also interrupts the running check thread, so cancel stops checks.
- **Server (`off-engine-server`):**
  - public: `ServiceSettings`, `ServicePaths`, `ServiceSetup` and `OfeServer.start(ServerConfig, ServiceSetup)`;
  - internal: `GatewayJwks` and `GatewayTokens`; `JobService` with the in-memory `JobStore`; `ReportStore` (`reports/<sha256>.jws`); `EvidenceFiles`; `ServiceRoutes`; `JettyLimits`.
- **CLI:** `ofe serve` gets the service options (`--bind`, `--gateway-*`, `--public-base-url`, `--checks-runner`, `--job-*`, `--jobs-per-subject`, `--shutdown-grace-period`). Before it starts, it checks the issuer configuration, the signing key, the settings and the paths, and logs its decisions (`checks.local`, `service.loopback_only`, `jwks.external`, `evidence.external`).
- **Tests:**
  - unit and integration tests per component;
  - `OpenApiContractTest` compares routes and documentation in both directions;
  - `JobApiIT` runs the JAR as a process behind a test gateway;
  - `PublicEndpointsE2EIT` runs against the compose test environment;
  - `ApiContract` checks every E2E response against `/openapi.json`.
- **Dev and test environments** generate the issuer key before `serve` (`.factory/setup.json` → `dev`, `deploy/compose.test.yml`).
