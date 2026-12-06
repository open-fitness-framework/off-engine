# PROJ-13: HTTP Service (Job API, OpenAPI 3.1, Gateway JWT, JWKS and Evidence Endpoints)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-2 (the minimal `ofe serve`, `/livez`, `/readyz`, `/openapi.json`, test environment)
- PROJ-5 (issuer, keys, JWKS), PROJ-7 (`assess` engine call), PROJ-8 (evidence store), PROJ-12 (downloads)
- Followed by PROJ-14 (runner, adds `checks.runner=remote`), PROJ-3 (full health), PROJ-15 (logs, metrics)

## User Stories
- As a consumer, agent or the OVA I want to order an assessment over HTTP and fetch the signed report when it is ready so that I can get missing evidence without running the OFE myself.
- As a client I want to see, list and cancel only my own jobs so that nobody else learns about or interferes with my assessments.
- As a policy owner I want the issuer's JWKS at the issuer URI so that I know where to look up the key before checking it out of band.
- As a report consumer I want evidence links to return exactly the pinned bytes without authentication so that I can inspect the supporting material.
- As an operator I want the service to be closed by default, bounded and shut down cleanly so that it cannot be misused or overloaded.

## Out of Scope
- OIDC flows, identity providers, roles beyond one configurable claim check, admin views of other subjects' jobs (gateway project)
- TLS termination, CORS and rate limiting (gateway)
- The runner (`checks.runner=remote`, PROJ-14), full health (`/health`, PROJ-3), metrics and log format (PROJ-15)
- Server-side paths and uploads as data sources (only URLs, PROJ-12)
- Serving reports by their report id; idempotency keys; persistence of jobs across restarts
- Publishing to the OFC (PROJ-17)

## Acceptance Criteria

**Authentication and ownership**
- [ ] AC-1: Given a configured gateway (`issuer`, `audience`, `jwksUrl`), when a job endpoint is called, then the bearer token is accepted only if it is a JWS with `alg` ES256 or RS256 signed by a key of the gateway's JWKS, and `iss`, `aud`, `exp` and `nbf` are valid with 60 s tolerance; otherwise `401` with one problem code that does not say which check failed.
- [ ] AC-2: Given the gateway JWKS, then it is cached and refreshed at most every 5 minutes, or once when a token names an unknown `kid`; an unreachable JWKS with a valid cached copy keeps tokens working.
- [ ] AC-3: Given `POST /v1/jobs`, then the token must contain the configured role claim and value (default: `roles` contains `ofe:submit`), otherwise `403`; reading, listing and cancelling own jobs needs only a valid token.
- [ ] AC-4: Given a job, then its owner is the `sub` of the token that created it, stored only in memory; every later request compares the caller's `sub` with the owner exactly, and a mismatch answers `404`, as for a job that does not exist.
- [ ] AC-5: Given a token, then no claim other than `iss`, `aud`, `exp`, `nbf`, `sub` and the role claim is read or logged.
- [ ] AC-6: Given no gateway is configured, then the service binds to `127.0.0.1` only, logs why, accepts job requests without a token with subject `local`, and refuses to start with an explicit non-loopback `--bind`.

