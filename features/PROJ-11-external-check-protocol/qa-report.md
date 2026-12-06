# QA Report: PROJ-11 External Check Protocol v1 and Python Reference Check (#49)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** the head of `factory/49` (see the PR)

## Result
**Production-ready:** Yes
- Acceptance criteria: 21 of 21 passed (AC-16 on Windows/macOS: the warning path is covered by code review only, the build runs on Linux)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one hardening found and fixed during QA, see Security)

## Acceptance Criteria
- ✅ AC-1: `ofe check-protocol` prints the exact schema bytes (JSON Schema 2020-12, `$id` `https://open-fitness-framework.org/ofe/check-protocol/v1`, `$defs` `request`, `response`, `declaration`), `--ref`/`--json` its `ArtifactRef`, `--out` a file. The schema validates against the 2020-12 meta-schema and its digest is pinned by a test (`3a0998ee…dc876`), so v1 bytes cannot change unnoticed (`CheckProtocolTest`, `BindingCommandsTest`).
- ✅ AC-2: The request has exactly `protocol`, `check`, `definition`, `definitionDocument`, `parameters`, `configuration` (absent without one), `snapshot` (`content`/`path` or `manifest`/`root`/`files`), `outputDir`, `deadline` (RFC 3339 UTC); stdin is closed after it. A real check captured the request and it validates against `#/$defs/request` (`ExternalCheckLaunchTest.theRequestCarriesEveryMember…`, `…ADirectorySnapshotIsAManifest`).
- ✅ AC-3: Exit 0 with a valid response becomes the record (test and measurement, details, evidence relative to `outputDir` incl. description, limitations); the result then goes through the same validation as a Java result (a value out of range is `CHECK_OUTPUT_INVALID`, the wrong kind too).
- ✅ AC-4: Exit 3 with a valid response on stdout and a check killed by `SIGKILL` both give `CHECK_FAILED`.
- ✅ AC-5: Empty stdout, non-JSON, schema-invalid, another protocol and more than 1 MiB all give `CHECK_OUTPUT_INVALID`; 50 schema cases show the strict reader and the schema agree in both directions (`CheckProtocolTest`).
- ✅ AC-6: 100 KB of stderr: the first 64 KiB are logged once (`external_check.stderr`, with the total size), nothing appears in the record.
- ✅ AC-7: Every subdirectory with `check.json` is read, others are ignored; a declaration that is not JSON, has unknown or missing members, an empty command or a non-integer/zero `timeoutSeconds` fails with `INVALID_DECLARATION` naming the directory; a non-URI id fails with `INVALID_CHECK` naming `external: <directory>`.
- ✅ AC-8: Definitions are read from `definitions/` and matched by digest (`DEFINITION_NOT_FOUND`, `DEFINITION_DIGEST_MISMATCH`); a `v2` protocol is `UNSUPPORTED_PROTOCOL`; a program not found (name not on the fixed PATH, absolute path, `../` escape, not executable, missing `#!` interpreter) is `COMMAND_NOT_FOUND`; a marker file proves nothing ran at startup.
- ✅ AC-9: Arguments `$HOME`, `; touch /tmp/ofe-pwned`, `*`, `a b`, `` `id` `` and an empty string arrive unchanged in `sys.argv`; no shell is involved anywhere (the Linux wrappers `setsid` and `prlimit` are argument lists as well).
- ✅ AC-10: External checks are in the registry with exact `ArtifactRef` matching, change the registry digest, collide with Java checks and with each other (`DUPLICATE_CHECK`), and `ofe checks list` shows `[external: <directory>]` (JSON `"source":"external"`, `"directory"`).
- ✅ AC-11: `timeoutSeconds` 30 with a global 10 min deadline gives 30 s; with a global 5 s it gives 5 s; a check with a 1 s effective deadline is ended after 1 s.
- ✅ AC-12: `checksDisable` (file, `OFE_CHECKS_DISABLE`, `--checks-disable`) unregisters the check; an unknown id fails with `UNKNOWN_CHECK_IN_CONFIGURATION`.
- ✅ AC-13: The check's environment is exactly `PATH=/usr/local/bin:/usr/bin:/bin`, `LANG=C.UTF-8`, `TZ=UTC`, `HOME`, `TMPDIR`; the build sets `OFE_TEST_SECRET` for the OFE and the test asserts the check cannot see it.
- ✅ AC-14: The working directory equals `HOME`/`TMPDIR` = `<work>/external-<n>`; `os.fstat` on descriptors 3–1023 fails inside the check (only stdio inherited); the private directory is deleted after the statement, also when the check locked it with `chmod 0`; accepted evidence stays, unreferenced files are discarded.
- ✅ AC-15: A check and its forked child that both ignore `SIGTERM` are killed with `SIGKILL` after the 5 s grace period (run took ≥ 7 s with a 2 s deadline); both pids are gone afterwards; the record is `CHECK_TIMEOUT`. A check that obeys `SIGTERM` is gone well before the grace period ends.
- ✅ AC-16: Inside the check `RLIMIT_AS`, `RLIMIT_CPU` (= deadline in seconds), `RLIMIT_FSIZE` (= evidence file limit) are exactly the configured values, `RLIMIT_NPROC` is the user's tasks plus the configured count; exceeding address space, file size or process count gives `CHECK_FAILED`, a CPU loop gives `CHECK_FAILED` or `CHECK_TIMEOUT`. Note: CPython (and any program that ignores `SIGXFSZ`) sees the file size limit as a write error (`EFBIG`) instead of a kill; a check that handles the error normally fails with it, and one that swallows it can at most leave a file truncated at the limit. A first CI run caught a test that let Python swallow the error in a destructor; fixed. On Windows/macOS only the time limit applies and one warning is logged (code path reviewed; no such runner in CI).
- ✅ AC-17: `ofe assess` with the CLI ran the Python check locally through the launcher (smoke test on the PROJ-10 buildings GeoPackage: value `0.987`, details `1000`/`987`); `ofe checks list` marks it external.
- ✅ AC-18: `checks/python-attribute-completeness/` is a uv project with `check.py`, `check.json` (id `https://open-fitness-framework.org/ofe/checks/python-attribute-completeness`, protocol v1), `definitions/` (byte-identical to the Java check's definition, asserted); a test asserts it imports only standard library modules.
- ✅ AC-19: The `Dockerfile` copies the check to `/opt/ofe/checks/python-attribute-completeness` (program with mode 0755); nothing registers it by default; `checks list --external-checks-dir checks` without `--checks-disable` fails with `DUPLICATE_CHECK`, with the Java check disabled it lists the Python check. (`hadolint` passes; the image itself is built in the PR's `delivery` run.)
- ✅ AC-20: `PythonParityTest` runs 31 fixtures through both registries (Java; external directory + `checksDisable`) and the real executor/launcher: PROJ-10 buildings CSV and GeoPackage (4 attributes each, incl. the geometry column), 2 of 3 present, zero records, missing column, empty strings, whitespace-only values, unreadable files (field count, duplicate header, unclosed quote, corrupt GeoPackage), ambiguous GeoPackages (two tables, none), a directory snapshot, plus not UTF-8, BOM/CRLF/quoted line breaks, empty lines, an empty file, a blob in a text column. Status, value string, details and the full limitation lines are identical. Changing the Python truncation to 11 digits makes the test fail (checked).
- ✅ AC-21: 31 pytest tests run via `uv run --locked pytest` (new CI job `python-check`); the protocol tests from the OFE's side run in `./mvnw -B verify`.

## Edge Cases
- ✅ EC-1: An endless stdout writer is stopped at 1 MiB, the tree is killed, `CHECK_OUTPUT_INVALID (RESOURCE_LIMIT)`, well within the deadline.
- ✅ EC-2: A check that never reads stdin while the OFE writes a 512 KB request: `CHECK_TIMEOUT` after the 1 s deadline, the OFE is not blocked.
- ✅ EC-3: A double-forked daemon that closed stdout/stderr is killed after the response is read (found through its session).
- ✅ EC-4: Evidence at an absolute path, with `..` or through a symbolic link out of the output directory: `CHECK_OUTPUT_INVALID`.
- ✅ EC-5: `#!/usr/bin/env <missing interpreter>` fails at startup with `COMMAND_NOT_FOUND`, only when the external-checks directory is configured.
- ✅ EC-6: Two declarations for the same definition: `DUPLICATE_CHECK`.
- ✅ EC-7: A value in a test result and an outcome in a measurement result: `CHECK_OUTPUT_INVALID`.

## Bugs
- None open.

## Security
- **Fixed during QA:** stderr of a check was logged verbatim, so a check could forge log lines with line breaks or terminal escape sequences in plain-text logs. Control characters are now escaped (`\n`, `\u001b`, …); a test asserts it.
- No shell anywhere; the program is resolved at startup and must lie inside the check directory or on the fixed `PATH`.
- No secrets in the check's environment (asserted), no inherited descriptors (asserted), private 0700 directory per statement, deleted afterwards.
- Responses are parsed with off-core's strict parser and size limits; invalid output is never signed.
- **Known limitation (by design, spec "Out of Scope"):** an external check run by the CLI or with `checks.runner=local` runs as the OFE's user and can read files that user can read (e.g. the signing key file) and use the network; isolation from the OFE's files and network is the runner's job (PROJ-14). A check that calls `setsid` itself escapes the tree kill; also the runner's job (approved assumption). `RLIMIT_NPROC` counts all tasks of the user, so the 64-process budget is shared by checks running in parallel.

## Automated Tests
- Unit (core): `CheckProtocolTest` (50), `ExternalChecksTest` (14), `ExternalCheckLaunchTest` (24, Linux, real processes); CLI: `ChecksCommandTest` (+5), `BindingCommandsTest` (+1); e2e: `PythonParityTest` (3). Python: 31 pytest tests.
- `./mvnw -B verify` green (format, Error Prone + NullAway, all tests, coverage gates, javadoc); the launch tests ran three more times without a flaky failure.

## Screenshots
None: no UI (CLI and engine only).
