# Design: PROJ-15 Application Observability (Structured Logs, `/metrics`)

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI nor Logback)
+-- events
|   +-- OfeEvent               THE event catalogue: one entry per event with its name, level and
|   |                          fields (required and optional). Every log line of the OFE is
|   |                          written through it; a field that is not in the catalogue entry is
|   |                          refused (tests), so names and fields live in exactly one place
|   +-- EventListener          "tell me about every event", whether or not its level is logged;
|   |                          the metrics listen here, so logs and metrics never disagree
|   +-- LogContext             the request id and job id of the current request or job; carried
|                              into every thread a job starts (downloads, checks, external check
|                              output readers) so their lines carry the same ids
+-- execution
|   +-- CheckRunner            now returns each statement's raw outcome WITH its run time
|   +-- LocalChecks            measures each statement's run time itself
|   +-- CheckExecutor          writes `check.finished` (check id, result, replacement code, run
|                              time) once per statement it judged
+-- runner
|   +-- RunnerProtocol         …/ofe/runner-protocol/v2
|   +-- RemoteChecks           sends the job's request id in `run`; takes each statement's run
|   |                          time from `result` and keeps it only if it is plausible (EC-5)
|   +-- RunnerServer           puts the request id of `run` on all its lines for that job and the
|                              measured run time on every `result` entry (markers included)
+-- download, report           `download.started|finished|failed`, `report.issued`

off-engine-server (Javalin)
+-- RequestIds                 X-Request-Id: taken when valid, otherwise generated; echoed in
|                              the response; `http.request` at DEBUG with the route template
+-- GatewayTokens              `auth.rejected` with a fixed reason code and the X-Forwarded-For
|                              address (sanitised), never the token or a claim
+-- JobService                 `job.accepted|started|finished` with jobId, client and the
|                              request id; the job keeps the request id of the POST that made it
+-- metrics/OfeMetrics         the Prometheus registry: listens to the events, reads queue and
|                              running counts and runner state when scraped, build info, JVM
+-- metrics/ManagementServer   a second, small Javalin on the management port: only /metrics

