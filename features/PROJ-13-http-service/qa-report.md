# QA Report: PROJ-13 HTTP Service (Job API, OpenAPI 3.1, Gateway JWT, JWKS and Evidence Endpoints) (#52)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Branch:** `factory/52`

## Result
**Production-ready:** Yes
- Acceptance criteria: 27 of 27 passed
- Edge cases: 7 of 7 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one low-severity security finding fixed during QA, see "Security")

## Acceptance Criteria
- ✅ AC-1: Only ES256/RS256 JWS signed by a gateway JWKS key with valid `iss`, `aud`, `exp`, `nbf` (60 s tolerance) are accepted. Every failure gives the same `401 UNAUTHORIZED` with `WWW-Authenticate: Bearer`. Covered by `GatewayAuthTest`: wrong algorithm, HS256, `none`, foreign key, extra header members, expired, `nbf` in the future, wrong `iss`/`aud`, times at the edge of the tolerance, audience lists. `JobApiIT` repeats this against the JAR.
- ✅ AC-2: The JWKS is cached for 5 minutes. An unknown `kid` refreshes it once (at most once per 30 s). A cached copy keeps tokens working while the gateway is unreachable (`GatewayJwksTest`, `GatewayAuthTest.anUnknownKidRefreshesTheJwksOnce`).
- ✅ AC-3: Submitting needs `roles` ∋ `ofe:submit` (configurable claim and value), otherwise `403 FORBIDDEN`. Reading, listing and cancelling need only a valid token (`GatewayAuthTest.submittingNeedsTheRoleReadingDoesNot`, `JobApiIT.forbidden`).
- ✅ AC-4: The owner is the token's `sub`, kept in memory. Another subject gets `404` on get, report and cancel, and does not see the job in its list (`GatewayAuthTest.anotherSubjectSeesNothingOfAJob`, `JobApiIT.anotherSubjectSeesNothing`).
- ✅ AC-5: Only `iss`, `aud`, `exp`, `nbf`, `sub` and the role claim are read (code review of `GatewayTokens`). Logs contain neither tokens nor claims; the rejection reason is a fixed text.
- ✅ AC-6: Without a gateway the service binds to `127.0.0.1` and logs `service.loopback_only`. Requests run as subject `local`. An explicit non-loopback `--bind` is refused (`BIND_NOT_ALLOWED`) (`ServeCommandTest`, `ServiceSettingsTest`, `OfeServerTest`).
- ✅ AC-7: Orders are validated synchronously: schema, URL rules of PROJ-12, profile, statements and configuration. An invalid order gets `422` with violations (code, JSON Pointer) and creates no job. A valid order gets `202`, `Location: <publicBaseUrl>v1/jobs/{id}` and the job resource (`OfeServerTest`, `ValidateOrderTest`, `JobApiIT`).
- ✅ AC-8: A local path location gives `422 LOCAL_PATH_NOT_ALLOWED` (`OfeServerTest.aDownloadThatFailsMakesTheJobFailWithViolations`, `JobApiIT.invalidOrders`).
- ✅ AC-9: The job resource has the random UUIDv4 `id`, `status`, timestamps, and on success the report id, the JWS `ArtifactRef`, the link and counts. On failure it has the problem `code` and violations (`OfeServerTest`). Every response of `JobApiIT` is validated against the schema.
- ✅ AC-10: A succeeded job's report is served as `application/vc+jwt`, and the JWS verifies against the served JWKS. Any other status gives `409 JOB_NOT_SUCCEEDED` (`OfeServerTest`, `JobApiIT`).
- ✅ AC-11: The list holds only the caller's jobs, newest first, with `limit` 1–100 (default 20) and an opaque cursor. Invalid values give `400` (`OfeServerTest.listingIsNewestFirstWithACursor`).
- ✅ AC-12: Cancel stops a running check (the interrupt reaches the check thread) and deletes the job directory. A queued job leaves the queue. A finished job gives `409 JOB_FINISHED` (`OfeServerTest`, `ValidateOrderTest.interruptingTheAssessmentInterruptsTheRunningCheck`, `JobApiIT.cancel` with a blocked download).
- ✅ AC-13: A full queue gives `503 QUEUE_FULL` with `Retry-After: 30` and creates nothing (`OfeServerTest`).
- ✅ AC-14: The configurable per-subject limit gives `429 TOO_MANY_JOBS` (`OfeServerTest.tooManyJobsOfOneSubjectAnswer429`).
- ✅ AC-15: After the retention a job answers `404` while its report stays in `reports/` (`JobServiceTest`). Jobs live only in memory, so a restart forgets them.
- ✅ AC-16: Every `Location` and link uses `publicBaseUrl` (`GatewayAuthTest`, `JobApiIT` with `https://issuer.test.example/`).
- ✅ AC-17: The JWKS is served at `/.well-known/jwks.json` and at the issuer path as `application/jwk-set+json`, without a token. An issuer elsewhere logs `jwks.external` (`OfeServerTest`, `ServicePathsTest`, `ServeCommandTest`, `JobApiIT`).
- ✅ AC-18: Evidence is served under the `evidenceBaseUrl` path with its media type, `ETag` and an immutable cache header. An unknown digest gives `404`; a damaged file gives `500 EVIDENCE_STORE_CORRUPT` and is never served (`OfeServerTest.servesEvidenceByDigestAndNeverADamagedFile`).
- ✅ AC-19: `/openapi.json`, `/livez` and `/readyz` need no token (`OfeServerTest`, E2E against `BASE_URL`).
- ✅ AC-20: Without `checks.runner=local` the start is refused with `RUNNER_NOT_AVAILABLE`. With it, the service starts and logs `checks.local` (`ServeCommandTest`).
- ✅ AC-21: On shutdown, new jobs get `503 SHUTTING_DOWN`, queued jobs are cancelled and running jobs finish within the grace period (`OfeServerTest`, `JobServiceTest`). Checked by hand: `SIGTERM` on the JAR logs `service.stopped`.
- ✅ AC-22: A body over 1 MiB gives `413` and headers over 16 KiB give `431` (`OfeServerTest`). A slow client is closed after the idle time and connections beyond the cap are closed, while other clients keep working (`JettyLimitsTest`, new in QA, with small values; the defaults of 30 s and 200 are checked separately).
- ✅ AC-23: Every response has `nosniff`, no `Server` header and no CORS headers; job resources have `no-store` (`OfeServerTest.everyResponseHasTheSecurityHeadersAndNoServerOrCorsHeader`).
- ✅ AC-24: Unknown paths and methods give `404`/`405` as problem JSON. Internal errors give `500 INTERNAL_ERROR`, with the cause only in the log (`OfeServerTest`, `JobServiceTest`).
- ✅ AC-25: `OpenApiContractTest` compares the registered routes with the document in both directions and the problem codes with the enum. Every E2E response (`JobApiIT`, `PublicEndpointsE2EIT`) is checked for status, content type, body schema and required headers. `ApiContractTest` shows that this check rejects deviations.
- ✅ AC-26: `deploy/compose.test.yml` uses test gateway values with an unreachable JWKS, a test `publicBaseUrl`, `checks.runner=local` and a key generated at container start. Checked locally with the same environment (no Docker daemon in the job): `/livez`, `/readyz`, `/openapi.json` and `/.well-known/jwks.json` answer `200`, and `POST /v1/jobs` answers `503` (`HealthE2EIT`, `OpenApiE2EIT`, `PublicEndpointsE2EIT`). The CI run of the PR is the real proof.
- ✅ AC-27: `JobApiIT` starts `ofe serve` from `ofe.jar` as a separate process, with a gateway JWKS served by the test and ES256/RS256 keys generated by Nimbus. It covers submit, poll, list, report download, cancel (queued and running), `401`, `403`, `422` and another subject's `404`. No key is committed.

