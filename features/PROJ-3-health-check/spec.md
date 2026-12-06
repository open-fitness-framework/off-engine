# PROJ-3: Health Check

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-05

## Dependencies
- PROJ-2 (CI and test environment)
- PROJ-5 (key loading, file rules for secrets), PROJ-8 (data directory)
- PROJ-13 (HTTP service: signing key, storage and gateway configuration exist, JWKS caching)
- PROJ-14 (Check runner: `hello` handshake, `ofe runner --probe`)
- The component `ofc` only exists once PROJ-17 is built

## Prerequisites (human)
- [x] List of health components in `docs/operations.md` (section "Health") confirmed: `signing-key` (critical), `storage` (critical), `runner` (critical, only with `checks.runner=remote`), `gateway-jwks` (only with a gateway), `ofc` (only with publishing)

## User Stories
- As the combined deployment's pipeline I want to check after every deploy whether the OFE is ready and runs the right commit so that I can roll back automatically on failure.
- As an operator I want to see the state of every main component in a protected place so that I quickly know what failed when an alert comes in.
- As the deployment's compose setup I want the runner's readiness without giving it network so that the runner stays isolated.

## Out of Scope
- Heartbeats, alerts and log shipping (combined deployment project)
- App metrics (`/metrics` on the management port, PROJ-15)
- The runner's own probe (defined in PROJ-14 AC-19; used here)
- A health token in an environment variable

## Acceptance Criteria
- [ ] AC-1: Given the OFE runs, when `/livez` is requested, then it answers HTTP 200, even if a dependent component is down.
- [ ] AC-2: Given all critical components are up, when `/readyz` is requested, then it answers HTTP 200; otherwise HTTP 503. In both cases the body contains no details about components or errors.
- [ ] AC-3: Given a request to `/health` without an `Authorization` header or with a wrong token, then the OFE answers HTTP 401 without details.
- [ ] AC-4: Given a request to `/health` with `Authorization: Bearer <token>`, where the token equals the content of the health token file (AC-14), then the OFE answers JSON with `status`, `version`, `commit` and `checks`; `checks` has exactly one entry per configured component (`signing-key`, `storage`, and `runner`, `gateway-jwks`, `ofc` only when configured), each with `status`, `critical` and `latencyMs` or `error`.
- [ ] AC-5: Given a critical component is down, when `/health` is requested, then `status` is `down` and the response is HTTP 503; if only a non-critical one is down, `status` is `degraded` and the response is HTTP 200.
- [ ] AC-6: Given `signing-key` is checked, then the check passes only if the configured private key loads and its `kid` is present in the JWKS the OFE publishes; the key material never appears in the response or the log.
- [ ] AC-7: Given `runner` is checked with `checks.runner=remote`, then the check passes only if the OFE is connected to the runner, the last `hello` matched (protocol version, registry digest and check-configuration digest, PROJ-14 AC-5) and a `ping` is answered.
- [ ] AC-8: Given `gateway-jwks` is checked, then it is `up` if the cached copy of the gateway's JWKS is younger than PROJ-13's refresh interval (AC-2) or a refresh made for the check succeeds, otherwise `down`; it is never critical, with or without a cached copy, so `/readyz` is unaffected (PROJ-13 EC-6), and tokens keep working with a cached copy.
- [ ] AC-9: Given a component does not respond, when `/health` or `/readyz` is requested, then it counts as `down` with `error: "timeout"` after at most 3 seconds, and the endpoint answers within at most 5 seconds.
- [ ] AC-10: Given the image was built with `GIT_COMMIT` and `APP_VERSION`, then `/health` returns exactly these values in `commit` and `version`.
- [ ] AC-11: Given the runner service, then `deploy/compose.test.yml` uses `ofe runner --probe` (PROJ-14 AC-19) as its healthcheck, which needs neither network nor the OFE's socket, and the `ofe` service's healthcheck uses `/livez`.
- [ ] AC-12: Given the E2E tests in CI, then they cover all three endpoints, including 401 without a token and a stopped runner (caused in the test environment) leading to `/readyz` 503.
- [ ] AC-13: Given a health request, then neither the token nor key material nor component credentials appear in the response or the log.
- [ ] AC-14: Given `HEALTH_TOKEN_FILE` (or `health.tokenFile` in the configuration), then the token is read from that file once at startup (surrounding whitespace removed); a file readable by group or others on POSIX is refused with `KEY_FILE_PERMISSIONS` (PROJ-5 rules, symbolic links allowed); the presented token is compared in constant time.
- [ ] AC-15: Given the environment variable `HEALTH_TOKEN` is set, then startup fails with code `HEALTH_TOKEN_IN_ENVIRONMENT` and a message pointing to `HEALTH_TOKEN_FILE`.
- [ ] AC-16: Given the test environment, then `deploy/compose.test.yml` provides a recognisable test token as a file (e.g. a Compose secret with `test-health-token`) and no `HEALTH_TOKEN` variable, and `docs/operations.md` records this deviation from the convention's variable name.

## Edge Cases
- EC-1: A component from `health.components` is not configured in a given deployment (e.g. no gateway) → it is left out of `checks`, not reported as down.
- EC-2: No health token file is configured → `/health` always answers 401, the OFE still starts.
- EC-5: The token file is empty after removing whitespace → treated as not configured (EC-2), with a warning at startup.
- EC-3: Many concurrent requests to `/health` → checks do not run several times in parallel against the same component (a short cache of a few seconds is allowed).
- EC-4: `checks.runner=local` → no `runner` component; `/health` shows the runner mode so that operators see the opt-in.

## Technical Requirements (optional)
- Format and rules: Software Factory conventions, section health check.
- Compose healthchecks in `deploy/compose.test.yml` on `/livez` (OFE) and on the runner probe.
- Health endpoints are described in `openapi.yaml`.

## Open Questions
- [ ] _none_

## Product Decisions
- `/readyz` and `/livez` stay public without details, `/health` only with a token (2026-12-05).
- Built after PROJ-13 and PROJ-14, because its critical components only exist then (2026-12-05).
- Revision after the product specs (2026-12-05): the runner check uses PROJ-14's `hello` handshake and `ping`; the runner's liveness uses PROJ-14's probe instead of the socket; the gateway JWKS check follows PROJ-13's caching.
- The health token is read only from a file (`HEALTH_TOKEN_FILE`), like the signing key in PROJ-5; a `HEALTH_TOKEN` environment variable is refused, because environment variables leak through `docker inspect`, `/proc` and child processes (2026-12-05).
- `gateway-jwks` is never critical, even without a cached copy: an unreachable gateway only blocks the job API (PROJ-13 EC-6), while public endpoints, evidence and the JWKS keep working, so `/readyz` must not take the OFE out of rotation. The check refreshes a stale copy itself, because PROJ-13 refreshes only when tokens arrive and a quiet OFE would otherwise report a healthy gateway as down (2026-12-06).
