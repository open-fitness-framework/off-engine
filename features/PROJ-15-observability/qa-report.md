# QA Report: PROJ-15 Structured logs and metrics (#63)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `4eef19a` (plus this report and one documentation line)

## Result
**Production-ready:** Yes
- Acceptance criteria: 14 of 14 passed
- Edge cases: 5 of 5 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (open; two found during QA were fixed, see below)

## Acceptance Criteria
- ✅ AC-1: `serve` and `runner` write one JSON object per line on stdout with `ts`, `level`, `event`, the context ids and the event's fields as top-level members (`LoggingTest`, `OfeLoggingTest.servicesLogJsonLinesToStdout`, `LogLeakIT` parses every stdout line of both processes). Other commands write text to stderr, and JSON lines with `--log-format json` (`OfeLoggingTest`). Manual: `ofe serve` from the JAR wrote only JSON lines to stdout and nothing to stderr.
- ✅ AC-2: `ERROR`/`WARN`/`INFO`/`DEBUG`, default `INFO`, from `--log-level`, `OFE_LOG_LEVEL` or `log.level`; lower lines are not written, and an unknown value means exit code 2 (`LoggingTest.linesBelowTheLevelAreNotWritten`, `OfeLoggingTest`, `ObservabilityTest.requestsAreLoggedAtDebugWithTheRouteTemplate`).
- ✅ AC-3: the catalogue is the enum `OfeEvent` (80 events: the spec's minimum list plus every line that existed before, e.g. `health.up`/`health.down`). Fields are checked on every line in tests (assertions on). The table in `docs/operations.md` equals the code (`EventCatalogueDocTest`).
- ✅ AC-4: `jobId` sits on job, download, check and report lines; `client` on job events; `job.finished` has status, `durationMs`, `statements` and `reportId` or `code` (`ObservabilityTest.aJobsLinesCarryItsRequestIdAndTheFieldsOfTheCatalogue`, `GatewayAuthTest`: `client=github|1`).
- ✅ AC-5: a valid `X-Request-Id` is used and echoed, otherwise a new one is generated. It is on every line of the job, including the runner's lines: in process (`RunnerRoundTripTest`, `RemoteRunnerServiceTest`) and across processes (`LogLeakIT`). Manual: `X-Request-Id: qa-check.1` echoed and logged.
- ✅ AC-6: `http.request` at `DEBUG` has method, route template (`/v1/jobs/{id}`, `(unmatched)` for unknown paths), status and `durationMs`, never the concrete id (`ObservabilityTest`, manual check).
- ✅ AC-7: `auth.rejected` has the reason code (`EXPIRED`, `NO_TOKEN`, `SIGNATURE`, `ROLE_MISSING`, …) and the `X-Forwarded-For` address (`invalid` if it contains anything other than an address), never the token or a claim (`GatewayAuthTest.rejectionsLogTheReasonAndClientAddressNeverTheToken`).
- ✅ AC-8: `LogLeakIT` runs `serve` (behind a test gateway, DEBUG, metrics on), `runner` and `ofe assess` from the runnable JAR. It uses an external Python check that returns known parameters, details, limitations and evidence and writes to stderr, plus an ES256 bearer token, a signing key and a download URL with a secret query. None of these values appears in any of the five log streams, and the URL is logged as `https://localhost/data/layer.csv`. Key and token are generated at test time.
- ✅ AC-9: metrics are off by default with no port opened (`managementPort() == -1`). When on, `/metrics` is served on its own port (default 9464), and the API port answers 404 for `/metrics` (`ObservabilityTest`, `MetricsSetupTest`, manual check).
- ✅ AC-10: all listed families plus the JVM metrics are served (`ObservabilityTest.metricsAreServedOnTheManagementPortOnly`, `OfeMetricsTest`).
- ✅ AC-11: labels come from fixed sets or check ids. A scrape after jobs contains no job id, report id, subject, host or URL part (`ObservabilityTest.aJobChangesTheMetricsExactlyAsItRan`).
- ✅ AC-12: scrapes before and after a succeeded job and a job with a failed download show exact deltas: jobs, duration counts, checks per check/result/replaced, downloads, bytes and reports (`ObservabilityTest`).
- ✅ AC-13: in remote mode, `check.finished` and `ofe_check_duration_seconds` take the runner's run time (`RemoteRunnerServiceTest`); the runner opens no port.
- ✅ AC-14: the protocol id is `…/runner-protocol/v2`; `run` carries `requestId` and every `result` entry carries `runTimeMs`, including the markers (`RunnerMessagesTest`, `RunnerRoundTripTest`, `ForgedRunnerTest`). Mismatches are still detected by `hello` (`runner.mismatch`, `RunnerProcessIT`).

## Edge Cases
- ✅ EC-1: ids that are too long, contain spaces, `;` or non-ASCII characters are replaced by a new valid id (`ObservabilityTest.invalidRequestIdsAreReplacedByNewOnes`, manual: `bad id!`).
- ✅ EC-2: a throwing appender, a broken output stream and a throwing listener never break a job or the caller (`ObservabilityTest.aFailingLogDoesNotFailAJob`, `LoggingTest.aBrokenOutputNeverBreaksTheCaller`, `OfeEventTest`).
- ✅ EC-3: a check id with `"`, `\` and a line break is escaped in label values and kept (`OfeMetricsTest`).
- ✅ EC-4: a management port in use stops the start before anything listens, with exit code 2 and a message naming the port (`ObservabilityTest`, `ServeCommandTest`).
- ✅ EC-5: a missing, negative or too long run time is not recorded and the statement is handled as before (`RunnerRoundTripTest.implausibleRunTimesAreIgnored`, `RunnerMessagesTest`).

## Bugs
None open. Found and fixed during QA:
- `RunnerServer` could refuse a job sent right after the previous result as "busy", because the job thread was still finishing. It now tracks a busy flag that is cleared before the result is sent (the existing test `RunnerRoundTripTest.theRunnerRunsOneJobAtATime` caught this).
- The CLI's logging setup removed every appender, including ones added by others (tests, embedders). It now replaces only its own appender and the default one (`LoggingTest.configuringKeepsAppendersItDidNotAdd`).

## Security
- No findings. Checked: tokens, claims, key material, record contents, evidence, a check's stdout and URL queries stay out of logs (AC-8). Exception messages are never logged (class names only). `X-Forwarded-For` and `X-Request-Id` are validated, so a client cannot inject log lines or fields. Metric labels never carry client data.
- Note for the deployment (documented in `docs/operations.md`): `/metrics` has no authentication, so the management port must stay inside the monitoring network.

## Automated Tests
- `./mvnw -B verify`: green (format, Error Prone + NullAway, all unit tests, coverage gates, javadoc).
- New: `OfeEventTest`, `LogContextTest`, `EventCatalogueDocTest`, `ObservabilityTest`, `OfeMetricsTest`, `MetricsSetupTest`, `LoggingTest`, `OfeLoggingTest`.
- Extended: `RunnerRoundTripTest`, `RemoteRunnerServiceTest`, `GatewayAuthTest`, `ServeCommandTest`, `RunnerMessagesTest`.
- Process tests with the runnable JAR: `LogLeakIT` (new), `JobApiIT`, `RunnerProcessIT`, `AppendixAEndToEndIT`: green.

## Screenshots
None: the feature has no UI. Manual evidence: `ofe serve` with `OFE_METRICS_ENABLED=true` and `OFE_LOG_LEVEL=debug` wrote JSON lines only (0 lines on stderr), `/metrics` on the API port answered 404, and `/metrics` on the management port listed the `ofe_*` families.
