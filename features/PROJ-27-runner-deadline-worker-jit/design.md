# Design: PROJ-27 Runner Layout Fixes: Job Deadline from the Runner's Settings, Optimizing JIT Compiler in Check Workers

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- runner
|   +-- RunnerProtocol            protocol id v5; javadoc names the two new hello members
|   +-- RunnerHello               the three compared values (protocol, registry digest,
|   |                             check-configuration digest) plus, only in a runner's v5 hello,
|   |                             the runner's execution settings (checkParallelism, checkTimeout);
|   |                             "matches" compares only the three values, never the settings
|   +-- internal/RunnerMessages   writes the runner's hello with the two members; reads the two
|   |                             directions separately:
|   |                             - the OFE's hello (read by the runner): exactly the v4 members
|   |                             - the runner's hello (read by the OFE): the protocol id first;
|   |                               a v5 hello must carry both members with positive values,
|   |                               otherwise a protocol error naming the member; a hello of
|   |                               another version is read without them and is a mismatch
|   +-- RunnerServer              announces the settings its job checks really use (no second
|   |                             source of truth); compares the client's hello with "matches"
|   +-- JobChecks                 new: settings() — the parallelism and timeout the job runs with
|   |   +-- worker/WorkerChecks   returns its execution settings
|   |   +-- InProcessChecks       returns the LocalChecks' settings
|   +-- RemoteChecks              no longer takes the OFE's own execution settings; each
|   |                             connection keeps the runner's hello; the job deadline in run
|   |                             (rounds = ceil(statements / runner parallelism) × runner
|   |                             timeout), the wait for result (deadline + 30 s) and the wait
|   |                             for validated (runner timeout + 30 s) use that connection's
|   |                             values; runner.connected logs parallelism and timeoutSeconds
|   +-- worker/WorkerProcess      worker command line without -XX:TieredStopAtLevel=1 (C2 on);
|                                 everything else unchanged (Serial GC, heap, attach, perf data,
|                                 OOM exit, private tmp/home)
off-engine-cli
+-- ServeCommand                  stops passing its execution settings to RemoteChecks; still
                                  validates and logs them (checks.loaded), no warning (AC-10)
docs/operations.md, CHANGELOG.md  protocol v5, which values govern, worker JVM options, sizing
```

## B) Data Model
Nothing is stored. The runner protocol `hello` from the runner gains two members:
- `checkParallelism`: a whole number from 1 to 1024 (the range the configuration accepts)
- `checkTimeout`: an ISO 8601 duration string such as `PT10M`, the same notation the setting uses; it must be positive

The OFE's `hello` is unchanged apart from the protocol id. The values live only in memory, per connection: a reconnect replaces them.

## C) Technical Decisions
- **The runner announces what it actually uses:** the runner server reads the settings from the component that runs the checks, so the values in `hello` can never differ from the values that time the statements.
- **The OFE reads the settings from the connection it hands the job to:** the deadline is built when the job is handed over (as today), from that connection's hello; a reconnect with other values automatically applies to the next job (AC-9, EC-3, EC-4). The OFE's own `checkParallelism`/`checkTimeout` are no longer passed to the remote runner at all, so they cannot have an effect (AC-4, AC-10).
- **Protocol id first, then the new members:** a v4 runner's hello (without the members) is a mismatch, not a protocol error (AC-2); only a v5 hello with bad values is a protocol error (AC-3). Members of a hello naming another version are not enforced, because only "it is a mismatch" matters there.
- **Only the three values are compared:** a difference between the runner's and the OFE's execution settings is never a mismatch (AC-1).
- **ISO 8601 duration on the wire:** the same notation as the setting (`OFE_CHECK_TIMEOUT=PT10M`), unambiguous and exact (sub-second values survive). An upper bound is not needed beyond what `Duration` holds; the deadline arithmetic saturates instead of overflowing.
- **C2 in all workers, including the verification workers at startup (EC-9):** they share one command line; there is no reason to keep a second variant, and their outcome does not depend on the compiler.
- **Serial GC stays:** the spec's decision; it only changes if the QA measurement shows the GC causes a remaining gap (AC-14).

## D) Dependencies
- No new packages

## E) Backend Needed?
Not applicable (engine and runner protocol change only; no new service).

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none (bug fix; the protocol version must change for both processes together)
- **Operator impact:** update the OFE and the runner together (same image); the workaround of equal `OFE_CHECK_PARALLELISM` in both services is no longer needed. Worker memory with C2 is re-checked against the sizing rule in QA (code cache and compiler threads).

## Decision Log
- **Settings source on the runner = the job checks' settings** | **Alternative:** pass the settings to `RunnerServer` separately | **Trade-off:** one extra interface method instead of two values that could drift apart (2026-12-09)
- **Drop the execution settings from `RemoteChecks.start`** | **Alternative:** keep the parameter and ignore it | **Trade-off:** a signature change in a 0.x API, but the OFE's values can provably no longer reach a remote job (2026-12-09)
- **`checkTimeout` as ISO 8601 string** | **Alternative:** whole milliseconds as a number | **Trade-off:** needs parsing, but matches the configuration notation and the operations docs (2026-12-09)
- **C2 also in verification workers** | **Alternative:** keep C1 there for a faster startup | **Trade-off:** startup verification may use a little more CPU; one command line is simpler and tested once (2026-12-09)
