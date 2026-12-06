# QA Report: PROJ-14 Check Runner (`ofe runner`) (#55)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `9d46005`, rework `da1f66d`

## Result
**Production-ready:** Yes. One limit: the container test (AC-21) can only run in the pipeline's test environment, so its first real run is the PR's `delivery` run.
- Acceptance criteria: 21 of 21 passed. AC-21 is implemented, but here it was only checked statically and against the runnable JAR; the test itself runs in CI.
- Edge cases: 5 of 5 handled. EC-3 has no test of its own (see below).
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `serve` defaults to `remote`, and in that mode no check code runs in the OFE process. `local` is an opt-in and logs a warning. Tests: `ServiceSettingsTest.theRunnerIsRemoteByDefault`, `ServeCommandTest.usesTheCheckRunnerByDefault`, `ServeCommandTest.theLocalOptInKeepsChecksInTheProcess`.
- ✅ AC-2: `ofe runner` takes only check settings. Issuer, key, key history, gateway and evidence settings are refused with `RUNNER_CONFIG_NOT_ALLOWED` (exit 2), whether they come from options or from the environment. Tests: `RunnerCommandTest`.
- ✅ AC-3: in `deploy/compose.test.yml` the runner has `network_mode: none`, `read_only`, no secrets, memory, CPU and process limits, `restart: unless-stopped` and user `10002:10001`. `ofe` uses `remote`, and `/readyz` reports 200 only after a matching `hello` (`docker compose config` passes). Tests: `RemoteRunnerServiceTest`, `RunnerProcessIT`.
- ✅ AC-4: the protocol has exactly four message types (`hello`, `run`, `result`, `ping`), sent as JSON lines over `run/runner.sock`. Tests: `RunnerMessagesTest`.
- ✅ AC-5: on a mismatch the OFE logs `RUNNER_MISMATCH`, stays not ready and sends no job. Tests: `RunnerRoundTripTest.aMismatchingRunnerIsNotReadyAndGetsNoJob`, `RunnerProcessIT.aRunnerWithOtherChecksIsAMismatch` (runner without the plug-in).
- ✅ AC-6: `run` carries the statements, the configuration entries, relative paths under `in/` and `out/` and the deadline. The runner uses the PROJ-6 rules and the PROJ-11 launcher. Tests: `ForgedRunnerTest.theRunMessageCarriesRelativePathsAndTheDeadline`, `RunnerRoundTripTest.aJobRunsInTheRunnerAndIsJudgedLikeALocalOne`.
- ✅ AC-7: `result` holds per statement only `response` or one of the markers `crashed`, `timedOut`, `noResult`. Tests: `RunnerMessagesTest`, `RunnerRoundTripTest`.
- ✅ AC-8: a forged runner gets the same inconclusive records as a misbehaving check. Covered: a wrong kind, evidence outside its directory, oversized `details`, a result for a statement without a check, an invalid response and a missing entry. Tests: `ForgedRunnerTest`.
- ✅ AC-9: `in/` is 0555 with files 0444, `out/<recordId>` is 0770, and the OFE reads and deletes the outputs. A check cannot change the snapshot, and the snapshot digest stays the same. Tests: `JobVolumeTest`, `RunnerRoundTripTest.aCheckCannotModifyTheSnapshot`, and in CI `ContainerRunnerE2EIT` with two users.
- ✅ AC-10: one job at a time. A job directory stays 0700 until its `run` is sent. Tests: `JobVolumeTest.aJobIsClosedUntilItIsOpenedToTheRunner`, `RunnerRoundTripTest.theRunnerRunsOneJobAtATime`. In CI, `ContainerRunnerE2EIT` has a check try to read another job's directory.
- ✅ AC-11: the socket is 0060 (group only) and the peer check accepts only the user who owns the job volume. The runner serves one client at a time. Tests: `RunnerRoundTripTest.theSocketIsOnlyForTheOfesUser`, `aClientOfAnotherUserIsRefused`, `theRunnerServesOneClientAtATime`.
- ✅ AC-12: the job directory is deleted after every outcome. Tests: `RemoteRunnerServiceTest` (success and `RUNNER_UNAVAILABLE`), `RunnerProcessIT`.
- ✅ AC-13: without a runner, `/readyz` returns 503 and jobs are still accepted. After `runnerWait` (default PT5M, configurable) a job fails with `RUNNER_UNAVAILABLE` and gets no report. Tests: `RunnerRoundTripTest.withoutARunnerJobsWaitAndThenFail`, `aJobWaitsForARunnerThatStartsLater`, `RemoteRunnerServiceTest`, `RunnerProcessIT`.
- ✅ AC-14: when the runner dies, the job fails with `RUNNER_FAILED` and no report. Tests: `RunnerRoundTripTest.aRunnerThatDiesFailsTheJobAndARestartedRunnerIsUsedAgain`, `RunnerProcessIT` (kill).
- ✅ AC-15: a crash, timeout or invalid output affects only that statement, and the job still gets a report. Tests: `ForgedRunnerTest.markersMapToTheFailureCodes`, `anInvalidResponseOrMissingEntryMakesOnlyThatRecordInconclusive`.
- ✅ AC-16: if the runner sends no answer by the deadline plus the grace period, the job gets `RUNNER_FAILED`, the connection is closed (the job is dropped) and late results are ignored. Tests: `ForgedRunnerTest.noAnswerByTheDeadlineFailsTheJobAndDropsIt`.
- ✅ AC-17: the OFE reconnects by itself and repeats `hello`. A job that waited behind a job that failed with `RUNNER_FAILED` was never in the runner: it keeps waiting (AC-13) and is sent after the reconnect. Tests: `RunnerRoundTripTest` (restart, `aJobWaitingBehindAFailedJobWaitsForTheRestartedRunner`), `RunnerProcessIT` (kill and restart).
- ✅ AC-18: a fair lock lets one job at a time through to the runner, while downloads go on. Tests: `RunnerRoundTripTest.theRunnerRunsOneJobAtATime`. In CI, `ContainerRunnerE2EIT` keeps job B in its download while job A runs.
- ✅ AC-19: `--probe` reads the ready file (PID, heartbeat) and uses neither the network nor the socket. It is the compose health check. Tests: `RunnerProbeTest`, `RunnerCommandTest`, `RunnerProcessIT` (exit 0 while alive, 1 after a kill).
- ✅ AC-20: the runner reads artifacts from its own read-only mount, and `run` carries no artifact contents. Tests: `RunnerMessagesTest.runRoundTripsAndCarriesNoArtifactContents`, `RunnerProcessIT` (an Appendix A schema read through the context in the runner). In CI, `ContainerRunnerE2EIT` tries a write to `/artifacts`.
- ✅ AC-21: `ContainerRunnerE2EIT` uses its own Compose project with the built image. The `ofe` and `runner` containers have the users, permissions and mounts of `compose.test.yml`. A hostile external check tries to:
  - append to, create in, delete from and chmod `in/`, and write to the job directory;
  - read the directory of job B;
  - write to `/artifacts`;
  - connect to the socket.

  Each attempt counts only if the OS refuses it with EACCES, EPERM or EROFS. The test then checks:
  - all attempts are `blocked` in the details of the signed report, and the measured value is 0.75;
  - the job volume is `710 ofe:ofe` and the socket is `60 ofe-runner:ofe`;
  - both jobs end with a report, and only `run/` is left on the volume.

  Checked locally: the declaration, profile, order and report structure, with the same check run through `ofe assess`, and the pass-through to the reference check. Docker is not available in the job container, so the full test runs in the PR's `delivery` run (the pipeline sets `IMAGE` there); without `IMAGE` or Docker it is skipped.

