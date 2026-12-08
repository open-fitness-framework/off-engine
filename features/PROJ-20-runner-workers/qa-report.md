# QA Report: PROJ-20 Fresh Check Workers per Job in the Runner (#85)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-08 · **Commit:** see the pull request (head of `factory/85`)

## Result
**Production-ready:** Yes (the metric transport was decided on #85, see "Decision on worker start times")
- Acceptance criteria: 21 of 21 implemented; AC-18's container tests (`WorkerContainerE2EIT`) run only in the pipeline's test environment (image and Docker), not in the factory container
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (open)

## Acceptance Criteria
- ✅ AC-1: Java checks run in worker processes, one per source; a source without statements gets none. `WorkerRunnerTest.javaChecksRunInAFreshWorkerPerJob…` (the evidence carries the pid of a process that is not the runner), `PluginValidationTest.workersRunThePlugins…` (built-in and two plug-in JARs, markers from worker pids only), `PluginIsolationIT` (runnable JAR).
- ✅ AC-2: fresh workers per job, started in parallel; after each job no worker pid is left and the worker directories are deleted (`WorkerRunnerTest`, `workerPids()` empty, worker root empty, wipe called). Workers with `DefinitionPlugin`s live until `validated` (`PluginValidationTest`, AC-11 case).
- ✅ AC-3: the runner registry is built from manifests only; the manifest check runs in one verification worker per JAR with the same codes (`PluginValidationTest.verificationWorkersCheckEveryJarOutsideTheRunner`, `…ClassesDoNotMatchItsManifest…` compares with the in-process `PLUGIN_MANIFEST_MISMATCH`); canary markers only from worker processes (`PluginIsolationIT`, `WorkerContainerE2EIT`).
- ✅ AC-4: workers get the registered bytes and verify their SHA-256 before loading; a JAR overwritten after startup changes nothing (`PluginValidationTest.aJarReplacedOnDiskAfterStartup…`, `WorkerMainTest.aJarWhoseBytesDiffer…`, `MemoryJarLoaderTest`).
- ✅ AC-5: identical records to local mode (`WorkerRunnerTest`, `PluginValidationTest`); `checkParallelism` bounds statements across workers (one supervisor pool per job); `checkTimeout` per statement (AC-13 test).
- ✅ AC-6: static state is fresh in every job (`count=1` in two consecutive jobs, `WorkerRunnerTest`); container test: canary finds none of the previous job's files (`WorkerContainerE2EIT`).
- ✅ AC-7: worker `HOME`, `TMPDIR`, `java.io.tmpdir` are its private directory; `/tmp` tmpfs removed from both compose files; `run/` wiped between jobs (`RunnerHostTest`); only accepted evidence remains (unchanged PROJ-8 path).
- ✅ AC-8: per-job socket with one-time tokens, answers accepted only on the worker they were sent to, JVM attach off; container test: the attacker cannot open `/proc/<pid>/mem` of any other process (asserted when `ptrace_scope` ≥ 1) and reaches no socket (`WorkerContainerE2EIT`).
- ✅ AC-9: limitations documented in `docs/operations.md` ("Check workers", accepted limitations), including the remaining race and external checks' streams.
- ✅ AC-10: `System.exit` in a worker → only its open statements `CHECK_FAILED`, other statements keep their results, the runner continues (`WorkerRunnerTest.aWorkerThatDiesFailsOnlyItsOpenStatements`); static initialiser that throws (`PluginValidationTest.aStaticInitialiserThatThrows…`); container test with an exit plug-in.
- ✅ AC-11: a worker that dies during `validate` → its records `DEFINITION_PLUGIN_FAILED`, the others judged normally (`PluginValidationTest.workersRunThePlugins…`, halt plug-in).
- ✅ AC-12: not ready in time, not startable, JVM exits at once → `RUNNER_FAILED`, no report, other workers stopped (`WorkerRunnerTest`, three tests).
- ✅ AC-13: timeout → `CHECK_TIMEOUT`, the same worker runs the next statement (`WorkerRunnerTest.aTimeoutLeavesTheWorkerRunning…`).
- ✅ AC-14: stderr at most 64 KiB, escaped, `runner.worker_stderr`; stdout discarded (`WorkerRunnerTest.stderrIsLoggedEscapedAndAtMost64KiB`, `WorkerProcessTest`).
- ✅ AC-15: `checkWorkerMaxHeap` (file, env, CLI), default 1 GiB, `-Xmx` on every worker incl. verification workers, invalid → `INVALID_CONFIG` (`WorkerSettingsTest`, `RunnerCommandTest`).
- ✅ AC-16: `runner.worker_started` with source and duration; histogram `ofe_runner_worker_start_seconds` (`OfeMetricsTest`); start time never counts against `checkTimeout` (job deadline moves by the start, at most 20 s); the times reach the OFE through `workerStarts` in `result` and are filtered as untrusted. See "Decision on worker start times".
- ✅ AC-17: `--probe` unchanged; ready file now `run/ofe-runner.ready` on the job volume, no `/tmp` needed (`RunnerCommandTest`).
- ✅ AC-18: compose files: 3 GiB, 1024 processes, runner heap via `JAVA_OPTS`, no `/tmp`; `WorkerContainerE2EIT` covers AC-3, AC-6, AC-8, AC-10, AC-20 against the built image (pipeline only).
- ✅ AC-19: `docs/operations.md`, `docs/stack.md`, `CHANGELOG.md` updated (worker model, sizing rule, `/tmp`, setting, events, metric, limitations, Yama, protocol v4).
- ✅ AC-20: protocol v4 with `evidenceSha256`; a file changed after its check reported → `CHECK_OUTPUT_INVALID` (`DIGEST_MISMATCH`), other records unaffected (`WorkerRunnerTest.evidenceChangedAfterItsCheckReported…`, `EvidenceSealTest`, `RunnerMessagesTest`, `WorkerContainerE2EIT`).
- ✅ AC-21: one WARN `runner.isolation_degraded` for `0`, garbage or missing Yama; nothing for ≥ 1 (`RunnerHostTest`).

## Edge Cases
- ✅ EC-1: no worker for a job with only external checks (sources come from Java statements only); external checks run in the runner as before, also next to workers (`WorkerRunnerTest`, `LogLeakIT`).
- ✅ EC-2: one worker per source, global `checkParallelism` (built-in + two plug-in JARs in `PluginValidationTest`).
- ✅ EC-3: static initialiser that throws → verification problem at startup, `CHECK_FAILED` in a job.
- ✅ EC-4: 100 KiB stderr → 64 KiB logged.
- ✅ EC-5: a child process of a worker is gone before the next job (`WorkerRunnerTest.childProcessesOfAWorker…`).
- ✅ EC-6: workers are children of the runner in their own sessions; the runner is PID 1 in its container, so they end with it (container behaviour, not testable here).
- ✅ EC-7: the server ends the job (`endJob`) before the next job's thread starts and when the OFE disconnects.
- ✅ EC-8: sizing rule documented.
- ✅ EC-9: unreferenced files are discarded (unchanged PROJ-6 path).
- ✅ EC-10: documented as the remaining race.
- ✅ EC-11: degraded host → warning, jobs run (`RunnerHostTest`).

## Bugs
- None open. Found and fixed during QA: the wipe at the start of a job deleted the job's private directory in `run/`, so external checks of a job failed with `CHECK_FAILED` (found by `LogLeakIT`; regression test `WorkerRunnerTest.anExternalCheckOfAJobWithWorkersRuns…`); a missing job volume was created by the runner instead of failing (`RunnerCommandTest.aMissingJobDirectoryIsAnInternalError`); the worker start times were read after the job's workers were stopped, so the OFE never got them; every worker wrote an SLF4J info line to stderr; an `execute` without `definition` ended the worker with an NPE instead of a protocol error.

## Security
- Worker channel: Unix socket in a `0700` directory, one-time token per worker, `load` only after all workers authenticated, socket deleted then; answers matched per worker. JVM attach and perf data off. Plug-in classes only from verified bytes in memory.
- Remaining, documented: same-user signals and file access within a job, the race before a statement reports, external checks' standard streams via `/proc/<pid>/fd`.
- No record contents, tokens or keys in logs; worker stderr escaped and capped.

## Decision on worker start times
Resolved: to make `ofe_runner_worker_start_seconds` visible at all (the runner has no metrics port), `result` also carries an optional `workerStarts` member, which the OFE logs and records. The human chose this option on #85 and revised the spec (#86, AC-16, AC-20). The OFE filters the reported times as untrusted (longer than the wait, duplicate sources, more starts than statements are left out); `RunnerRoundTripTest.implausibleWorkerStartsAreIgnored` covers this.

## Automated Tests
- Unit/integration (core): `WorkerRunnerTest` (10), `PluginValidationTest` (+5), `WorkerMainTest` (7), `WorkerSettingsTest`, `WorkerChecksTest`, `WorkerProcessTest`, `MemoryJarLoaderTest`, `RunnerHostTest`, `EvidenceSealsTest`, `EvidenceSealTest`, `RunnerMessagesTest` (+2); server `OfeMetricsTest` (+1); CLI `RunnerCommandTest` (+1). Workers in tests run with the coverage agent.
- E2E: `PluginIsolationIT` and `RunnerProcessIT` (runnable JAR); `WorkerContainerE2EIT`, `ContainerRunnerE2EIT` (built image, pipeline).

## Screenshots
None (no UI).