## Edge Cases
- ✅ EC-1: An empty `sub` gives `401` (`GatewayAuthTest`).
- ✅ EC-2: The same order twice gives two jobs and two reports with different ids (`OfeServerTest.theSameOrderTwiceGivesTwoJobsAndTwoReports`).
- ✅ EC-3: A report signed after the cancel is neither stored nor shown; the job stays `cancelled` (`JobServiceTest.aReportSignedAfterTheCancelIsNeverStoredOrShown`).
- ✅ EC-4: Polling is served from memory. Rate limiting is the gateway's job.
- ✅ EC-5: A non-UUIDv4 id gives `404 NOT_FOUND` (`OfeServerTest`; checked by hand on the dev server).
- ✅ EC-6: With the JWKS unreachable the service starts, job endpoints answer `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`, and `/readyz` stays `200` (`GatewayAuthTest`, `PublicEndpointsE2EIT`).
- ✅ EC-7: An issuer path that collides with the API (`/v1`, …) stops the start with `PATH_COLLISION` (`ServicePathsTest`, `ServeCommandTest`).

## Bugs
None open.

## Security
- Ownership: another subject cannot see, list, cancel or download a job. It gets `404`, the same answer as for a job that does not exist, so job ids leak nothing.
- Tokens: the signature is checked before any claim is read. Only ES256/RS256 are accepted; `none`, HS256 and unknown header members are refused. `exp` is required. Every failure gives the same `401`.
- **Finding (Low, fixed):** the rejection log contained the name of an unknown JWS header member, a value the attacker controls (risk of log injection). The log now has a fixed text.
- Logs contain no tokens, claims or record contents (all `LOG` calls reviewed). The problem JSON contains no paths and no causes.
- The service never reads its own file system for an order (`LOCAL_PATH_NOT_ALLOWED`).
- Secrets: all gateway keys, tokens, TLS certificates and signing keys are generated at test time or at container start. Gitleaks finds nothing in the commits.

## Automated Tests
- Unit/integration: `off-engine-server` has 64 tests (JaCoCo thresholds met); `off-engine-cli` has 103, including `ServeCommandTest` (6); `off-engine-core` has `ValidateOrderTest` (6).
- E2E: `JobApiIT` (6, JAR as a separate process), `AppendixAEndToEndIT` (9, regression), `ApiContractTest` (2), and with `BASE_URL` `HealthE2EIT`, `OpenApiE2EIT` and `PublicEndpointsE2EIT` (8).
- `./mvnw -B verify` is green (format, Error Prone + NullAway, javadoc, coverage).

## Screenshots
None: the feature has no user interface (HTTP API only).
