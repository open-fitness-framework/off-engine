# PROJ-14: Check Runner (`ofe runner`)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-6 (registry, execution rules, failure mapping), PROJ-11 (external check launcher), PROJ-13 (`ofe serve`, job queue and workers)
- PROJ-8 (evidence checks and limits, applied by the OFE to the runner's outputs)
- Followed by PROJ-3 (health component `runner`)

## User Stories
- As an operator I want all check code to run in a separate container without network, secrets or key so that a hostile check or crafted data cannot leak data, reach other systems or touch the signing key.
- As an operator I want the OFE to refuse work when the runner has different checks than the OFE so that reports always name the checks that actually ran.
- As a report consumer I want a runner failure to produce no report rather than a report full of inconclusive records so that evidence is not polluted by infrastructure problems.
- As a maintainer I want the runner protocol to be small and versioned so that OFE and runner from different builds are detected, not misread.

## Out of Scope
- Network isolation inside the runner per check (the whole runner has no network)
- Several runners, load balancing, runners on other hosts
- A registry format or registry exchange of its own: the runner loads checks exactly like the OFE
- Health endpoints and metrics of the runner over HTTP (it has no network); `/health` integration is PROJ-3
- The CLI: `ofe assess` keeps running checks locally

## Acceptance Criteria

**Modes**
- [ ] AC-1: Given `ofe serve`, then `checks.runner` defaults to `remote`; with `remote`, no check code (Java plug-in or external check) runs in the OFE process; `checks.runner=local` remains an explicit opt-in with the startup warning of PROJ-13.
- [ ] AC-2: Given `ofe runner`, then it starts with only check-related configuration (plug-in directory, external-checks directory, check configuration, `checks.disable`, the artifact directories, limits, job volume path); it refuses to start if issuer, signing key, key history, gateway or evidence settings are given to it, with code `RUNNER_CONFIG_NOT_ALLOWED`.
- [ ] AC-3: Given the test environment (PROJ-2), then `runner` runs with `network_mode: none`, a read-only root filesystem, no secrets, memory and CPU limits, `restart: unless-stopped`, and as a different user than `ofe`; `ofe` uses `checks.runner=remote` with it (replacing `local` from PROJ-13 AC-26), so `/readyz` answers `200` from `BASE_URL` only after a matching `hello`.

**Protocol**
- [ ] AC-4: Given the runner protocol `…/ofe/runner-protocol/v1`, then it has exactly four message types: `hello` (protocol version, registry digest, check-configuration digest), `run` (one job), `result` (raw results of one job) and `ping`; all JSON over the Unix socket `run/runner.sock` on the job volume. _(PROJ-15 AC-14 replaces v1 with v2, which adds the request id to `run` and each statement's run time to `result`.)_
- [ ] AC-5: Given the OFE connects, then it sends `hello` first; if the runner's protocol version, registry digest (PROJ-6) or check-configuration digest differs from the OFE's, then the OFE marks the runner as not ready (code `RUNNER_MISMATCH` in the log) and sends no job.
- [ ] AC-6: Given `run`, then it contains the job's statements (record id, definition `ArtifactRef`, parameters), the check configuration entries, the snapshot paths under `jobs/<jobId>/in/`, the output directories under `jobs/<jobId>/out/` and the deadline; the runner executes them with PROJ-6's rules (parallelism limit, one output directory per statement, per-statement deadline) and PROJ-11's launcher.
- [ ] AC-7: Given the runner finished a job, then `result` contains per statement only the raw check result as in the check protocol (PROJ-11 response) or a marker `crashed`, `timedOut` or `noResult`; it contains no record, no report part and no evidence content. _(From v2 on, each statement also carries its run time, PROJ-15 AC-14.)_
- [ ] AC-8: Given a `result`, then the OFE applies all of PROJ-6's validation and failure mapping and PROJ-8's evidence checks and limits to it as if it came directly from a check; a test with a forged runner that returns a "valid" result for a check that does not exist, a wrong kind, an evidence path outside its directory or an oversized `details` shows that the OFE produces the same inconclusive records as for a misbehaving check.

**Job volume and permissions**
- [ ] AC-9: Given a job, then the OFE writes the snapshot to `jobs/<jobId>/in/` owned by the OFE's user with files `0444` and directories `0555`, and creates `jobs/<jobId>/out/<recordId>/` so that the runner's user can write to it and the OFE's user can read and delete everything in it (both users share a group; no capability is needed); a test check that tries to modify or delete a file in `in/` fails, and the snapshot digest is unchanged afterwards.
- [ ] AC-10: Given two jobs, then the runner runs only one of them at a time, and the OFE opens a job's directory to the runner's user only when it sends that job's `run` (until then `0700`); a test check cannot read or write any file of another job.
- [ ] AC-11: Given the socket, then only the OFE's user can connect to it, and the runner serves exactly one client connection at a time.
- [ ] AC-12: Given a job finished (any outcome), then the OFE deletes `jobs/<jobId>/` completely after reading the outputs.

**Failures**
- [ ] AC-13: Given the runner is unreachable or not ready, then `/readyz` answers 503, new jobs are still accepted within the queue limits and wait up to 5 minutes (configurable); a job that waited longer fails with `RUNNER_UNAVAILABLE` and no report.
- [ ] AC-14: Given the runner process dies or the connection drops during a job, then that job fails with `RUNNER_FAILED`, no report is issued, and its job directory is deleted.
- [ ] AC-15: Given a single check crashes, times out or returns invalid output while the runner stays up, then only that statement's record is inconclusive (PROJ-6) and the job completes with a report.
- [ ] AC-16: Given the runner does not answer a job by its deadline plus 30 s, then the OFE fails the job with `RUNNER_FAILED`, tells the runner to drop it, and no late result is used.
- [ ] AC-17: Given the runner restarts, then the OFE reconnects automatically, repeats `hello`, and accepts jobs again when it matches; jobs that were running at the time have failed by AC-14.
- [ ] AC-18: Given several jobs ready for checks, then the OFE sends the runner one job at a time and the next only after the previous one's `result` or failure; the OFE's workers (PROJ-13) keep downloading other jobs meanwhile.

**Probe**
- [ ] AC-19: Given `ofe runner --probe` inside the runner container, then it exits 0 if the runner process is alive and has loaded its registry, otherwise 1, without network and without connecting as a client of the OFE's socket; the test environment uses it as the runner's healthcheck.
- [ ] AC-20: Given checks that read artifacts through their context (PROJ-6 AC-24), then the runner resolves them from the same artifact directories as the OFE, mounted read-only into the runner container; the `run` message carries no artifact contents, and a check in the runner cannot write to the artifact directories.

**Test environment**
- [ ] AC-21: Given the end-to-end tests, then at least one job runs through an `ofe` and a `runner` container of the built image with the users, permissions and mounts of AC-3, AC-9 and AC-20, with a test check that tries to modify `in/`, read another job's directory, write to an artifact directory and connect to the socket; every attempt fails and the job ends with a report.

## Edge Cases
- EC-1: A Java plug-in calls `System.exit` inside the runner → the runner dies → AC-14 for the running jobs; the orchestrator restarts it.
- EC-2: The runner is restarted with a different plug-in directory → `hello` mismatch → not ready until both sides match again.
- EC-3: The job volume is full while a check writes output → that check fails (`CHECK_FAILED` or `CHECK_OUTPUT_INVALID`); the job continues.
- EC-4: The OFE restarts while the runner is executing a job → the runner drops the job when the connection closes; the OFE has lost the job anyway (PROJ-13 restart rule) and deletes leftover job directories at startup.
- EC-5: A message on the socket is malformed or too large (more than 16 MiB) → the OFE closes the connection and treats it as AC-14.

## Technical Requirements (optional)
- The runner is the same image and binary as the OFE (`ofe runner`), using the PROJ-6 registry and PROJ-11 launcher unchanged.
- Two fixed users in the image (OFE, runner); `docs/operations.md` gets the Compose settings for the runner service (no network, read-only root, limits, restart policy, user).
- Codes of our own (`RUNNER_CONFIG_NOT_ALLOWED`, `RUNNER_MISMATCH`, `RUNNER_UNAVAILABLE`, `RUNNER_FAILED`) in the documented enum.

## Open Questions
- [ ] _none_

## Product Decisions
- Artifact access for checks (PROJ-6 AC-24, #44) works in the runner through the same artifact directories, mounted read-only, rather than the OFE copying artifacts into every job (2026-12-05).
- The runner is untrusted: it executes, the OFE judges; every raw result is validated as if it came from a check, and the runner never sees the key (2026-12-05).
- Registry and protocol stay slim: both sides load the same checks the same way and compare digests; four messages over a Unix socket, versioned (2026-12-05).
- Inputs are read-only for the runner through two users and file permissions; each statement writes only to its own directory (2026-12-05).
- A runner failure fails the job without a report; a single misbehaving check only affects its own record (2026-12-05).
- `checks.runner=remote` becomes the default for `serve`; `local` stays an explicit opt-in (2026-12-05).
- The runner runs one job at a time and sees only that job's directory: all checks share the runner's user (Java plug-ins even its JVM), so only this keeps a compromised check from copying another job's data into its own, public evidence. Statements within a job still run in parallel, and downloads continue meanwhile (2026-12-06).
- Directory permissions work without capabilities (both containers drop all): the two users share a group instead of the OFE changing file owners (2026-12-06).
- Revision by PROJ-15 (2026-12-06): the runner protocol becomes v2. `run` carries the job's request id and every `result` entry the statement's run time, so that the OFE can measure per-check durations in runner mode and the runner's lines can be followed by request id; the OFE treats the reported times as untrusted. Everything else of AC-4 to AC-8 stays.
