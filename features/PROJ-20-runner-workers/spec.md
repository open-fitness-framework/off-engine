# PROJ-20: Fresh Check Workers per Job in the Runner

**Status:** Planned
**Created:** 2026-12-08

## Dependencies
- PROJ-6 (execution rules, failure mapping, `checkParallelism`, `checkTimeout`)
- PROJ-11 (process controls for external checks: private directories, killed process trees, Linux limits), as the model for worker processes
- PROJ-14 (check runner, one job at a time, job directories, `RUNNER_FAILED`, `ofe runner --probe`, the runner's container settings)
- PROJ-15 (log events and metrics)
- PROJ-19 (manifest-only registration, the manifest consistency check, `validate` / `validated` and `DEFINITION_PLUGIN_FAILED`)

## User Stories
- As an operator I want every job's Java checks to run in fresh processes that disappear with the job, so that a malicious plug-in cannot carry one customer's data into the next job's public evidence.
- As a report consumer I want a plug-in to be unable to alter the results of other checks in the same job, so that a record attributed to a check really comes from that check.
- As an operator I want a plug-in that crashes or calls `System.exit` to cost only its own records, so that one buggy plug-in does not fail whole jobs.
- As an operator I want to see what the worker processes cost (start time, memory) and how to size the runner, so that I can run them reliably.

## Out of Scope
- External checks: they already run as one process per statement (PROJ-11) and are unchanged
- `ofe assess` (CLI) and `ofe serve` with `checks.runner=local`: they keep running checks in their own process, as documented and warned about (PROJ-19)
- Separate OS users, PID or mount namespaces per worker; preventing a worker from sending signals to its siblings (accepted limitation, see AC-9)
- One process per statement
- A timing budget as an acceptance criterion; the cost is made visible instead (AC-16)
- Changes to the OFE–runner protocol (stays v3) or to reports
- The plug-in allowlist (PROJ-21) and pinning external check directories (PROJ-25)

## Acceptance Criteria

**Workers**
- [ ] AC-1: Given `ofe runner` executes a job, then all Java check code of that job (`execute` and `DefinitionPlugin`s) runs in **worker processes**: one worker per source used by the job, where the built-in checks are one source and each plug-in JAR is its own source; a source without statements in the job gets no worker; a job with only external checks starts no worker.
- [ ] AC-2: Given a job, then its workers are started for this job only and start in parallel; a worker lives until the job's `result` is sent and, if the job has a `validate`, until `validated` is sent; before the runner starts the next job's `run`, every worker of the previous job and every process it started are gone and their private directories are deleted.
- [ ] AC-3: Given the long-lived runner process, then it runs no check code at all, neither during jobs nor at startup: the manifest consistency check of PROJ-19 (classes against manifest) runs in a short-lived verification worker per plug-in JAR that exits afterwards, with the same outcome and codes (`PLUGIN_MANIFEST_MISMATCH`) as today; a canary plug-in whose static initialiser and constructor leave a marker with the process that ran them shows markers only from worker processes.
- [ ] AC-4: Given a worker, then it runs exactly the plug-in JAR bytes the runner registered at startup (same SHA-256); a JAR file replaced on disk after the runner started does not change what workers run until the runner restarts.
- [ ] AC-5: Given the same order, data, checks and configuration, then the report's records are identical with workers, with `checks.runner=local` and in the CLI; `checkParallelism` still bounds the number of statements running at the same time across all workers of a job, and `checkTimeout` applies per statement as today.

**No carry-over between jobs**
- [ ] AC-6: Given a test plug-in that, in job A, stores data in static fields and writes a marker file into every location it can write to, when job B runs the same plug-in, then B's worker finds none of A's data: its static fields are fresh and no marker file exists anywhere it can read.
- [ ] AC-7: Given a worker, then it can write only into the output directories of its own statements (PROJ-6) and into a private temporary directory of its own (also its `java.io.tmpdir`, `TMPDIR` and `HOME`); there is no writable location shared between workers or kept across jobs (the runner container's shared `/tmp` is removed or not writable for workers); after the job, only accepted evidence files remain (PROJ-8).

**No tampering between sources**
- [ ] AC-8: Given two workers of the same job, then neither can read or modify the other's memory (no `ptrace`, no access to `/proc/<pid>/mem` or similar) or files; a test plug-in that tries both against the built-in checks' worker fails, and the built-in checks' records are exactly as without that plug-in.
- [ ] AC-9: Given a worker that kills a sibling worker (a documented, accepted limitation: same OS user), then the killed worker's unfinished statements become `CHECK_FAILED` (AC-10); no record is forged, and `docs/operations.md` states this limitation.

**Failures**
- [ ] AC-10: Given a worker that dies after it started (a plug-in calls `System.exit`, an `OutOfMemoryError`, a static initialiser that throws, killed from outside), then only its own source's statements without a result become `CHECK_FAILED` (PROJ-6), all other statements keep their results, and the job ends with a report; the runner itself keeps running.
- [ ] AC-11: Given a worker dies while its `DefinitionPlugin`s judge a `validate`, then its records in that `validate` are answered as `DEFINITION_PLUGIN_FAILED` (PROJ-19 AC-13); the other records are judged normally.
- [ ] AC-12: Given a worker that cannot be started, or that is not ready 60 seconds after its start (process or memory limit reached, JVM fails to start), then the job fails with `RUNNER_FAILED` and no report (PROJ-14), and its other workers are stopped.
- [ ] AC-13: Given a statement that exceeds `checkTimeout` inside a worker, then the record is `CHECK_TIMEOUT` as today; the worker keeps running the source's other statements and is stopped at the end of the job (AC-2).
- [ ] AC-14: Given a worker's standard error output, then at most 64 KiB per worker go to the runner's log (event `runner.worker_stderr`, control characters escaped, as for external checks in PROJ-11) and nothing of it into a report; a worker's standard output is never interpreted as a result.

**Resources and visibility**
- [ ] AC-15: Given the check setting `checkWorkerMaxHeap` (`OFE_CHECK_WORKER_MAX_HEAP`, `--check-worker-max-heap`; bytes; default 1 GiB; a permitted runner setting), then every worker, including verification workers, runs with at most that heap; a value that is not a positive number of bytes stops startup with `INVALID_CONFIG`.
- [ ] AC-16: Given a worker start, then the runner logs `runner.worker_started` (job, source, start duration) and records the start duration in the metric `ofe_runner_worker_start_seconds` (histogram, PROJ-15); the start time of a worker does not count against any statement's `checkTimeout`.
- [ ] AC-17: Given `ofe runner --probe`, then it still answers as specified in PROJ-14 AC-19 without the shared `/tmp`.

**Test environment and documentation**
- [ ] AC-18: Given the test environment (PROJ-2), then the runner container's memory limit is raised to 3 GiB and its process limit is large enough for the workers; the end-to-end tests of AC-3, AC-6, AC-8 and AC-10 run against the `ofe` and `runner` containers of the built image.
- [ ] AC-19: Given `docs/operations.md`, `docs/stack.md` and the CHANGELOG, then they describe the worker model, the sizing rule (runner process plus workers per job times `checkWorkerMaxHeap`), the removed shared `/tmp`, the new setting, events and metric, and the accepted limitation of AC-9; the CHANGELOG lists the larger memory need of the runner container under "Changed".

## Edge Cases
- EC-1: A job whose statements all belong to external checks → no worker is started; behaviour as today.
- EC-2: A job with statements of three plug-ins and built-in checks → four workers start in parallel; the global `checkParallelism` bounds the statements running at once across them.
- EC-3: A plug-in's static initialiser throws inside its worker → its statements are `CHECK_FAILED` (AC-10); at runner startup the same plug-in already stops the verification worker, which reports `PLUGIN_MANIFEST_MISMATCH` or a load failure as today.
- EC-4: A worker writes more than 64 KiB to standard error → only the first 64 KiB are logged (AC-14).
- EC-5: A worker starts child processes (Java plug-ins must not, but a malicious one may) → they are part of the worker's process tree and are gone before the next job starts (AC-2).
- EC-6: The runner process dies while workers run → the job fails with `RUNNER_FAILED` (PROJ-14 AC-14), and no worker outlives the runner.
- EC-7: The OFE cancels a job (deadline plus 30 s, PROJ-14 AC-16) → the runner stops all its workers before it accepts the next job.
- EC-8: `checkWorkerMaxHeap` is larger than the container's memory → workers may be killed by the container's memory limit → AC-10 or AC-12; `docs/operations.md` gives the sizing rule.

## Technical Requirements (optional)
- Workers are the same image and binary as the runner; the worker protocol between runner and worker is internal and not versioned publicly.
- New events `runner.worker_started` and `runner.worker_stderr`, the metric `ofe_runner_worker_start_seconds` and the setting `checkWorkerMaxHeap` in the documented enums and in `docs/operations.md`.

## Open Questions
- [ ] _none_

## Product Decisions
- One worker per source per job (2026-12-08): built-in checks are one source, each plug-in JAR its own. This closes both remaining gaps from the plug-in security review: data carried into the next job's public evidence, and plug-ins forging other checks' results in the same job. One worker per job was rejected because plug-ins could still tamper with each other and the built-ins; one per statement because of its start cost.
- The long-lived runner runs no check code (2026-12-08): also the PROJ-19 consistency check moves into short-lived verification workers, since static initialisers are code.
- Isolation bar: separate processes without access to each other's memory or files, private writable directories, nothing writable survives a job (2026-12-08). Separate OS users and namespaces were rejected because they need privileges the hardened runner container doesn't have; the remaining ability to send signals allows sabotage (inconclusive records), never forgery, and is documented.
- Failure mapping (2026-12-08): a worker that dies after starting costs only its own source's unfinished statements (`CHECK_FAILED`), during `validate` its records (`DEFINITION_PLUGIN_FAILED`); a worker that cannot be started fails the job (`RUNNER_FAILED`), because infrastructure problems must not produce polluted reports (PROJ-14).
- Memory is a setting, `checkWorkerMaxHeap`, default 1 GiB per worker (2026-12-08); splitting the container's memory automatically was rejected because jobs with many sources would starve every worker.
- Start cost is made visible (metric, log), not budgeted in a test (2026-12-08): timing tests are flaky on CI; worker start time never counts against `checkTimeout`, so slow starts never become false timeouts.
- The CLI and `checks.runner=local` keep running checks in-process (2026-12-08): they are the documented trusted modes of PROJ-19.
