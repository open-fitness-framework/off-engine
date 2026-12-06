# Design: PROJ-3 Health Check

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- config ConfigKey                 new setting "health token file": environment HEALTH_TOKEN_FILE,
|                                    configuration file health.tokenFile (also written as a nested
|                                    "health:" mapping), option --health-token-file
+-- keys SecretFile                  reads a one-line secret from a file once: PROJ-5 permission rules
|                                    (refused with KEY_FILE_PERMISSIONS when group or others may read
|                                    it, symbolic links followed), surrounding whitespace removed
+-- runner RemoteChecks              new: an on-demand probe of the runner connection: connected,
|                                    last hello matched, and a ping sent now is answered
+-- OfeCode                          new code HEALTH_TOKEN_IN_ENVIRONMENT

off-engine-server (Javalin adapter)
+-- HealthSetup                      what the health endpoints need from startup: the token (never
|                                    printed), version and commit (APP_VERSION, GIT_COMMIT) and the
|                                    signing-key probe (reloads the key, returns its kid)
+-- internal
|   +-- HealthToken                  compares "Authorization: Bearer <token>" in constant time
|   +-- HealthComponent              one component: name, critical yes/no, its check
|   +-- HealthChecks                 runs components in parallel with a 3 s timeout each, caches each
|   |                                result for 2 s and shares a running check between requests
|   +-- ServiceRoutes                /livez (unchanged), /readyz (critical components only, no
|                                    details), /health (401 without the right token, else the report)
+-- openapi.yaml                     /health, its schema and the health token scheme (version 0.4.0)

off-engine-cli
+-- ofe serve                        refuses a HEALTH_TOKEN variable, reads the token file, builds the
                                     HealthSetup

off-engine-e2e
+-- HealthE2EIT (BASE_URL)           /livez, /readyz, /health without, with a wrong and with the test
|                                    token, response validated against openapi.yaml
+-- HealthContainerE2EIT             its own Compose project from deploy/compose.test.yml: stops the
                                     runner container and expects /readyz 503 and /health "down"

deploy/compose.test.yml              runner healthcheck "ofe runner --probe" (unchanged), ofe
                                     healthcheck on /livez, test token as a Compose secret file,
                                     no HEALTH_TOKEN variable, host port configurable (OFE_PORT)