off-engine-cli
+-- logging/JsonLineEncoder    our own Logback encoder: one JSON object per line with `ts`,
|                              `level`, `event`, context ids and the event's fields at top level
+-- logging/TextLineEncoder    the readable CLI form: time, level, event, key=value …
+-- logging/Logging            switches the output: serve/runner → JSON on stdout; other
|                              commands → text on stderr, JSON with --log-format json; level
+-- ofe serve / ofe runner     log.level, metrics.enabled, metrics.port
```

## B) Data Model
Nothing is stored. Two kinds of output exist only while the process runs:

**A log line** (one per event) has:
- `ts`: UTC time, RFC 3339 with milliseconds (`2026-12-06T18:22:31.123Z`)
- `level`: `ERROR`, `WARN`, `INFO` or `DEBUG`
- `event`: a name from the catalogue (`job.finished`, …)
- context ids where they apply: `requestId` (every line of a request and of the job it created, in the OFE and in the runner) and `jobId` (every line written while a job runs)
- the event's own fields as top-level members (numbers stay numbers, lists stay lists)
- for an exception only the class names of the exception and its causes (`exception`), never its message
- lines from libraries (Jetty, Javalin) become `library.log` with the logger name and the level only: their messages can quote request lines or URLs

**A metric sample** (Prometheus text format) has a name, labels from fixed sets (statuses, problem codes, results, check ids from the registry) and a value. No label ever holds a subject, a job or report id, a URL, a host name or a record value.

| Metric | Type | Labels | Changes when |
|---|---|---|---|
| `ofe_jobs_total` | counter | `status`, `code` (`none` when no problem) | a job finishes |
| `ofe_jobs_queued`, `ofe_jobs_running` | gauge | – | read when scraped |
| `ofe_job_duration_seconds` | histogram | `status` | a job that started finishes (start → end) |
| `ofe_checks_total` | counter | `check`, `result`, `replaced` (`none` or the replacement code) | a statement with a registered check is judged |
| `ofe_check_duration_seconds` | histogram | `check` | the same, when its run time is known |
| `ofe_downloads_total`, `ofe_download_bytes_total` | counter | `result` (`ok` or the download problem code) | a download ends |
| `ofe_reports_issued_total` | counter | – | a report is signed |
| `ofe_runner_up` | gauge | – | 1 while the runner's hello matched and the link is open (always 0 with `checks.runner=local`) |
| `ofe_auth_rejected_total` | counter | – | a job request is refused (401, or 403 without the role) |
| `ofe_build_info` | gauge (1) | `version`, `commit`, `registry_digest` | fixed |
| JVM: `jvm_memory_*`, `jvm_gc_*`, `jvm_threads_*`, `jvm_classes_*`, `jvm_buffer_pool_*`, `process_*` | | | as the Prometheus Java client registers them |

**Runner protocol v2** (changes against v1 only): `run` carries `requestId`; every entry of `result` carries `runTimeMs`, the statement's run time in whole milliseconds measured by the runner, also for `crashed`, `timedOut` and `noResult`.

Stored in: nothing; logs go to stdout (serve, runner) or stderr (CLI), metrics are computed in memory and lost on restart, as Prometheus expects.

## C) Technical Decisions
- **One catalogue in code, documented from it:** every event is an entry of one list with its level and fields. A test compares that list with the catalogue table in `docs/operations.md`, so the documentation cannot drift from what is logged.
- **Every existing log line joins the catalogue:** the spec's list is the minimum; lines that already existed (`health.up`, `checks.loaded`, `runner.job_sent`, …) keep their meaning and get documented fields. Lines at the spec's points take the spec's names (`job.queued` → `job.accepted`, `runner.ready` → `runner.connected`, `service.shutting_down` → `service.stopping`, the job end lines → `job.finished`).
- **Metrics listen to the same events as the logs:** the engine reports "a check finished", "a download ended", "a report was issued" once; the log line and the counter both come from that one report. This is how "the counters change exactly as the job did" (AC-12) is guaranteed rather than hoped for. Events reach the metrics even when the log level hides them.
- **Request ids travel with the job:** the HTTP layer takes a valid `X-Request-Id` or makes a new one, the job remembers it, the worker and every thread the job starts carry it, and the runner gets it in `run`. Ids are only accepted in the documented shape (1–128 characters of `A–Z a–z 0–9 . _ -`), so a header can never inject text into the logs.
- **Values that could leak are never logged:** no message texts of exceptions or libraries, no URLs beyond scheme, host and path, no tokens, claims, record values or check output except the check's stderr excerpt PROJ-11 already allows. A test runs a full job (HTTP service + runner + external check) with known secret values and searches every log line for them.
- **Durations of checks in runner mode come from the runner, but are not trusted blindly:** a reported time that is missing, negative or longer than the time the OFE waited for the result is ignored (EC-5); the check is still counted.
- **Metrics only on a separate port and only when switched on:** a second small Javalin instance (as decided in #63) serves `/metrics` on `metrics.port` (default 9464) with the service's bind address; the API port has no `/metrics`. A taken port stops `serve` at startup with a clear message (EC-4).
- **Configuration:** `log.level` (`OFE_LOG_LEVEL`, `--log-level`, default `INFO`) for every command including the runner; `metrics.enabled` (`OFE_METRICS_ENABLED`, `--metrics-enabled`) and `metrics.port` (`OFE_METRICS_PORT`, `--metrics-port`) for `serve`; `--log-format text|json` for CLI commands.
- **Logging failures never stop a job (EC-2):** the encoder never throws, and a closed stdout only stops the log output.

## D) Dependencies
- `io.prometheus:prometheus-metrics-core` 1.10.0: counters, gauges, histograms
- `io.prometheus:prometheus-metrics-exposition-textformats` 1.10.0: the Prometheus text format (no protobuf)
- `io.prometheus:prometheus-metrics-instrumentation-jvm` 1.10.0: the standard JVM metrics
- Decided in #63; added to the runtime list in `docs/stack.md`. They bring in only other `io.prometheus` modules.

## E) Backend Needed?
Yes, it is all backend: the OFE is a service and a CLI; this feature changes what they write to their logs and adds the metrics endpoint.

## F) Operations
- **New dependencies → health check:** none (the management port is not a dependency; it is not part of `/readyz`)
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none; metrics are a configuration switch (`metrics.enabled`, off by default), as `docs/operations.md` already says
- `docs/operations.md` gets the event catalogue, the metrics list and the management port for the combined deployment; `observability.metrics` in `.factory/delivery.json` stays `false` (nothing is deployed from this repo)

## Decision Log
- **Decision:** own JSON and text encoders for Logback | **Alternative:** Logback's `JsonEncoder`, `logstash-logback-encoder` | **Trade-off:** a small amount of own code; the other two have fixed field names or need Jackson 2 (spec, 2026-12-06)
- **Decision:** the catalogue is an enum in `off-engine-core` and every line goes through it | **Alternative:** plain SLF4J calls with conventions | **Trade-off:** all ~90 existing log calls change once; in return the "exact fields" rule is enforced by code and tests (2026-12-06)
- **Decision:** metrics subscribe to catalogue events | **Alternative:** separate metric calls next to each log call | **Trade-off:** the listener is process-wide; tests that start several services in one JVM must reset it, but logs and metrics can never disagree (2026-12-06)
- **Decision:** `runTimeMs` (integer milliseconds) as the run time member in `result` | **Alternative:** an ISO 8601 duration string | **Trade-off:** less readable for people, simpler and stricter to validate (2026-12-06)
- **Decision:** `replaced` label holds the replacement code (`CHECK_FAILED`, `CHECK_TIMEOUT`, `CHECK_OUTPUT_INVALID`) or `none` | **Alternative:** `true`/`false` | **Trade-off:** a few more series, but operators see why checks were replaced (2026-12-06)
- **Decision:** `ofe_auth_rejected_total` has no labels; the reason is in the `auth.rejected` line | **Alternative:** a `reason` label | **Trade-off:** keeps exactly the spec's metric shape (2026-12-06)
- **Decision:** library log lines keep only logger name and level | **Alternative:** keep their message | **Trade-off:** less detail from Jetty/Javalin, but their messages can quote request lines with query strings (AC-8) (2026-12-06)
- **Decision:** Prometheus Java client 1.10.0, `/metrics` served by a second Javalin instance | **Alternative:** Micrometer, own registry, the client's own HTTP server | **Trade-off:** decided by the project owner in #63 (2026-12-06)

## Implementation
- **Core (`off-engine-core`, package `events`):** `OfeEvent` (the catalogue: name, level, fields; `line().with(…).log()`, logger `ofe.<event>`, marker `OFE_EVENT`, process-wide `EventListener`s that see every event regardless of the level and can never break the caller), `LogContext` (`requestId` and `jobId` in the MDC, `wrap(…)` carries them into worker threads). Every former log call of core, server and CLI now goes through the catalogue; exceptions are logged as class names only.
- **Runner protocol v2:** `run` carries `requestId`; every `result` entry carries `runTimeMs`, measured per statement by the runner. `RemoteChecks.plausible` drops a missing, negative or too long run time (EC-5, counted in `runner.job_result` as `runTimesIgnored`). `CheckRunner.run` returns `TimedOutcome`s; `CheckExecutor` writes `check.finished` with the run time.
- **Server:** `RequestIds` (header, MDC, `http.request` with the route template), `GatewayTokens` reason codes for `auth.rejected` and a sanitised `X-Forwarded-For`, job events in `JobService` inside the job's context, `OfeMetrics` (listener on the catalogue) and `ManagementServer` (second Javalin instance with only `GET /metrics`); a port in use throws `ManagementPortUnavailableException`, which `ofe serve` turns into `INVALID_CONFIG` (exit code 2). Series without labels-from-data exist from the start; `ofe_checks_total` and `ofe_check_duration_seconds` appear with the first judged statement.
- **CLI:** `logging.Logging` with `JsonLineEncoder` and `TextLineEncoder`; `--log-level`, `--log-format`, `OFE_LOG_LEVEL`, `log.level`. A new configuration replaces only its own appender and the default one of `logback.xml`.
- **Tests:** `OfeEventTest`, `LogContextTest`, `EventCatalogueDocTest` (docs = code), `RunnerRoundTripTest` (run times, request id in the runner), `ObservabilityTest` (AC-4 to AC-6, AC-9 to AC-12, EC-1, EC-2, EC-4), `OfeMetricsTest` (EC-3), `MetricsSetupTest`, `GatewayAuthTest` (AC-7), `RemoteRunnerServiceTest` (AC-13), `LoggingTest` and `OfeLoggingTest` (AC-1, AC-2, EC-2), `LogLeakIT` (AC-8 with the runnable JAR: serve, runner and `ofe assess`).

