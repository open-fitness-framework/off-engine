# QA Report: PROJ-3 Health Check (#60)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `b237483` (feature code; this report is the following commit)

## Result
**Production-ready:** Yes
- Acceptance criteria: 16 of 16 addressed; 15 verified locally, AC-11/AC-12 (container part) verified statically and by `HealthContainerE2EIT`, which runs only in the CI test environment (needs Docker and the built image)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## How it was tested
- `./mvnw -B verify` (format, Error Prone + NullAway, unit tests, coverage gates, javadoc, failsafe ITs): green.
- Platform checks: `actionlint`, `hadolint`, `delivery-config` (schema v0.3.2), `docker compose -f deploy/compose.test.yml config -q`: green.
- Manual run with the runnable JAR: `ofe runner` + `ofe serve` (remote runner, unreachable test gateway, token file 0600, `GIT_COMMIT=deadbeef`), then the whole E2E suite with `BASE_URL` against it (`HealthE2EIT`, `OpenApiE2EIT`, `PublicEndpointsE2EIT`: green; the two container tests skip without `IMAGE`). Then the runner process was killed: `/readyz` 503 with `{"status":"unavailable"}`, `/health` 503 `down` with `runner` "not connected", `/livez` 200; the log has `health.down: component runner …` and never the token.

## Acceptance Criteria
- ✅ AC-1: `/livez` answers 200 with the data directory read-only and with the runner stopped (`OfeServerTest`, `HealthEndpointTest`, manual run).
- ✅ AC-2: `/readyz` 200 / 503 with only `{"status":"ok"}` / `{"status":"unavailable"}` (`HealthEndpointTest`, `RemoteRunnerServiceTest`, `HealthE2EIT`).
- ✅ AC-3: no header, `Bearer wrong`, `Basic …`, the bare token → 401 problem `UNAUTHORIZED` with detail "unauthorized" only (`HealthEndpointTest`, `HealthTokenTest`, `HealthE2EIT`).
- ✅ AC-4: `status`, `version`, `commit`, `checks` with exactly the configured components (`signing-key`, `storage`, `runner` with remote, `gateway-jwks` with a gateway), each `status`, `critical`, `latencyMs` or `error`; validated against `openapi.yaml` (`HealthE2EIT`, `HealthEndpointTest`).
- ✅ AC-5: critical down → `down`/503 (signing key, storage, runner); only gateway down → `degraded`/200.
- ✅ AC-6: a kid that is not published → "kid not in JWKS"; a key that no longer loads → "key not loadable"; the real probe reloads the key through PROJ-5's `KeyStore.load` (`ServeCommandTest`); no `"d"` in responses.
- ✅ AC-7: `RemoteChecks.probe`: no runner → not connected, mismatching hello → hello mismatch, runner that stops answering pings → `timeout` within the timeout (AC-9, `HealthComponentsTest`), matching runner → up (`RunnerHealthProbeTest`, `RemoteRunnerServiceTest`).
- ✅ AC-8: `GatewayJwks.checkHealth`: fresh copy up without fetch, stale copy refreshed, failed refresh down while the cached copy keeps working, at most one attempt per 10 s; never critical, `/readyz` stays 200 (`GatewayJwksTest`, `HealthEndpointTest`).
- ✅ AC-9: a hanging component is `down` with `timeout` after the timeout, the call returns well within the limit, and the hanging check is not started again (`HealthChecksTest`; production values 3 s timeout, 2 s cache).
- ✅ AC-10: `commit`/`version` are exactly `GIT_COMMIT`/`APP_VERSION` (`ServeCommandTest`, manual run; `HealthE2EIT` compares with `GITHUB_SHA` in CI).
- ✅ AC-11: runner healthcheck `ofe runner --probe` unchanged, `ofe` healthcheck requests `/livez`; `HealthContainerE2EIT` starts the file with `--wait`, so both healthchecks must pass (CI).
- ✅ AC-12: E2E covers `/livez`, `/readyz`, `/health` with 401 and the token (`HealthE2EIT`), and a stopped runner container → `/readyz` 503 (`HealthContainerE2EIT`, CI only).
- ✅ AC-13: token, key material and paths never in responses; the token never in the log (log capture in `HealthEndpointTest`, `ServeCommandTest`, manual run); error texts are fixed strings, exceptions are logged by class name only.
- ✅ AC-14: `HEALTH_TOKEN_FILE`, `health.tokenFile` (dotted or nested) and `--health-token-file`; read once (changing the file later has no effect), stripped; 0644/0640 refused with `KEY_FILE_PERMISSIONS`, symlinks followed; SHA-256 + `MessageDigest.isEqual` (`SecretFileTest`, `ConfigLoaderTest`, `ServeCommandTest`, real JAR run).
- ✅ AC-15: `HEALTH_TOKEN` set → exit 2 with `HEALTH_TOKEN_IN_ENVIRONMENT` naming `HEALTH_TOKEN_FILE` (`ServeCommandTest`, real JAR run).
- ✅ AC-16: Compose secret `deploy/test-health-token` (`test-health-token`), no `HEALTH_TOKEN` variable; deviation recorded in `docs/operations.md` section 9.

## Edge Cases
- ✅ EC-1: unconfigured components are left out (local runner, no gateway → only `signing-key`, `storage`).
- ✅ EC-2: no token file → `/health` always 401, the service starts and is ready.
- ✅ EC-3: 20 concurrent requests → the component runs once (`HealthChecksTest`, `HealthEndpointTest`).
- ✅ EC-4: `checks.runner=local` → no `runner` entry, `checksRunner: "local"` in `/health`.
- ✅ EC-5: whitespace-only token file → no token, warning `health.empty_token` at startup.

## Bugs
- Fixed after acceptance round 1 (F-1): a runner that does not answer the ping was reported as `ping not answered` instead of `timeout` (AC-9). It is now `timeout`; `HealthComponentsTest.anUnansweredRunnerPingIsReportedAsTimeout` covers it.

## Security
- `/health` checks the token before running any check, so unauthenticated requests cause no work or outbound requests; `/readyz` is public but cached for 2 s, so it cannot be used to amplify checks.
- Constant-time comparison over SHA-256 hashes (no length leak). `HealthSetup.toString` hides the token.
- The test token is a recognisable non-secret value; the secret scan (gitleaks) found nothing.

## Automated Tests
- Unit/integration: `SecretFileTest`, `ConfigLoaderTest` (nested setting), `RunnerHealthProbeTest`, `HealthTokenTest`, `HealthChecksTest`, `HealthComponentsTest`, `HealthEndpointTest`, `GatewayJwksTest`, `RemoteRunnerServiceTest`, `ServeCommandTest`.
- E2E: `HealthE2EIT` (BASE_URL), `HealthContainerE2EIT` (CI test environment), `OpenApiE2EIT` lists `/health`.

## Screenshots
- none (no UI)
