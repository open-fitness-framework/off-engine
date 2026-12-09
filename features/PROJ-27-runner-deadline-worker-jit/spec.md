# PROJ-27: Runner Layout Fixes: Job Deadline from the Runner's Settings, Optimizing JIT Compiler in Check Workers

**Status:** Planned
**Created:** 2026-12-09
**Fixes:** #97, #98

## Dependencies
- PROJ-6 (parallelism limit, AC-13: records never depend on the parallelism; per-statement deadline `checkTimeout`, AC-16)
- PROJ-14 (runner protocol: `hello` and the mismatch rule, AC-4/AC-5; `run` carries the job deadline, AC-6; reconnect, AC-17)
- PROJ-15 (log events `runner.connected`, `runner.mismatch`, `runner.protocol_error`, `checks.loaded`)
- PROJ-20 (check workers and their JVM command line, the job deadline moved by the workers' start time (at most 20 s), runner protocol v4, sizing rule)

## Background
- **#97:** with `checks.runner: remote`, the `ofe` process computes a job's deadline from its own `checkParallelism` and `checkTimeout` (`rounds = ceil(statements / parallelism)`, `deadline = now + checkTimeout × rounds`) and sends it in `run`. The runner then executes the statements with its own settings. When the `ofe` process allows more statements at once than the runner, or has a shorter `checkTimeout`, statements in the runner's later rounds get less than `checkTimeout` and can end as `CHECK_TIMEOUT` in a signed report. This is easy to hit, because `checkParallelism` defaults to the CPUs each container sees.
- **#98:** check workers are started with `-XX:TieredStopAtLevel=1`, so the optimizing JIT compiler (C2) never runs. In off-checks-inspire-tn's performance job, long CPU-bound plug-in checks took 2.7 to 3.0 times as long in the runner layout as in-process on the same CPUs. The runner layout is the default of `ofe serve`, and the slowdown brings `CHECK_TIMEOUT` closer, which compounds #97.

## User Stories
- As an operator who gives the runner container fewer CPUs than the `ofe` container (or leaves `checkParallelism` at its CPU-based default), I want every statement to get its full `checkTimeout`, so that a signed report never holds `CHECK_TIMEOUT` records caused by how the two containers are sized.
- As a report consumer I want `CHECK_TIMEOUT` to depend only on the check, the data and the check timeout, not on the deployment layout, so that a report means the same thing whether its checks ran in-process or in the runner.
- As an operator I want long plug-in checks in the runner layout to run about as fast as in-process on the same CPUs, so that the default layout of `ofe serve` does not bring `CHECK_TIMEOUT` closer.
- As an operator I want to see in the logs and the docs which execution settings and which worker JVM options apply, so that I can size the runner and find the cause of a timeout.

## Out of Scope
- A setting that lets operators pass JVM options to check workers, allowlisted or not
- A different garbage collector for workers, unless the QA measurement (AC-14) shows that the GC causes a remaining gap
- Changing the defaults of `checkParallelism` (CPU count) and `checkTimeout` (10 minutes), the per-statement timeout semantics of PROJ-6, the result grace (30 s), the worker start shift (at most 20 s) or the 60 s worker readiness limit
- A warning or a startup error when the `ofe` process's own `checkParallelism` or `checkTimeout` differ from the runner's, or are set although checks run remotely
- The in-process layout (`checks.runner: local`, `ofe assess`): unchanged
- Other differences between the layouts (heap size, reading the snapshot from the job volume)
- A performance gate in CI (PROJ-20: timing tests are flaky on shared runners)
- Changes in other repositories, as follow-ups after the release: removing the workaround (`OFE_CHECK_PARALLELISM` in both services) from off-checks-inspire-tn's `deploy/compose.yml`, and running its performance job again against the release

## Acceptance Criteria

**Job deadline from the runner's settings (#97)**
- [ ] AC-1: Given runner protocol v5 (`https://open-fitness-framework.org/ofe/runner-protocol/v5`), then the runner's `hello` carries, besides the protocol version, the registry digest and the check-configuration digest, the runner's `checkParallelism` (a positive integer) and `checkTimeout` (a positive duration). The OFE's `hello` keeps exactly the members it has in v4, with the new protocol id. These are the only changes from v4. A difference between the runner's values and the `ofe` process's own is never a mismatch: only the protocol version and the two digests are compared, as today.
- [ ] AC-2: Given a v5 OFE and a runner that answers with a v4 `hello` (without the new members), when they connect, then the OFE reports `RUNNER_MISMATCH` as today (`runner.mismatch` with `protocolMatches` false, `/readyz` 503, no job is sent). Given a v5 runner and a client that sends a v4 `hello`, then the runner answers with its own `hello`, logs `runner.mismatch` (peer `ofe`) and accepts no job.
- [ ] AC-3: Given a v5 runner `hello` whose `checkParallelism` or `checkTimeout` is missing or is not a positive value, then the OFE handles it like any other invalid `hello`: `runner.protocol_error` with a reason that names the member, the runner is not ready and no job is sent.
- [ ] AC-4: Given `checks.runner: remote`, when the OFE hands a job to the runner, then the job deadline it sends in `run` is computed from the `checkParallelism` and `checkTimeout` in the `hello` of the runner it hands the job to, never from the `ofe` process's own settings.
- [ ] AC-5: Given the OFE waits on the runner for a job's `result` or for a `validated` answer, then every wait that depends on the check timeout uses the runner's `checkTimeout` (plus the result grace, as today).
- [ ] AC-6: Given the example of #97: the `ofe` process with `checkParallelism` 4 and the runner with `checkParallelism` 2, both with the same short `checkTimeout` T, and a job of four statements of a test check that each run for about 0.7 T, when the job runs, then all four records are check results (none is `CHECK_TIMEOUT`), the report is signed, and the records are identical to a run in which both processes have `checkParallelism` 1. The same holds when the statements are external checks.
- [ ] AC-7: Given the `ofe` process with a `checkTimeout` of T/2 and the runner with T, when a statement runs for about 0.7 T, then its record is a check result, not `CHECK_TIMEOUT`.
- [ ] AC-8: Given a statement that runs longer than the runner's `checkTimeout`, then its record is `CHECK_TIMEOUT` and the job continues with the other statements, as today.
- [ ] AC-9: Given the OFE connects to a runner whose `hello` matches, then `runner.connected` carries the runner's `parallelism` and `timeoutSeconds` next to `registryDigest`; after a reconnect to a runner restarted with other values, the next job handed over uses the new values.
- [ ] AC-10: Given `checks.runner: remote` and `checkParallelism` or `checkTimeout` set on the `ofe` process, when `ofe serve` starts, then it starts as today and logs no warning about them; they have no effect on remote jobs.
- [ ] AC-11: Given the docs, then `docs/operations.md` describes runner protocol v5 and its two new `hello` members, says that in the runner layout the runner's `checkParallelism` and `checkTimeout` govern check execution and the job deadline while the `ofe` process's values have no effect on remote jobs, says that operators need not keep the two services' values equal (the workaround from #97), and lists the new fields of `runner.connected` in the log table; `CHANGELOG.md` has a "Fixed" entry for #97 and a "Changed" entry for runner protocol v5 that tells operators to update the OFE and the runner together.

**Optimizing JIT compiler in check workers (#98)**
- [ ] AC-12: Given a check worker started for a job, then its JVM runs with full tiered compilation, including the optimizing compiler C2: its command line contains no `-XX:TieredStopAtLevel` below 4 and no other option that turns C2 off; a test asserts this on the command line the runner starts workers with.
- [ ] AC-13: Given a check worker, then all its other JVM options are unchanged: Serial GC, heap from `checkWorkerMaxHeap`, attach mechanism and perf data off, exit on `OutOfMemoryError`, private temporary and home directory. Operators still cannot add JVM options to workers (`WorkerSettings.jvmOptions` stays empty in production).
- [ ] AC-14: Given the QA measurement: one long CPU-bound check (a built-in check or a test plug-in that runs for at least 60 s in-process), run on the same machine with the same CPU limit and the same heap size, once in-process (`checks.runner: local`) and once in a check worker (runner layout), then the QA report records both run times and their ratio, and the ratio is at most 1.3. If it is higher, the factory names the cause in the QA report: if the cause is the GC, it may change the worker's GC and gives its reasons in `design.md` (and the sizing rule is measured again, AC-15); if the cause is outside this spec (Out of Scope), it asks on the issue before handing over, and the human decides whether the ratio is accepted.
- [ ] AC-15: Given the docs, then `docs/operations.md`, "Check workers", lists the workers' compiler and GC options (full tiered compilation with C2, Serial GC) next to the heap, attach and perf-data options; the sizing rule ("about 150 MiB" per worker on top of `checkWorkerMaxHeap`) is checked against a worker with C2 (code cache, compiler threads) and corrected if it no longer holds; `CHANGELOG.md` has a "Fixed" entry for #98.

## Edge Cases
- EC-1: The runner allows more statements at once than the `ofe` process (or has the longer `checkTimeout`) → the job deadline follows the runner's values, as for every other job; no record changes compared with today.
- EC-2: A job has fewer statements than the runner's `checkParallelism` → one round: the job deadline is the runner's `checkTimeout`, moved by the workers' start time (at most 20 s) as today.
- EC-3: The runner is restarted with a different `checkParallelism` or `checkTimeout` while the OFE runs → the OFE reconnects and repeats `hello` (PROJ-14 AC-17); jobs handed over after the reconnect use the new values; a job that was running at the time fails as today (PROJ-14 AC-14).
- EC-4: A job waits in the OFE's queue while the runner reconnects with other values → the deadline is computed when the job is handed over (as today), from the `hello` of the runner it is handed to.
- EC-5: A job holds only external checks, so no worker starts → the deadline and the waits follow AC-4 and AC-5 exactly as for Java checks.
- EC-6: Rolling update with a new OFE and an old runner, or the other way round → `RUNNER_MISMATCH`, `/readyz` 503 until both run the same version (AC-2); the `ofe` image and the runner image are the same image, so updating both together is the normal path. A v4 OFE does not know the runner's new `hello` members and logs `runner.protocol_error` instead of `runner.mismatch`; it is not ready either way, and the v5 runner logs the mismatch (AC-2).
- EC-7: C2 compiles hot code in background threads while a check runs → that CPU counts against the runner container's CPU limit and against the statement's `checkTimeout`; on balance the check finishes earlier (AC-14). Worker start time and the 60 s readiness limit are not noticeably affected, because tiered compilation starts with the interpreter and C1 either way.
- EC-8: A worker needs more memory with C2 than the container's limit allows → it is killed as today (`CHECK_FAILED` while running, `RUNNER_FAILED` while starting); the corrected sizing rule (AC-15) is how operators avoid this.
- EC-9: Verification workers at runner startup (PROJ-20 AC-3) → whether they also run with C2 is the factory's call; their outcome and codes (`PLUGIN_MANIFEST_MISMATCH`, `PLUGIN_LOAD_FAILED`) stay unchanged.

## Technical Requirements (optional)
- Runner protocol v5 replaces v4; its only change is the two `hello` members of AC-1.
- The statement in the engine's code docs that records never depend on the parallelism holds again in both layouts; the AC-6 test proves it for the runner layout.
- The pull request closes #97 and #98.
- Unchanged project rules: `off-engine-core` knows neither HTTP nor CLI; no record contents, tokens or keys in logs.

## Open Questions
- [ ] _none_

## Product Decisions
- One spec for both bugs (2026-12-09): both are defects of the runner layout that bring `CHECK_TIMEOUT` closer (#98 compounds #97), both live in the runner, and they ship together in one release.
- The runner's settings govern (2026-12-09): the runner announces its `checkParallelism` and `checkTimeout` in `hello`, and the OFE computes the job deadline and its waits from them. The runner is where the statements run and the container that is sized for them; the per-statement timeout is already the runner's today, so only the deadline changes and no operator action is needed. Rejected: treating a difference as `RUNNER_MISMATCH` (with the CPU-based default, every deployment that limits only the runner's CPUs would stop being ready after the upgrade), and letting the OFE send its values in `run` (the OFE's CPU-based default says nothing about the runner container's CPUs and memory).
- The `ofe` process's own values are accepted without a warning (2026-12-09): shared env files for both services are common (off-checks-inspire-tn's compose sets `OFE_CHECK_PARALLELISM` in both), and with CPU-based defaults a difference is normal, so a warning would be noise and an error would break working deployments. `runner.connected` shows the values that apply.
- Fixed worker JVM options, no operator setting (2026-12-09): the worker is a sandbox boundary; an operator option, even with an allowlist of performance flags, would add surface to secure and test. The OFE drops the C1-only limit itself.
- Serial GC stays for now (2026-12-09): the evidence points at the compiler (codelist conformance, whose live heap stays around 0.1 GiB, slowed by the same factor as the other checks); changing only the compiler isolates the cause and keeps per-worker memory as in today's sizing rule. Leaving the GC to the JVM's ergonomics (G1 in most containers) was deferred; the factory may change the GC only if the QA measurement shows that it causes a remaining gap.
- Flag test in CI plus one measurement in QA, no CI performance gate (2026-12-09): timing tests are flaky on shared CI runners (PROJ-20); the measurement with a target ratio of at most 1.3 shows that the fix works, and off-checks-inspire-tn's performance job confirms it after the release.
- Pre-check clarifications (2026-12-09): the hello parser rejects unknown members, so the OFE's `hello` keeps its v4 members (only the protocol id changes) and a v4 runner can still read it and answer, which lets the v5 OFE report `RUNNER_MISMATCH`; a v4 OFE cannot read a v5 runner's `hello`, so in that direction the runner logs the mismatch and the old OFE a protocol error (AC-1, AC-2, EC-6). Only the protocol version and the digests are compared, so different execution settings never make a mismatch (AC-1). A ratio above 1.3 whose cause lies outside this spec goes to the human on the issue instead of blocking the factory (AC-14). `docs/operations.md` never asked for equal values in both services, so AC-11 asks for the statement that they need not be equal.
- AC-6 depends on timing (statements of about 0.7 T): the test uses a `checkTimeout` of a few seconds, so that it does not become flaky on shared CI runners (2026-12-09).
