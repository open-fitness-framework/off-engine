# Design: PROJ-14 Check Runner (`ofe runner`)

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- execution
|   +-- CheckExecutor          unchanged contract; it now gets its checks' raw outcomes from a
|   |                          CheckRunner and keeps every judgement (validation, failure mapping,
|   |                          evidence checks) for itself
|   +-- CheckRunner            where checks run: "give me one raw outcome per statement"
|   +-- LocalChecks            the in-process way (threads for Java plug-ins, the PROJ-11 launcher
|   |                          for external checks): used by `ofe assess`, by `serve` with
|   |                          checks.runner=local, and inside the runner itself
|   +-- CheckTask              one statement to run, with its output directory
+-- runner
    +-- RunnerProtocol         the protocol id …/ofe/runner-protocol/v2 (v1 until PROJ-15 added `requestId` and run times), socket path, limits
    +-- RunnerHello            protocol version, registry digest, check-configuration digest
    +-- RemoteChecks           the OFE's side: one connection, hello, ping, one job at a time,
    |                          readiness for /readyz, waiting, deadlines; a CheckRunner
    +-- RunnerServer           the runner's side: one client at a time (only the OFE's user),
    |                          answers hello and ping, runs a job with LocalChecks, sends result
    +-- RunnerProbe            the runner's ready file (heartbeat) and `--probe`
    +-- JobVolume              job directory permissions: closed (0700) until run, in/ read-only,
    |                          out/<recordId>/ writable for the runner, deletion, leftovers
    +-- internal/RunnerMessages  strict reading and writing of the four messages

off-engine-server
+-- OfeServer / JobService     job directories created closed, deleted with JobVolume, leftovers
|                              removed at startup; /readyz also asks RemoteChecks
+-- openapi.yaml               job problem codes RUNNER_UNAVAILABLE and RUNNER_FAILED (0.3.0)

off-engine-cli
+-- ofe serve                  checks.runner=remote by default: builds RemoteChecks
+-- ofe runner                 only check settings; anything else → RUNNER_CONFIG_NOT_ALLOWED
+-- ofe runner --probe         exit 0 when the runner is alive with its registry loaded, else 1

Dockerfile                     second fixed user `ofe-runner` (uid 10002) in group `ofe` (10001);
                               job volume layout prepared
deploy/compose.test.yml        runner: no network, read-only, no secrets, limits, restart policy,
                               other user, --probe healthcheck; ofe: checks.runner=remote

off-engine-e2e
+-- RunnerProcessIT            `ofe serve` + `ofe runner` as two processes of the JAR (every build)
+-- RunnerContainersE2EIT      `ofe` + `runner` containers of the built image with a hostile test
                               check (CI, where IMAGE and Docker exist)
