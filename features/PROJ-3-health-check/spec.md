# PROJ-3: Health Check

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-05

## Dependencies
- PROJ-2 (CI and test environment)
- PROJ-13 (HTTP service: signing key, storage and gateway configuration exist)
- PROJ-14 (Check runner)

## Prerequisites (human)
- [ ] List of health components in `docs/operations.md` (section "Health") confirmed: `signing-key` (critical), `storage` (critical), `runner` (critical, only with `checks.runner=remote`), `gateway-jwks` (only with a gateway), `ofc` (only with publishing)

## User Stories
- As the combined deployment's pipeline I want to check after every deploy whether the OFE is ready and runs the right commit so that I can roll back automatically on failure.
- As an operator I want to see the state of every main component in a protected place so that I quickly know what failed when an alert comes in.
- As the deployment's compose setup I want the runner's readiness without giving it network so that the runner stays isolated.

## Out of Scope
- Heartbeats, alerts and log shipping (combined deployment project)
- App metrics (`/metrics`, PROJ-15)

## Acceptance Criteria
- [ ] AC-1: Given the OFE runs, when `/livez` is requested, then it answers HTTP 200, even if a dependent component is down.
- [ ] AC-2: Given all critical components are up, when `/readyz` is requested, then it answers HTTP 200; otherwise HTTP 503. In both cases the body contains no details about components or errors.
- [ ] AC-3: Given a request to `/health` without an `Authorization` header or with a wrong token, then the OFE answers HTTP 401 without details.
- [ ] AC-4: Given a request to `/health` with `Authorization: Bearer <HEALTH_TOKEN>`, then the OFE answers JSON with `status`, `version`, `commit` and `checks`; `checks` has exactly one entry per configured component (`signing-key`, `storage`, and `runner`, `gateway-jwks`, `ofc` only when configured), each with `status`, `critical` and `latencyMs` or `error`.
- [ ] AC-5: Given a critical component is down, when `/health` is requested, then `status` is `down` and the response is HTTP 503; if only a non-critical one is down, `status` is `degraded` and the response is HTTP 200.
- [ ] AC-6: Given `signing-key` is checked, then the check passes only if the configured private key loads and its `kid` is present in the JWKS the OFE publishes; the key material never appears in the response or the log.
- [ ] AC-7: Given `runner` is checked with `checks.runner=remote`, then the check passes only if the runner answers on its Unix socket and reports the same external check protocol version and registry digest as the OFE.
- [ ] AC-8: Given `gateway-jwks` is checked and the gateway is unreachable, then the component is `down` but not critical while a cached JWKS younger than its configured max age exists.
- [ ] AC-9: Given a component does not respond, when `/health` or `/readyz` is requested, then it counts as `down` with `error: "timeout"` after at most 3 seconds, and the endpoint answers within at most 5 seconds.
- [ ] AC-10: Given the image was built with `GIT_COMMIT` and `APP_VERSION`, then `/health` returns exactly these values in `commit` and `version`.
- [ ] AC-11: Given the runner service, then it offers its own liveness and readiness over the Unix socket, and `deploy/compose.test.yml` defines a healthcheck for it that needs no network (e.g. `ofe runner --probe`).
- [ ] AC-12: Given the E2E tests in CI, then they cover all three endpoints, including 401 without a token and a stopped runner (caused in the test environment) leading to `/readyz` 503.
- [ ] AC-13: Given a health request, then neither the token nor key material nor component credentials appear in the response or the log.

## Edge Cases
- EC-1: A component from `health.components` is not configured in a given deployment (e.g. no gateway) → it is left out of `checks`, not reported as down.
- EC-2: `HEALTH_TOKEN` is not set → `/health` always answers 401, the OFE still starts.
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
