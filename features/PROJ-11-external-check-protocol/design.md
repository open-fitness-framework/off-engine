# Design: PROJ-11 External Check Protocol v1 and Python Reference Check

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-spi
+-- ExternalCheckProtocol      the protocol id (…/ofe/check-protocol/v1), the one version the OFE speaks

off-engine-core
+-- runner (launcher, as docs/stack.md places it; PROJ-14's runner uses the same classes)
|   +-- CheckProtocol          the protocol v1 artifact: one JSON Schema 2020-12 document
|   |                          (request, response, declaration) shipped with the engine + its ArtifactRef
|   +-- ExternalChecks         reads the external-checks directory at startup: one check per
|   |                          subdirectory with check.json; collects every problem
|   +-- ExternalCheck          one declared check; joins the registry like a Java check
|   |                          (id, version, definitions read from definitions/, command, timeout)
|   +-- LaunchSettings         the process limits: address space, processes, file size (= evidence
|   |                          file limit); CPU time follows the deadline
|   +-- internal
|       +-- Launcher           starts one process per statement under all controls, writes the
|       |                      request, reads response and stderr, enforces deadline and kill
|       +-- ProcessTree        finds and ends the whole process tree (SIGTERM, 5 s, SIGKILL)
|       +-- Declarations, Requests, Responses   strict readers/writers of the three JSON shapes
+-- registry/CheckRegistry     gets external checks as a third source, the source label
|                              "external: <directory>", and checks.disable
+-- execution/CheckExecutor    runs an external check through the launcher instead of a thread:
                               deadline = min(global, timeoutSeconds); maps the launch outcome to
                               the same records as for Java checks (CHECK_FAILED, CHECK_TIMEOUT,
                               CHECK_OUTPUT_INVALID, or the normal validation of the result)

off-engine-cli
+-- ofe check-protocol [--ref]   prints the schema bytes or its ArtifactRef
+-- ofe checks list              source "external: <directory>" (JSON: source "external", directory)
+-- options --external-checks-dir, --checks-disable

checks/python-attribute-completeness/   uv project (Python ≥ 3.12)
+-- check.json                 declaration (id …/ofe/checks/python-attribute-completeness, protocol v1,
|                              the published attribute completeness definition, command ["./check.py"])
+-- definitions/               the exact bytes of the attribute completeness definition 1.0
+-- check.py                   the check: standard library only (csv, sqlite3 read-only, decimal)
+-- tests/                     pytest (via uv)

off-engine-e2e
+-- PythonParityTest           Java check vs. Python check through the real launcher on the parity set
```

## B) Data Model
**Declaration (`check.json`)**, one per check directory: `id` (absolute URI), `version`, `protocol` (the v1 id), `definitions` (list of `ArtifactRef`), `command` (non-empty list of strings), optional `timeoutSeconds` (positive integer). The definition documents lie in `definitions/` of the same directory; any file name, matched by digest.

**Request** (OFE → check, stdin, one JSON document): `protocol`, `check` {`id`, `version`}, `definition` (`ArtifactRef`), `definitionDocument` (the parsed definition), `parameters`, `configuration` (only if there is one), `snapshot` (`{"digestKind":"content","path"}` or `{"digestKind":"manifest","root","files"}`, absolute paths), `outputDir` (absolute), `deadline` (RFC 3339, UTC).

**Response** (check → OFE, stdout, at most 1 MiB): `protocol`, `result` — either `{"kind":"test","outcome":"earl:passed|…","reason"?}` or `{"kind":"measurement","executionStatus":"completed|…","value"?:{type,value,unit?}}` — plus optional `details` (object), `evidence` (list of `{path, mediaType, role, description?}`, paths relative to `outputDir`) and `limitations` (list of strings). The spellings are the ones OFF records use (`earl:passed`, `completed`, `EXECUTION_ERROR`, role `log` …), so a response reads like the result part of a record.

**Per statement on disk:** a private directory `external-<n>` in the job's work directory (mode 0700) is the process's working directory, `HOME` and `TMPDIR`; it is deleted after the statement. Evidence goes to the statement's output directory as for Java checks; only accepted evidence survives (PROJ-8).

**New configuration (flat keys, as in the existing scheme):**
- `externalChecksDirectory` / `OFE_EXTERNAL_CHECKS_DIR` / `--external-checks-dir` (path; none by default)
- `checksDisable` / `OFE_CHECKS_DISABLE` / `--checks-disable` (check ids; list in YAML, comma-separated elsewhere)
- `externalCheckMaxMemoryBytes` (default 2 GiB) and `externalCheckMaxProcesses` (default 64); the file size limit is `maxEvidenceFileBytes`, CPU time is the deadline in seconds.

## C) Technical Decisions
- **External checks are `Check`s in the registry.** An external check implements the same SPI interface for its identity and definitions, so the registry's existing rules apply unchanged: absolute-URI ids (`INVALID_CHECK`), digest-verified definitions (`DEFINITION_NOT_FOUND`, `DEFINITION_DIGEST_MISMATCH`), exact `ArtifactRef` matching, registry digest, `DUPLICATE_CHECK` across all sources.
- **The executor knows external checks.** A Java check is abandoned on timeout; an external process must be killed and the kill takes up to 5 s. The executor therefore lets the launcher own the deadline and then maps the launcher's outcome (completed result, failed, timed out, invalid output) to the same records. A completed result goes through exactly the same validation as a Java result (evidence rules, kind, generic record checks).
- **No shell anywhere.** The command runs as an argument list through the JDK's process API. The first element is resolved at startup: an executable file relative to the check directory, or a name found on the fixed `PATH`. A script with a `#!` line additionally needs its interpreter (e.g. `/usr/bin/env python3` → `python3` on the fixed `PATH`), so that a missing `python3` is `COMMAND_NOT_FOUND` at startup (EC-5) rather than a failure per statement.
- **Process controls on Linux via standard tools.** Java cannot set resource limits or sessions itself, so the launcher starts `setsid` (own session, so the whole tree can be found and killed) and `prlimit` (address space, CPU seconds, file size, processes), both as plain argument lists from `/usr/bin`. If they are missing while external checks are configured on Linux, startup fails (`COMMAND_NOT_FOUND`). On Windows and macOS only the deadline applies and a single warning is logged.
- **The process limit is honest about what Linux offers.** `RLIMIT_NPROC` counts every task of the user, including the JVM's own threads. The launcher therefore sets it to the user's current number of tasks plus 64, so the check can start up to 64 processes or threads of its own (fewer if parallel checks run at the same time); a check that escapes its session is the runner's job (PROJ-14). This was the approved assumption.
- **Clean environment and handles.** The environment is cleared and set to exactly `PATH`, `LANG`, `TZ`, `HOME`, `TMPDIR`. The JDK closes every descriptor except stdin, stdout and stderr in the child; a test asserts it from inside a check.
- **I/O never blocks the OFE.** The request is written on its own thread (a check that never reads stdin cannot block, EC-2); stdout is read up to 1 MiB (more → tree killed, `CHECK_OUTPUT_INVALID`, EC-1); stderr is read up to 64 KiB for the log and the rest is drained and dropped. After the main process exits, whatever is left in its session (daemons, EC-3) is killed before the result is used.
- **Strict readers, schema in tests.** As for orders and manifests, the engine validates the three shapes with hand-written strict readers; tests validate requests, responses and declarations against the shipped schema with networknt (test scope), so the readers and the schema cannot drift apart. No new runtime dependency.
- **Python check = Java rules, standard library.** The reference check repeats PROJ-9's detection (SQLite header + GeoPackage `application_id`, otherwise strict UTF-8 → CSV), CSV rules (RFC 4180, optional BOM, header required, duplicate header names and wrong field counts unreadable, empty lines are rows), GeoPackage rules (read-only immutable URI, no attachments, `trusted_schema` off, `query_only` on, single features/attributes table, binary values never read) and the truncated 12-digit ratio with integer arithmetic. It declares the published definition, so it collides with the Java check unless the Java check is disabled — exactly what AC-19 asks.
- **Parity through the real path.** The parity test builds two registries (Java only; Python external with the Java check disabled) and runs the same statements through `CheckExecutor`, comparing status, value, details and limitations on every fixture of AC-20.

## D) Dependencies
- No new Java runtime packages.
- Python: pytest as a development dependency of the uv project only (`uv.lock` committed); the check uses only the standard library.
- System tools at runtime on Linux: `setsid` and `prlimit` (util-linux, present in the Ubuntu base of the image).

## E) Backend Needed?
No server-side change: the launcher is engine code, used by the CLI now and by the runner (PROJ-14) later.

## F) Operations
- **New dependencies → health check:** none (external checks are read once at startup; a configured but broken directory stops the OFE).
- **New state → `state`:** none. The per-statement private directory lives in the job directory and is deleted after the statement. `docs/operations.md` gets the optional read-only external-checks directory.
- **New secrets (names only):** none.
- **Feature flag:** none; external checks are off unless a directory is configured. The Python check ships in the image at `/opt/ofe/checks/python-attribute-completeness` and is not registered by default.
- **Pipeline:** `ci.yml` gets a job that runs the Python check's pytest via uv; `dependabot.yml` gets the uv ecosystem for that directory. The `Dockerfile` copies the check into the image.

## Decision Log
- **Launcher owns the deadline for external checks** | **Alternative:** wrap the process in `Check.execute` and let the executor abandon the thread | **Trade-off:** a small special case in the executor, but kill and `CHECK_TIMEOUT` are reliable and the process tree is gone before the record is written (2026-12-06)
- **`setsid` + `prlimit` wrappers** | **Alternative:** a native helper or Java's foreign function API | **Trade-off:** depends on util-linux being installed (checked at startup), but needs no native code and Java 21 has no final FFM API (2026-12-06)
- **Shebang interpreter checked at startup** | **Alternative:** `["python3", "check.py"]` | **Trade-off:** the working directory is the private directory and arguments are passed unchanged, so a relative script argument would not be found; an executable script resolved against the check directory works and EC-5 still fails at startup (2026-12-06)
- **Protocol response uses OFF record spellings** (`earl:passed`, `completed`) | **Alternative:** bare names (`passed`) | **Trade-off:** check authors can copy from reports; one spelling everywhere (2026-12-06)
- **Hand-written readers + schema tests** | **Alternative:** networknt in `off-engine-core` at runtime | **Trade-off:** more code, but no change to the stack's dependency exception (decided for `off-engine-checks` only) (2026-12-06)