```

## B) Data Model

**Job volume** (`OFE_JOB_DIR`, default `/var/lib/ofe/jobs`, shared by both containers):

| Path | Owner / mode | Purpose |
|---|---|---|
| `run/` | runner's user, group `ofe`, `0750` | holds the socket |
| `run/runner.sock` | runner's user, group `ofe`, `0060` (group only) | the protocol socket; only the OFE's user can connect, and the runner also checks the peer's user (SO_PEERCRED) |
| `<jobId>/` | OFE, `0700` until the job's `run`, then `0750` | one job |
| `<jobId>/in/` | OFE, files `0444`, directories `0555` | the downloaded snapshot (read-only for everyone) |
| `<jobId>/out/` | OFE, `0750` | parent of the output directories |
| `<jobId>/out/<recordId>/` | OFE, `0770` | one statement's output directory; the runner writes here; the runner makes what its check wrote group-readable and -writable after the check ends, so the OFE can read and delete it |

Both users have the primary group `ofe`, so no capability and no change of owner is needed. The whole `<jobId>/` is deleted after every job; leftovers (an OFE restart) are deleted at startup.

**Messages** (one JSON object per line, UTF-8, at most 16 MiB per line; every message names the protocol):
- `hello` (both ways): `protocol`, `registryDigest` (PROJ-6), `checkConfigurationDigest` (SHA-256 of the pinned check configuration, PROJ-7, or `none`).
- `ping` (both ways): the OFE pings an idle connection every 5 s; no answer within 10 s means the connection is dead.
- `run` (OFE → runner): `jobId`, `deadline` (RFC 3339), `snapshot` (`root` under `<jobId>/in` and the file list), `statements` (each: record id, definition `ArtifactRef`, parameters, check configuration entry, output directory under `<jobId>/out/`). No artifact contents.
- `result` (runner → OFE): `jobId` and per statement the record id plus either `response` (the raw check result as a PROJ-11 response document) or `status` `crashed`, `timedOut` or `noResult`.

**Settings:** `checks.runner` (`remote` default, `local` opt-in); new `runnerWait` / `OFE_RUNNER_WAIT` / `--runner-wait` (ISO 8601, default `PT5M`): how long a job waits for a ready runner.

**Codes** (in `OfeCode`): `RUNNER_CONFIG_NOT_ALLOWED`, `RUNNER_MISMATCH`, `RUNNER_UNAVAILABLE`, `RUNNER_FAILED`. The last two become job problem codes in the OpenAPI document. `RUNNER_NOT_AVAILABLE` (PROJ-13's refusal of `remote`) is removed.

## C) Technical Decisions
- **One judge.** The executor is split into "run" and "judge". The runner only runs; the OFE turns each raw result into a check result with the same strict PROJ-11 response reader and then applies exactly the code path a local check takes (kind, record rules, generic checks, evidence paths, PROJ-8 limits). A forged runner can therefore do no more than a misbehaving check.
- **Mapping of markers:** `crashed` → `CHECK_FAILED`, `timedOut` → `CHECK_TIMEOUT`, `noResult` → `CHECK_OUTPUT_INVALID` with the code `NO_RESULT` (a Java check that returned nothing, or external output that is not a response document); an invalid `response` → `CHECK_OUTPUT_INVALID` with its violation codes. A statement the runner leaves out counts as `noResult`; entries for unknown record ids are ignored.
- **Runner failure means no report.** Lost connection, malformed or oversized message, or no `result` by the deadline plus 30 s → `RUNNER_FAILED`; no ready runner within `runnerWait` → `RUNNER_UNAVAILABLE`. Both fail the job without a report (like `REPORT_TOO_LARGE`).
- **"Drop the job" is closing the connection.** The protocol has exactly four messages, so the OFE tells the runner to drop a job by closing the connection; the runner cancels the running checks when its client goes away, and the OFE reconnects and repeats `hello`. The same happens when a job is cancelled.
- **Job deadline:** the OFE sends now + check timeout × ⌈statements / parallelism⌉ (its own settings); the runner gives each statement the smaller of its own per-statement deadline and the job deadline.
- **One job at a time, downloads continue:** the job workers of PROJ-13 still download in parallel; only the hand-over to the runner is serialised (a fair lock). The time a job waits behind another job does not count against `runnerWait`; only time without a ready runner does.
- **Mismatch is not ready:** on a different protocol, registry digest or check-configuration digest the OFE logs `RUNNER_MISMATCH`, stays not ready, closes and tries again every 5 s, so a restarted runner with the right checks is picked up by itself.
- **Probe without the socket:** after loading its registry and binding the socket the runner writes a ready file (its process id) to its temp directory and refreshes it every 5 s; `--probe` succeeds if the file is fresh (≤ 30 s) and the process lives. It never connects to the socket, so it cannot take the OFE's single connection. It replaces PROJ-2's `--ping`. Where the temp directory is not shared between runner and probe (tests with two processes), `--state-dir` names the folder of the ready file.
- **Socket access:** the socket file is group-only (`0060`), so the runner's own user (and its checks) cannot connect; the runner additionally accepts only a peer whose user is the owner of the job volume (the OFE's user). When both are the same user (local development), the socket is owner-only.
- **Snapshot folder renamed** from `snapshot/` to `in/` in every job directory, and output directories of remote jobs are `out/<recordId>/` (record ids are local ids: letters, digits, `_`, `-`). `ofe assess` keeps its own layout.
- **Two end-to-end tests:** the JAR-process test runs in every build (protocol, mismatch, restart, failures); the container test needs Docker and the built image and therefore runs in CI's E2E step (`IMAGE` is set there). It uses its own compose file with the service on the host network so the test can reach the loopback-only job API without a gateway.

## D) Dependencies
- None new. The socket uses the JDK's Unix-domain channels and `jdk.net` (SO_PEERCRED).

## E) Backend Needed?
Yes: a second process (`ofe runner`) and a socket protocol between it and the service. No database.

## F) Operations
- **New dependency → health check:** the runner; its health component `runner` is planned for PROJ-3 (already listed in `health.components`). `/readyz` is red without a matching runner.
- **New state:** none. The job volume holds only temporary files and the socket; it is not backed up.
- **New secrets:** none. The runner gets no secret at all.
- **Feature flag:** none (`checks.runner` decides).
- `docs/operations.md` gets the runner's Compose settings and the two users.

## Decision Log
- **Raw results as PROJ-11 response documents, also for Java plug-ins** | **Alternative:** a result format of its own | **Trade-off:** one strict reader for everything the runner says; a Java check that returns nothing becomes `CHECK_OUTPUT_INVALID` in remote mode instead of `CHECK_FAILED` (2026-12-06)
- **Drop by closing the connection** | **Alternative:** a fifth `cancel` message | **Trade-off:** the spec fixes four messages; a reconnect costs one `hello` (2026-12-06)
- **Peer check by the owner of the job volume** | **Alternative:** a configured uid | **Trade-off:** nothing to configure; the volume must be owned by the OFE's user, as the image prepares it (2026-12-06)
- **Ready file instead of a socket ping for `--probe`** | **Alternative:** a second socket | **Trade-off:** no extra listener; a hung JVM is detected by the stale heartbeat (2026-12-06)
- **Runner normalises output permissions after each check** | **Alternative:** capabilities for the OFE | **Trade-off:** both containers keep dropping all capabilities; a check could still lock its own files while it runs, which only affects its own record (2026-12-06)
