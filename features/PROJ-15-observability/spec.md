# PROJ-15: Application Observability (Structured Logs, `/metrics`)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-13 (HTTP service), PROJ-14 (runner), and the events of PROJ-5 to PROJ-12 it logs
- Changes PROJ-14's runner protocol from v1 to v2 (AC-14)
- Used by the combined deployment (Grafana Alloy collects stdout logs and scrapes metrics)

## User Stories
- As an operator I want structured logs with stable event names so that dashboards and alerts keep working when wording changes.
- As an operator I want to follow one request and its job through all log lines so that I can investigate a failure quickly.
- As an operator I want metrics on jobs, checks, downloads and the runner so that I can see load, failures and slow checks.
- As a data protection officer I want logs and metrics free of record contents, tokens, keys and client identities in metric labels so that observability does not create a second copy of sensitive data (OFF 0.3 §13).

## Out of Scope
- Shipping logs and metrics (Grafana Alloy, Loki, Prometheus), dashboards, alerts and the watchdog (combined deployment)
- Tracing (OpenTelemetry spans)
- Metrics from the runner process itself or from the CLI
- Log retention

## Acceptance Criteria

**Logs**
- [ ] AC-1: Given `ofe serve` or `ofe runner`, then every log line on stdout is one JSON object with at least `ts` (UTC, RFC 3339), `level` and `event` as top-level members, and the event's fields (AC-3) as top-level members next to them; given the CLI, then logs go to stderr as readable text by default and as JSON lines with `--log-format json`.
- [ ] AC-2: Given the log level (default `INFO`, configurable: `ERROR`, `WARN`, `INFO`, `DEBUG`), then lines below it are not written.
- [ ] AC-3: Given the event catalogue (`service.started`, `service.stopping`, `config.loaded`, `job.accepted`, `job.started`, `job.finished`, `download.finished`, `download.failed`, `check.finished`, `report.issued`, `runner.connected`, `runner.lost`, `runner.mismatch`, `auth.rejected`, and `http.request` at `DEBUG`), then each event is emitted at the matching point with exactly its documented fields, and the catalogue (names, levels, fields) is documented in `docs/operations.md`. This list is the minimum: events the code logs beyond it (e.g. PROJ-3's `health.up` and `health.down`) stay and are documented in the same catalogue in the same form, and an existing line at one of these points uses the catalogue's name (e.g. `job.queued` becomes `job.accepted`).
- [ ] AC-4: Given `job.*`, `download.*`, `check.finished` and `report.issued`, then they carry `jobId`; job events carry `client` (the subject, PROJ-13); `job.finished` carries status, duration, number of statements and the report id or the problem code.
- [ ] AC-5: Given a request with an `X-Request-Id` header (up to 128 characters of `[A-Za-z0-9._-]`), then that value is used; otherwise a new id is generated; every log line of that request and of the job it created carries it as `requestId`, including the runner's lines for that job (AC-14), and the response returns it in `X-Request-Id`.
- [ ] AC-6: Given `http.request`, then it logs method, route template (`/v1/jobs/{id}`, never the concrete id), status and duration.
- [ ] AC-7: Given `auth.rejected`, then it logs the internal reason code and the client address from `X-Forwarded-For`, never the token or any claim.
- [ ] AC-8: Given a test that runs a full job with known record values, details, evidence contents, a check writing to stdout and stderr, a bearer token, a signing key and a download URL with a query string, then no log line of `serve`, `runner` or the CLI contains any of these values, except up to 64 KiB of the check's stderr (PROJ-11) and the URL's scheme, host and path.

**Metrics**
- [ ] AC-9: Given `metrics.enabled` is false (default), then no metrics port is opened; given it is true, then metrics are served in Prometheus text format at `/metrics` on a separate management port (default 9464, configurable), and the API port has no `/metrics`.
- [ ] AC-10: Given metrics are on, then they include `ofe_jobs_total` (`status`, `code`), `ofe_jobs_queued`, `ofe_jobs_running`, `ofe_job_duration_seconds` (`status`), `ofe_checks_total` (`check`, `result`, `replaced`), `ofe_check_duration_seconds` (`check`), `ofe_downloads_total` and `ofe_download_bytes_total` (`result`), `ofe_reports_issued_total`, `ofe_runner_up`, `ofe_auth_rejected_total`, `ofe_build_info` (`version`, `commit`, `registry_digest`) and the standard JVM metrics.
- [ ] AC-11: Given any metric, then no label contains a subject, job id, report id, URL, host name or record value; label values come only from fixed sets (statuses, codes) or the registry (check ids).
- [ ] AC-12: Given a job run, then the counters and histograms change exactly as the job did (one job, its statements with their outcomes, its downloads), checked by a test that scrapes before and after.
- [ ] AC-13: Given `checks.runner=remote`, then the OFE records check counts and durations from the runner's results, with each statement's duration taken from the run time the runner reports for it (AC-14); the runner opens no port.

**Runner protocol**
- [ ] AC-14: Given the runner protocol, then it is `…/ofe/runner-protocol/v2`: `run` additionally carries the job's `requestId` (AC-5), and every statement entry in `result`, including the markers `crashed`, `timedOut` and `noResult`, additionally carries the statement's run time measured by the runner; everything else of v1 (PROJ-14 AC-4 to AC-8) stays, and an OFE and a runner with different protocol versions are detected by `hello` (`RUNNER_MISMATCH`, PROJ-14 AC-5).

## Edge Cases
- EC-1: An `X-Request-Id` longer than 128 characters or with other characters → ignored, a new id is generated.
- EC-2: Logging fails (stdout closed) → the service keeps working; no job fails because of logging.
- EC-3: A check id with characters not allowed in Prometheus label values → escaped per the text format, never dropped.
- EC-4: The management port is already in use → startup fails with a clear message (only when metrics are on).
- EC-5: The runner reports a run time that is missing, negative or longer than the time between sending `run` and receiving `result` → that duration is not recorded; the statement's result is handled as before (the runner is untrusted, PROJ-14).

## Technical Requirements (optional)
- SLF4J with Logback; the JSON lines come from the project's own Logback encoder (`docs/stack.md`), because Logback's `JsonEncoder` has fixed field names (`timestamp` in epoch milliseconds, the event's fields nested in `kvpList` or `mdc`) and `logstash-logback-encoder` needs Jackson 2; event names and fields defined in one place in code.
- `docs/operations.md` gets the event catalogue, the metrics list and the management port for the combined deployment.

## Open Questions
- [ ] _none_

## Product Decisions
- JSON logs on stdout for `serve` and `runner`, readable text on stderr for the CLI (2026-12-05).
- A fixed, documented event catalogue with stable names and fields (2026-12-05).
- Request ids from the gateway are kept and propagated into the job, so one request can be followed through all lines (2026-12-05).
- Metrics are off by default and served on a separate management port that the gateway does not route (2026-12-05).
- Metric labels are low-cardinality and anonymous: no subjects, ids, URLs or hosts (2026-12-05).
- The runner exposes nothing; the OFE measures checks from the runner's results (2026-12-05).
- Revision after the `/to-factory` pre-check (2026-12-06): the log lines need `ts` and `event` as top-level members, as `docs/operations.md` promises the combined deployment, so they come from the project's own Logback encoder instead of Logback's `JsonEncoder`, whose field names are fixed; `logstash-logback-encoder` was ruled out because it needs Jackson 2, which the stack excludes.
- Runner protocol v2 (2026-12-06): with `checks.runner=remote`, the production mode, the OFE receives one `result` per job, and the statements in it ran in parallel, so it cannot measure per-check durations itself; without them the metric for spotting slow checks would stay empty. The runner therefore reports each statement's run time, and `run` carries the request id so that the runner's lines for a job can be followed too. The runner still opens no port, and the OFE treats the reported times as untrusted (EC-5).
- The event list of AC-3 is the minimum, not a closed set: events other features already log, such as PROJ-3's `health.up` and `health.down`, stay and join the catalogue (2026-12-06).
