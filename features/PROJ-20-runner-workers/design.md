# Design: PROJ-20 Fresh Check Workers per Job in the Runner

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- runner
|   +-- RunnerServer                 unchanged protocol loop; a job is handed to a JobChecks:
|   |                                in production the worker pool, in protocol tests the old
|   |                                in-process LocalChecks; the next run only starts after the
|   |                                previous job's workers are gone and the runner's own
|   |                                writable locations are cleaned
|   +-- RunnerProtocol / RunnerMessages
|   |                                runner protocol v4: a result entry with a response may carry
|   |                                evidenceSha256 {path → hex}, nothing else changes
|   +-- RunnerHost                   Yama check at startup → runner.isolation_degraded (once)
|   +-- worker/                      (new) everything about worker processes
|       +-- WorkerSettings           checkWorkerMaxHeap, JVM command (same java, same class path),
|       |                            60 s ready limit
|       +-- PluginBytes              the plug-in JAR bytes captured once at startup, by file name,
|       |                            with the SHA-256 the registry was built from
|       +-- WorkerProcess            runner side of one worker: start (setsid, private directory as
|       |                            cwd/HOME/TMPDIR/java.io.tmpdir), authenticated socket, stderr
|       |                            (64 KiB to the log), requests and their answers, death, stop
|       +-- WorkerJob                one job: groups statements by source (built-in / each JAR /
|       |                            external), starts the needed workers in parallel, waits until
|       |                            all are connected, then lets them load, runs the statements
|       |                            with one global checkParallelism, timeouts measured by the
|       |                            runner, seals evidence, answers validate, stops everything
|       +-- WorkerChecks             the JobChecks of production: one WorkerJob at a time
|       +-- VerificationWorkers      startup: one short-lived worker per JAR checks classes
|       |                            against the manifest (PLUGIN_MANIFEST_MISMATCH as today)
|       +-- WorkerMain               main class of the worker process (same JAR)
|       +-- WorkerMessages           the internal, unversioned worker protocol (JSON lines)
|       +-- MemoryJarLoader          class loader over the verified JAR bytes held in memory
+-- registry
|   +-- PluginDirectory              class/manifest matching reusable for one in-memory JAR;
|   |                                private copies can be made below a given folder
|   +-- CheckRegistry                knows the file each registered JAR was read from
+-- execution
|   +-- CheckExecutor                a sealed evidence file whose bytes changed →
|   |                                CHECK_OUTPUT_INVALID (DIGEST_MISMATCH)
|   +-- AcceptedEvidence             carries the seal (SHA-256) when there is one
+-- evidence/EvidenceAssembly        bytes read for the report must still match the seal
+-- events/OfeEvent                  runner.worker_started, runner.worker_stderr,
                                     runner.worker_failed, runner.isolation_degraded
+-- config/ConfigKey                 checkWorkerMaxHeap / OFE_CHECK_WORKER_MAX_HEAP /
                                     --check-worker-max-heap

off-engine-server
+-- OfeMetrics                       histogram ofe_runner_worker_start_seconds, fed by
                                     runner.worker_started

off-engine-cli
+-- ofe runner                       registry from manifests only; JAR bytes captured;
|                                    verification workers; worker pool; Yama warning; ready file
|                                    and private directories on run/ of the job volume
+-- --check-worker-max-heap          new permitted runner setting