## Edge Cases
- ✅ EC-1: `System.exit` in the runner works like a runner that dies (AC-14). It is tested by killing the process (`RunnerProcessIT`) and by closing the server (`RunnerRoundTripTest`).
- ✅ EC-2: a runner with other plug-ins → `RUNNER_MISMATCH` and not ready, until a matching runner comes (`RunnerProcessIT`).
- ✅ EC-3: when an output cannot be written, the check fails with the existing PROJ-6/PROJ-11 mapping (`CHECK_FAILED` / `CHECK_OUTPUT_INVALID`), the same as locally. There is no test with a full volume of its own: a full file system cannot be simulated reliably in the job container.
- ✅ EC-4: when the OFE goes away during a job, the runner drops the job (`runner.job_dropped`, checks interrupted) and serves the next OFE (`RunnerRoundTripTest.theRunnerDropsTheJobWhenTheOfeGoesAway`). Leftovers are deleted when the OFE starts (`RemoteRunnerServiceTest.leftoverJobDirectoriesAreDeletedAtStartup`, `JobVolumeTest`).
- ✅ EC-5: a malformed message, or one over 16 MiB → the connection is closed and the job fails with `RUNNER_FAILED` (`ForgedRunnerTest.aMalformedMessageFailsTheJob`, `aMessageLargerThan16MiBFailsTheJob`).