**Job API**
- [ ] AC-7: Given `POST /v1/jobs` with an order (`…/ofe/order/v1`) whose snapshot locations are URLs, then it is validated synchronously (schema, URLs under PROJ-12's rules, profile resolvable, configuration); invalid → `422` with violations (code, JSON Pointer) and no job; valid → `202` with `Location: <publicBaseUrl>v1/jobs/{id}` and the job resource.
- [ ] AC-8: Given an order with a local path location, then `422` with code `LOCAL_PATH_NOT_ALLOWED`.
- [ ] AC-9: Given `GET /v1/jobs/{id}` by the owner, then the job has `id` (random UUIDv4), `status` (`queued`, `running`, `succeeded`, `failed`, `cancelled`), `createdAt`, `startedAt`, `finishedAt`; on success `report` (report id, `ArtifactRef` of the JWS, link) and the counts per outcome and status; on failure a problem `code` and the violations (e.g. `BINDING_MISMATCH` per path).
- [ ] AC-10: Given `GET /v1/jobs/{id}/report` by the owner, then a succeeded job returns the JWS as `application/vc+jwt`; any other status → `409`.
- [ ] AC-11: Given `GET /v1/jobs`, then it lists only the caller's jobs, newest first, with `limit` (1–100, default 20) and an opaque `cursor`.
- [ ] AC-12: Given `DELETE /v1/jobs/{id}` on a `queued` or `running` job by the owner, then downloads and checks stop, the job becomes `cancelled` and its job directory is deleted; on a finished job → `409`.
- [ ] AC-13: Given the queue (default 100 queued jobs) and the worker pool (default 2 concurrent jobs), when the queue is full, then `POST /v1/jobs` answers `503` with `Retry-After` and creates nothing.
- [ ] AC-14: Given a subject with 10 queued or running jobs (configurable), when it submits another, then `429` and nothing is created.
- [ ] AC-15: Given a finished job older than the retention (default 24 h), then it answers `404`, while its report and evidence remain in the data directory; after a restart, all earlier jobs answer `404`.

**Public endpoints and URLs**
- [ ] AC-16: Given `publicBaseUrl` (HTTPS, required for `serve` with a gateway), then every `Location` header and link in responses uses it, never the internal host or port.
- [ ] AC-17: Given an `issuer` URI under `publicBaseUrl`, then `GET` on its path and on `/.well-known/jwks.json` returns the JWKS of PROJ-5 as `application/jwk-set+json` without a token; given an issuer elsewhere, then only `/.well-known/jwks.json` is served and startup logs that the operator must host the JWKS at the issuer URI.
- [ ] AC-18: Given `evidenceBaseUrl` under `publicBaseUrl`, then `GET` on `<path>/{sha256}` returns the stored evidence file with its stored media type, `ETag` = the digest and an immutable cache header, without a token; an unknown digest → `404`; a stored file that no longer matches its digest → `500` and never served (PROJ-8).
- [ ] AC-19: Given the service, then `/openapi.json`, `/livez` and `/readyz` are served without a token.

**Operation**
- [ ] AC-20: Given `serve` without `checks.runner=local`, then it refuses to start until the runner exists (PROJ-14); with it, it starts and logs a warning that checks run in the service process.
- [ ] AC-21: Given `SIGTERM`, then the service answers new jobs with `503`, lets running jobs finish for up to the grace period (default 30 s), cancels the rest (`cancelled`, directories deleted) and exits.
- [ ] AC-22: Given a request body above 1 MiB, headers above 16 KiB, a client sending slower than the 30 s limit, or more than 200 concurrent connections, then the request is rejected (`413`, `431` or connection closed) without affecting other clients.
- [ ] AC-23: Given any response, then it has `X-Content-Type-Options: nosniff`, no server version header and no CORS headers; job resources have `Cache-Control: no-store`.
- [ ] AC-24: Given an unknown path or method, then `404` or `405` as problem JSON; given an internal error, then `500` with a stable code and the cause only in the log.
- [ ] AC-25: Given the OpenAPI document, then it describes every endpoint, status code, header, body and limit of this spec; a test fails if the server has an endpoint the document lacks or the reverse, and every E2E response validates against it.

**Test environment**
- [ ] AC-26: Given the test environment (`deploy/compose.test.yml`), then the `ofe` service runs with a gateway configuration of recognizable test values whose JWKS URL cannot be reached, a test `publicBaseUrl` and `checks.runner=local` (PROJ-14 AC-3 replaces it with `remote`); from `BASE_URL`, `/livez`, `/readyz` (PROJ-2 AC-5), `/openapi.json` and `/.well-known/jwks.json` answer `200`, and `POST /v1/jobs` answers `503` (EC-6).
- [ ] AC-27: Given the job API end-to-end tests, then they start the runnable JAR as a separate process (as in PROJ-10) with a gateway JWKS served by the test itself and ES256 and RS256 gateway keys generated at test time, and cover every job endpoint with real tokens: submit, poll, list, report download, cancel, `401`, `403` and another subject's `404`; no private key is committed.

## Edge Cases
- EC-1: A token is valid but the gateway's `sub` is empty → `401`.
- EC-2: The same client submits the same order twice → two jobs, two reports with different ids and equal records.
- EC-3: A job is cancelled while its report is being signed → the signing finishes or nothing is signed; a job is never `cancelled` with a stored partial report.
- EC-4: A client polls a job very often → served from memory; rate limiting is the gateway's job.
- EC-5: `GET /v1/jobs/{id}` with an id that is not a UUID → `404`, not `400`, so ids leak nothing.
- EC-6: The gateway JWKS is unreachable at startup and no cache exists → the service starts; job endpoints answer `503` until the JWKS can be fetched; public endpoints work and `/readyz` stays `200` (PROJ-3's `gateway-jwks` component reports the JWKS).
- EC-7: The `issuer` path collides with an API path (e.g. `/v1`) → startup fails with a clear message.

## Technical Requirements (optional)
- Javalin 7 with Jackson 3 as JSON mapper; the engine (`off-engine-core`) is called only through its API (`docs/stack.md`).
- Requirement for the gateway project (documented in `docs/operations.md`): `sub` must be unique and stable across all identity providers (e.g. prefixed `github|12345`); service accounts are one subject each.
- Codes of our own (`LOCAL_PATH_NOT_ALLOWED`, …) in the documented enum; problem JSON per `docs/design-system.md`.

## Open Questions
- [ ] _none_

## Product Decisions
- The OFE verifies the gateway JWT itself (ES256/RS256, `iss`, `aud`, time) and checks one configurable role claim for submitting jobs, as a second line of defence, not RBAC (2026-12-05).
- Job ownership is the token's `sub`, compared exactly; other subjects get `404`; no admin view, no sharing (2026-12-05).
- Orders are validated synchronously, jobs run asynchronously; bounded queue, fixed workers, per-subject limit; random job ids; no idempotency keys (2026-12-05).
- Reports and evidence outlive jobs; evidence is public, content-addressed and immutable (2026-12-05).
- `publicBaseUrl` decides all external URLs; the JWKS is served at the issuer path when the issuer lies under it; TLS ends at the gateway (2026-12-05).
- Closed by default: loopback without a gateway, no `serve` without the runner unless `checks.runner=local` is set explicitly (2026-12-05).
- The OpenAPI document is the contract, tested in both directions (2026-12-05).
- The compose test environment checks only the public endpoints. The job API is tested end to end against a separately started OFE with its own test gateway, so the test environment needs no switch around "closed by default" and no committed private key (2026-12-06).