deploy/compose.test.yml, runner-e2e compose
+-- runner: 3 GiB, more processes, no /tmp, runner JVM with a small heap
```

## B) Data Model
- **Source** of a statement: `built-in`, `plug-in <jar file>` or external. One worker per Java source used by a job.
- **Worker private directory:** `run/w-<jobId>/<n>/` on the job volume (`0700`), the worker's working, home and temporary directory; deleted before the next job.
- **Runner's own locations:** `run/` holds the socket, the ready file (new default place, AC-17) and the per-job directories. Before every job, everything else in `run/` is deleted.
- **JAR bytes:** kept in the runner's memory from startup (registered SHA-256); sent to the worker over its socket, never read from disk again.
- **Evidence seal:** per evidence path the SHA-256 the runner computed when the statement reported; travels in `result` (protocol v4) and in `AcceptedEvidence`.
- Nothing persistent; no new state.

## C) Technical Decisions
- **Same binary, new JVM per source and job.** A worker is `java -cp <same class path> WorkerMain`, started with `setsid` on Linux so its whole session can be ended, `-Xmx<checkWorkerMaxHeap>`, attach mechanism and perf data files off (a sibling must not attach an agent through the JVM's attach socket), `ExitOnOutOfMemoryError`. Standard output is discarded, standard input carries only a one-time token.
- **Unix socket, authenticated before any untrusted code runs.** The runner listens on a per-job socket, every worker connects and presents its token; only when all workers of the job are connected is the listening socket deleted and the `load` sent. No plug-in code of the job (and no external check) runs before that, so nobody can impersonate the runner or a sibling. Unix sockets cannot be reopened through `/proc/<pid>/fd`, unlike pipes.
- **Messages are bound to their worker.** The runner only accepts an answer on the socket of the worker it sent the request to, for a request still open; a worker cannot report for another source's statement.
- **Code integrity from memory.** Classes are defined from the JAR bytes the runner sent (checked against the registered SHA-256 once more); a file swapped in the worker's directory changes nothing. Manifest and definitions are data, checked by digest.
- **Readiness = connected and loaded.** Not connected or not loaded within 60 s → `RUNNER_FAILED` (AC-12). A load that fails (static initialiser throws) or a worker that dies afterwards → that source's open statements `CHECK_FAILED` (AC-10). Each statement's timeout starts when it is handed to a ready worker, so start time never counts (AC-16); the whole job deadline is moved by the start time as well, at most by 20 s so the result still arrives within the OFE's grace.
- **Parallelism and timeouts stay in the runner.** One pool of `checkParallelism` slots serves all workers and external checks. A statement that times out is answered `timedOut`; the worker is told to abandon it and keeps serving (AC-13).
- **Lifetime.** After `result`, workers whose source has no `DefinitionPlugin` in the job are stopped at once; the others stay until `validated`, the next `run` or the OFE's disconnect. Stopping ends the process session (SIGTERM, SIGKILL after 5 s), every remaining descendant of the runner (in the container the runner is PID 1, so orphans are its children) and deletes the private directories.
- **Startup without plug-in code in the runner.** The runner builds its registry from manifests only, captures the JAR bytes (with or without allowlist) and starts one verification worker per JAR, one after the other; any problem it reports stops startup with the same code and message as before. Built-in checks are engine code from the same JAR; the runner still reads their definitions, but `execute` only runs in workers.
- **Sealed evidence (v4).** The runner hashes every referenced evidence file when the result arrives (also for external checks) and sends `evidenceSha256`. The OFE compares when it accepts the evidence and again when it reads the bytes for the report; a change gives `CHECK_OUTPUT_INVALID` with `DIGEST_MISMATCH`. In local mode and the CLI there is no seal and nothing changes.
- **Yama.** At startup on Linux the runner reads `/proc/sys/kernel/yama/ptrace_scope`; missing or `0` → one WARN `runner.isolation_degraded`, then it runs.
- **Metric.** `ofe_runner_worker_start_seconds` is a histogram in the OFE's metrics (`/metrics` of `ofe serve`), recorded from `runner.worker_started`. The runner has no network and no metrics port, so it cannot be scraped there: the runner logs `runner.worker_started` and sends the start times with the job's `result` as the optional member `workerStarts` (source, `durationMs`); the OFE logs them again and records them. This optional member is the second addition to `result` in v4 next to the evidence digests (decided on #85, spec revised in #86). The OFE treats the reported times as untrusted, like the statements' run times (PROJ-15 EC-5): a start longer than the time the OFE waited for the result is left out, each source counts once, and there are never more starts than statements in the job.

## D) Dependencies
- No new packages

## E) Backend Needed?
No. Engine change only.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none (worker directories live on the existing job volume and are deleted per job)
- **New secrets (names only):** none
- **Feature flag:** none (workers are how the runner works; local mode and CLI are unchanged)
- **Sizing:** runner container memory ≥ runner heap + workers per job × (`checkWorkerMaxHeap` + about 150 MiB JVM overhead); test environment 3 GiB, `pids_limit` 1024. Host setting `kernel.yama.ptrace_scope ≥ 1`.

## Decision Log
- **Unix socket per job with token, opened before any plug-in code runs** | **Alternative:** stdin/stdout pipes | **Trade-off:** pipes can be reopened by a sibling through `/proc/<pid>/fd` (Yama does not cover that); sockets cannot (2026-12-08)
- **Classes from memory** | **Alternative:** URL class loader over a verified file copy | **Trade-off:** a little more code, but a sibling of the same user cannot swap classes between verification and lazy loading (2026-12-08)
- **Ready file and private directories under `run/`** | **Alternative:** a tmpfs for the runner | **Trade-off:** no extra mount; `run/` is cleaned before every job so nothing written by a worker survives (2026-12-08)
- **Verification workers one after the other** | **Alternative:** all at once | **Trade-off:** slower start with many JARs, but bounded memory at startup (2026-12-08)
- **Old in-process mode kept for protocol tests** | **Alternative:** workers everywhere | **Trade-off:** unit tests of the protocol stay fast; `ofe runner` always uses workers (2026-12-08)