```

## B) Data Model
Nothing is stored on disk. In memory:
- the health token, read once at startup (kept only to compare with presented tokens);
- per component the last result (status, latency or error, time) for 2 seconds, and the check that
  is running right now, so concurrent requests wait for the same check (EC-3).

The `/health` response:
- `status`: `up`, `degraded` (only non-critical components down) or `down` (a critical one down)
- `version`, `commit`: exactly `APP_VERSION` and `GIT_COMMIT` of the image (outside the image: the
  JAR version or `dev`, and `unknown`)
- `checksRunner`: `remote` or `local`, so operators see the opt-in (EC-4)
- `checks`: an object with one entry per configured component, each `status` (`up`/`down`),
  `critical`, and `latencyMs` when up or a short fixed `error` text when down (`timeout`,
  `not connected`, `hello mismatch`, `key not loadable`, `kid not in JWKS`,
  `data directory not writable`, `job directory not writable`, `refresh failed`). Error texts never
  contain paths, key material, tokens or exception messages.

Components:

| Component | Listed when | Critical | Up when |
|---|---|---|---|
| `signing-key` | always (serve needs a key) | yes | the key file loads (with PROJ-5's test signature) and its `kid` is in the published JWKS |
| `storage` | always | yes | the data and the job directory accept a test file |
| `runner` | `checks.runner=remote` | yes | connected, last `hello` matched, a ping sent for the check is answered |
| `gateway-jwks` | a gateway is configured | no | the cached copy is younger than 5 min (PROJ-13), or a refresh made for the check succeeds (at most one attempt per 10 s) |
| `ofc` | never yet | – | added by PROJ-17 |

## C) Technical Decisions
- **One check engine for `/readyz` and `/health`:** `/readyz` runs only the critical components,
  `/health` all of them; both share the 2-second cache, so a load balancer and an operator never
  multiply the checks.
- **Timeouts:** each component gets at most 3 s from the start of the request; components run in
  parallel, so the endpoint answers in about 3 s at worst (limit 5 s). A check that hangs keeps
  running in the background and is reused instead of started again, so a hanging dependency never
  piles up threads.
- **Token handling:** read once at startup from the file; a `HEALTH_TOKEN` variable stops the start
  (`HEALTH_TOKEN_IN_ENVIRONMENT`). The presented token and the expected token are both hashed with
  SHA-256 and compared with a constant-time comparison, so neither content nor length leaks through
  timing. No token, empty file → `/health` always 401, the OFE still starts (EC-2, EC-5, warning).
- **401 without details:** the same problem JSON (`UNAUTHORIZED`) for a missing header, another
  scheme and a wrong token; nothing is logged about the presented value.
- **Runner ping on demand:** the background link already pings every 5 s; the health check sends an
  extra ping and waits for any answer that arrives after it, so a frozen runner is seen within the
  3-second timeout instead of after 15 s of silence.
- **Gateway JWKS:** never critical (product decision). A stale copy is refreshed by the check itself,
  but not more often than PROJ-13's retry interval of 10 s, so `/health` cannot hammer the gateway.
- **Compose test token:** the token is a Compose secret file (`deploy/test-health-token`, value
  `test-health-token`). Git checks files out readable by everybody, which the permission rule
  refuses, so the `ofe` container copies the mounted secret to its tmpfs with mode `0600` at start
  (the same pattern as the generated signing key) and points `HEALTH_TOKEN_FILE` at the copy.
- **`/livez` healthcheck without curl:** the image has no curl; the Compose healthcheck uses the
  image's Python 3 (already installed for external checks) for one HTTP request.
- **Stopped runner in E2E:** the pipeline's own test environment is shared by all E2E tests, so the
  test that stops the runner starts its own Compose project from the same `deploy/compose.test.yml`
  (another host port through `OFE_PORT`) and tears it down afterwards.

## D) Dependencies
- No new packages.

## E) Backend Needed?
Yes: new HTTP endpoints in the existing service; no database.

## F) Operations
- **New dependencies → health check:** none new; this feature implements the components that
  `health.components` already lists (`ofc` stays unlisted until PROJ-17 exists, see the deviation in
  `docs/operations.md`).
- **New state → `state`:** none (the result cache is memory only, already documented).
- **New secrets (names only):** `HEALTH_TOKEN_FILE` (path of the token file; already listed). The
  convention's variable `HEALTH_TOKEN` is deliberately refused: recorded as a deviation.
- **Feature flag:** none.

## Decision Log
- **`checks` as an object keyed by component name** | **Alternative:** a list of entries with a `name` | **Trade-off:** an object makes "exactly one entry per component" structural and is easy to read by `jq '.checks.runner'`; the order is not meaningful (2026-12-06)
- **Runner mode as top-level `checksRunner`** | **Alternative:** a `runner` entry with status `skipped` | **Trade-off:** EC-4 says there is no `runner` component with `local`; a field outside `checks` shows the mode without inventing a status (2026-12-06)
- **Copy the Compose secret to tmpfs with mode 0600** | **Alternative:** relax the permission rule in the test environment | **Trade-off:** one more shell step at container start, but the production rule stays exactly as in AC-14 (2026-12-06)
- **Own Compose project for the stopped-runner test** | **Alternative:** stop the runner of the pipeline's project `factory-test` | **Trade-off:** about a minute more CI time, but no dependency on a pipeline-internal project name and no effect on other E2E tests (2026-12-06)

## Implementation
- **Core:** `ConfigKey.HEALTH_TOKEN_FILE` (`HEALTH_TOKEN_FILE`, `health.tokenFile`, `--health-token-file`); the YAML loader reads one nested level (`health: {tokenFile: …}`) as dotted names, unknown nested names are refused like any unknown setting. `SecretFile` reads the token with the key file rules (the permission check of PROJ-5 now names the kind of file in its message). `RemoteChecks.probe` reports `READY`, `NOT_CONNECTED`, `HELLO_MISMATCH` or `PING_UNANSWERED`. New code `HEALTH_TOKEN_IN_ENVIRONMENT`.
- **Server:** `HealthSetup` (public, token never in `toString`), `HealthToken`, `HealthComponent(s)`, `HealthChecks`, `HealthEndpoints`. `/readyz` now uses the same checks as `/health` (critical ones only), so it also covers the signing key and answers 503 when the runner stops answering pings. The runner probe waits 2.5 s for the ping answer; a silent runner is reported as `timeout` like any other component that does not respond (AC-9). `/health` is reserved as an API path (an issuer or evidence path cannot collide with it). OpenAPI 0.4.0: `/health`, schemas `Health` and `HealthCheck`, security scheme `healthToken`.
- **CLI:** `ofe serve` refuses `HEALTH_TOKEN` before anything else is loaded, reads the token once after the signing key, and gives the server a signing-key probe that reloads the key through `KeyStore.load` (with PROJ-5's checks and test signature). Without `GIT_COMMIT`/`APP_VERSION` (outside the image) `/health` reports `unknown` and the JAR version or `dev`.
- **Test environment:** `deploy/compose.test.yml` mounts `deploy/test-health-token` as the Compose secret `health_token`, copies it to `/tmp/health-token` (mode 0600) at start and sets `HEALTH_TOKEN_FILE`; the `ofe` service has a `/livez` healthcheck through Python; the host port is `${OFE_PORT:-8080}`.
- **Deviation from the plan:** none.