## Bugs
None open. Found and fixed during the build: `RunnerServer` now refuses to start without a job volume (CLI exit 3).

Fixed after the acceptance (rework, 2026-12-06):
- **F-1 (High):** when the runner died during a job, the job waiting next in line was handed the dead connection and also failed with `RUNNER_FAILED`. Now a link that closes is dropped from "ready" at once, so `/readyz` turns 503 right away; a job whose `run` cannot be sent waits for the reconnect like any job facing an unreachable runner; the wait time restarts when a job reaches the front of the line; and the `run` deadline is computed when the job is handed over, not when it starts queueing. The new test fails without the fix (the second job gets `ClosedChannelException`) and passes with it.
- **Low:** in remote mode every job logged `assess.cleanup_failed: AccessDeniedException`, because the assessment deleted the job directory without first making the read-only snapshot writable. It now uses the same deletion as the job volume (`JobVolume.delete`).

## Security
- Check code in `serve` runs only in the runner: no network, no secrets, read-only root filesystem, its own user, no capabilities.
- The runner is not trusted. Every result goes through the same strict judgement as a local check (`ForgedRunnerTest`). Oversized or malformed messages end the connection.
- The socket is open only to the OFE's user, through the file mode and the peer check. The runner's own user and its checks cannot connect (`ContainerRunnerE2EIT`, `RunnerRoundTripTest`).
- Logs contain no record contents, tokens or keys: runner logs name only job ids, codes and counts.
- Observation, not a finding: in `ofe assess` (CLI, local) checks run in the caller's process and can write to the given data. This is out of scope by the spec ("The CLI: `ofe assess` keeps running checks locally").
- gitleaks: no findings. Test keys are generated at test time, and the signing key in the containers at every start.

## Automated Tests
- `./mvnw -B verify` is green: formatting, Error Prone + NullAway, `-Werror`, JaCoCo, javadoc. The suites ran: core 668, checks 75, server 105, CLI 67, plus the e2e failsafe executions `appendix-a`, `job-api` and `runner` (4).
- `ExternalCheckLaunchTest` (PROJ-11) failed in two tests in the module run here, on `main` too: the default check process limit (64) is the kernel's per-user limit and counts every thread of the user, including the build's JVMs, so the test check could not fork. The two tests about process trees now use a high limit; the limit itself stays tested by its own tests. The same applies in the runner container (the runner JVM's threads count), see `docs/operations.md`; the container test sets `OFE_EXTERNAL_CHECK_MAX_PROCESSES`.
- Static: `hadolint`, `actionlint`, and `docker compose config` for `deploy/compose.test.yml` and `runner-e2e/compose.yml`.
- E2E in the test environment: `HealthE2EIT`, `OpenApiE2EIT`, `PublicEndpointsE2EIT`, `ContainerRunnerE2EIT` (in the PR's `delivery` run).

## Screenshots
None: no UI.
