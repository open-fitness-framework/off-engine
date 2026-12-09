# QA Report: PROJ-27 Runner Layout Fixes: Job Deadline from the Runner's Settings, Optimizing JIT Compiler in Check Workers (#104)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** the head of `factory/104` (see the pull request)

## Result
**Production-ready:** Yes
- Acceptance criteria: 15 of 15 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: The runner's `hello` carries `checkParallelism` (whole number) and `checkTimeout` (ISO 8601 duration, e.g. `PT1M30S`); the OFE's `hello` has exactly the v4 members with the v5 id; only protocol and digests are compared (`RunnerMessagesTest`: `theRunnersHelloCarriesItsParallelismAndTimeout`, `theOfesHelloKeepsTheMembersOfV4`, `aDifferenceInTheSettingsIsNeverAMismatch`; `RunnerDeadlineTest.aDifferentParallelismAndTimeoutAreNoMismatch`).
- ✅ AC-2: A v4 runner `hello` → `runner.mismatch` with `protocolMatches` false, not ready, probe `HELLO_MISMATCH`, no protocol error (`RunnerDeadlineTest.aV4RunnerIsAMismatch`). A v4 OFE `hello` to a v5 runner → the runner answers with its v5 `hello`, logs `runner.mismatch` (peer `ofe`) and refuses a `run` (`aV5RunnerAnswersAV4OfeAndAcceptsNoJob`).
- ✅ AC-3: Missing, zero, negative, fractional, too large or wrongly typed `checkParallelism`, and missing, zero, negative or unparsable `checkTimeout` → `runner.protocol_error` whose reason starts with the member name; runner not ready, `runner.connected` not logged (`RunnerMessagesTest.aV5RunnerHelloWithAMissingOrBadValueNamesTheMember`, `RunnerDeadlineTest.aV5RunnerHelloWithAMissingOrBadValueIsAProtocolErrorNamingTheMember`).
- ✅ AC-4: The deadline in `run` is `checkTimeout × ⌈statements / checkParallelism⌉` of the runner's `hello`: with the runner at 2 × 40 s and the OFE at 64 × 1 s, five statements get now + 120 s (`theDeadlineFollowsTheRunnersHelloAndANewHelloAfterAReconnect`). `RemoteChecks` no longer receives the OFE's execution settings at all.
- ✅ AC-5: The `result` wait is the deadline above plus 30 s; the `validated` wait is the runner's `checkTimeout` plus 30 s (code review of `RemoteChecks.send` / `validate`; the existing `PluginValidationTest` late-answer tests pass with a fake runner announcing its settings).
- ✅ AC-6: OFE parallelism 4, runner 2, T = 3 s, four statements of 2.1 s: all four records are check results (no `CHECK_TIMEOUT`) and equal to the records of a run with parallelism 1 in both processes; the same with four external checks (`theExampleOf97GivesNoTimeoutAndTheRecordsOfASequentialRun`, `theExampleOf97HoldsForExternalChecks`). Before the fix the OFE would have sent a deadline of one round (3 s), cutting the runner's second round short. Signing of the report is unchanged by this fix and covered by the existing remote assess tests (`PluginValidationTest`, `RunnerProcessIT`).
- ✅ AC-7: OFE `checkTimeout` T/2, runner T, statement 0.7 T → check result (`aShorterTimeoutOfTheOfeProcessCutsNothingShort`).
- ✅ AC-8: Runner `checkTimeout` 1 s, statement 2.1 s → `CHECK_TIMEOUT`, the next statement passes; the OFE's `check.timeout` line names the runner's timeout (1 s), not its own 10 minutes (`aStatementLongerThanTheRunnersTimeoutIsCheckTimeoutAndTheJobGoesOn`).
- ✅ AC-9: `runner.connected` carries `parallelism` and `timeoutSeconds`; after the runner restarts with other values the next job uses them (fake runner 2 × 40 s → 4 × 7 s, deadline now + 14 s for five statements). Also checked with the real JAR: `ofe serve` (8, `PT1S`) and `ofe runner` (2, `PT10M`) → `runner.connected … "parallelism":2,"timeoutSeconds":600`; runner restarted with (3, `PT5M`) → `runner.lost`, then `runner.connected … "parallelism":3,"timeoutSeconds":300`, `/readyz` 200.
- ✅ AC-10: In the same real-process run `ofe serve` with `OFE_CHECK_PARALLELISM=8` and `OFE_CHECK_TIMEOUT=PT1S` started normally, logged no WARN about them (only `checks.loaded` with its own values, as before) and was ready; the values have no path to remote jobs (AC-4).
- ✅ AC-11: `docs/operations.md` describes protocol v5 and its two `hello` members, says that the runner's values govern and the `ofe` process's have no effect on remote jobs, that the two services need not have equal values (workaround of #97), and lists the new `runner.connected` fields (the log table is kept in sync by `EventCatalogueDocTest`). `CHANGELOG.md` has "Changed" (protocol v5, update together) and "Fixed" (#97) entries.
- ✅ AC-12: The worker command line has no `-XX:TieredStopAtLevel` and no other C2-disabling option (`WorkerSettingsTest.workersRunWithTheOptimizingCompilerAndTheSerialCollector`).
- ✅ AC-13: The same test asserts the exact remaining JVM options (heap, Serial GC, `-Xss1m`, attach and perf data off, exit on OOM, private tmp/home, logging properties) and that `jvmOptions` is empty in production settings.
- ✅ AC-14: Measurement below: ratio **0.96** (≤ 1.3); the GC was not changed.
- ✅ AC-15: `docs/operations.md`, "Check workers", lists the compiler and GC options; the sizing rule was checked against a C2 worker (below) and still holds; `CHANGELOG.md` has a "Fixed" entry for #98.

## Edge Cases
- ✅ EC-1: A runner allowing more statements than the OFE only changes the deadline arithmetic (same formula); covered by the deadline unit test.
- ✅ EC-2: One statement with runner parallelism 2 → deadline = now + the runner's `checkTimeout` (`theDeadlineFollows…`).
- ✅ EC-3: Restart with other values → new values for the next job (AC-9).
- ✅ EC-4: The deadline is still built when the job is handed over, from the link it is handed to (`acquired.settings()`).
- ✅ EC-5: External-only job → same rules (AC-6 external variant).
- ✅ EC-6: Mixed versions → mismatch / protocol error, not ready (AC-2 tests); documented in `docs/operations.md`.
- ✅ EC-7: C2 compiles in background threads; worker start time unaffected in tests (`WorkerRunnerTest` unchanged and green).
- ✅ EC-8: Unchanged handling of killed workers (existing `WorkerRunnerTest`); sizing rule re-checked.
- ✅ EC-9: Decision: the verification workers share the command line and also run with C2; their outcomes and codes are unchanged (existing `PluginIsolationIT` / verification tests green).

## AC-14 measurement
- **Check:** the built-in schema conformity check (pinned Appendix A buildings schema 2.1) on a single CSV of 30,000,000 valid rows (1.0 GB), result `earl:passed`.
- **Same machine, same CPU limit, same heap:** each run pinned to one CPU (`taskset -c 0`), check heap 1 GiB (in-process JVM `-Xmx1g`; worker `checkWorkerMaxHeap` = 1 GiB with the runner-side JVM at `-Xmx512m`), OpenJDK 21.0.13, page cache warm.
- **How:** a small harness against the built `ofe.jar` that runs the statement once through the engine's in-process path (`LocalChecks`, what `checks.runner: local` uses) and once through the runner's worker pool (`WorkerChecks`, the production worker command line from `WorkerProcess`), timing the whole call (worker start included). For comparison it also ran the worker with the old flag `-XX:TieredStopAtLevel=1` added.

| Run | Wall time |
|---|---|
| In-process, run 1 | 66.3 s |
| In-process, run 2 | 68.3 s |
| Check worker (C2), run 1 | 63.9 s |
| Check worker (C2), run 2 | 65.5 s |
| Check worker with the old C1-only flag | 184.2 s |

- **Ratio worker / in-process:** 64.7 s / 67.3 s = **0.96** (target ≤ 1.3). With the old flag the ratio is 2.74, which reproduces #98 (2.7 to 3.0).
- **Sizing (AC-15):** peak resident memory of the worker process (sampled every 0.5 s from `/proc/<pid>/status`): about 95 MB with C2 (two runs: 94.6 MB, 94.9 MB) against about 76 MB with C1 only. The whole worker, heap pages in use included, stays well below "`checkWorkerMaxHeap` + about 150 MiB", so the rule is unchanged; the docs now say it was checked with C2.

## Bugs
- None open. Found and fixed during the build: the OFE's `check.timeout` log line would have named the `ofe` process's own timeout for a remote statement; it now names the runner's.

## Security
- No findings. The new `hello` members are parsed strictly (exact member set, integer range 1–1024, positive ISO 8601 duration); a runner announcing an absurd timeout cannot overflow the OFE's waits (deadline and waits are capped at 100 years). No new log content beyond two numbers; no record contents, tokens or keys in logs. Worker JVM options stay fixed; no operator option was added.

## Automated Tests
- Unit/integration (`off-engine-core`): new `RunnerDeadlineTest` (10 tests: AC-1 to AC-4, AC-6 to AC-9, EC-2, EC-3, EC-5, deadline cap), new tests in `RunnerMessagesTest` (v5 hello reading/writing, bad values) and `WorkerSettingsTest` (C2 and the exact worker options); fake runners in existing tests now announce their settings.
- Full `./mvnw -B verify` (format, Error Prone + NullAway, tests, coverage, javadoc, Appendix A end-to-end) and `factory-verify`: see the pull request's checks section.

## Screenshots
- None: no UI (engine, protocol and docs only).
