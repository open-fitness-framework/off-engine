# PROJ-11: External Check Protocol v1 and Python Reference Check

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-6 (check SPI result model, registry, execution API, failure mapping)
- PROJ-7 (orders and reports, so external checks run inside `assess`)
- PROJ-8 (evidence files and limits), PROJ-9 (the completeness rules and fixtures the Python check must match)
- PROJ-10 (the buildings fixtures the parity test uses, AC-20)
- Used by PROJ-14 (the runner runs external checks with the same launcher)

## User Stories
- As a check author I want to implement a check in any language (Python, a GDAL wrapper, the CDISC CORE engine) without touching the OFE so that existing tools can produce OFF evidence.
- As an operator I want to install an external check by dropping a directory with a declaration so that adding checks needs no rebuild.
- As a report consumer I want external checks to follow exactly the same result and failure rules as Java checks so that reports mean the same whatever language produced them.
- As an operator I want external check processes to get no secrets, no inherited handles and hard limits so that a buggy or hostile check cannot leak or exhaust anything.
- As the OFF project I want a reference external check that matches the Java check exactly so that the protocol is proven end to end.

## Out of Scope
- Artifact access for external checks (PROJ-6 AC-24 gives it to Java checks); a later protocol version can add it
- Network isolation of check processes (the runner, PROJ-14)
- Running checks at startup to test them
- Shell commands, environment variables chosen by the check, or other protocol versions than v1
- Resource limits on Windows and macOS beyond the time limit
- Other Python checks; publishing the Python check as a package

## Acceptance Criteria

**Protocol v1**
- [ ] AC-1: Given the engine, when the protocol artifact is requested (`ofe check-protocol`, `--ref`), then it returns one JSON Schema 2020-12 document with `$id` `https://open-fitness-framework.org/ofe/check-protocol/v1` that defines the request, the response and the declaration, with its `ArtifactRef`; v1 bytes never change.
- [ ] AC-2: Given a statement for an external check, then the OFE writes one JSON request to the process's stdin and closes it; the request has `protocol`, `check` (id, version), `definition` (`ArtifactRef`), `definitionDocument`, `parameters`, `configuration` (absent if none), `snapshot` (`{"digestKind":"content","path"}` or `{"digestKind":"manifest","root","files"}`), `outputDir` and `deadline` (RFC 3339 UTC), and validates against the protocol schema.
- [ ] AC-3: Given the process exits 0 with a response on stdout that validates against the protocol schema, then the OFE maps it to the PROJ-6 result model (`result` with `kind` `test` and `outcome`/`reason`, or `kind` `measurement` with `executionStatus` and `value`; `details`; `evidence` with paths relative to `outputDir`, `mediaType`, `role`, optional `description`; `limitations`), and from there the same validation as for Java checks applies.
- [ ] AC-4: Given the process exits with any other code, then the record is replaced as `CHECK_FAILED` (PROJ-6), whatever stdout contains.
- [ ] AC-5: Given exit 0 with an empty, non-JSON, schema-invalid or other-protocol response, or a response above 1 MiB, then the record is replaced as `CHECK_OUTPUT_INVALID`.
- [ ] AC-6: Given stderr output, then up to 64 KiB of it go to the engine log, and nothing of it to the report.

**Declaration and registry**
- [ ] AC-7: Given a configured external-checks directory, when the engine starts, then every subdirectory with a `check.json` is read as one external check: `id` (an absolute URI, otherwise `INVALID_CHECK` as in PROJ-6 AC-23), `version`, `protocol`, `definitions` (`ArtifactRef`s), `command` (non-empty argument list) and optional `timeoutSeconds`; a declaration that does not validate fails startup with `INVALID_DECLARATION` naming the directory.
- [ ] AC-8: Given a declaration, then its definition documents are read from `definitions/` in its directory and verified against the declared digests (`DEFINITION_NOT_FOUND`, `DEFINITION_DIGEST_MISMATCH`); a protocol the OFE does not speak fails with `UNSUPPORTED_PROTOCOL`; a first `command` element that is neither on the fixed `PATH` nor an executable file relative to the check directory fails with `COMMAND_NOT_FOUND`; no check is executed at startup.
- [ ] AC-9: Given `command`, then it is executed as an argument list without a shell; arguments are passed unchanged; nothing in the declaration or request is interpreted by a shell.
- [ ] AC-10: Given external checks, then they are part of the registry like Java checks: matched by exact `ArtifactRef`, included in the registry digest, `DUPLICATE_CHECK` with any other check, and listed by `ofe checks list` with source `external: <directory>`.
- [ ] AC-11: Given `timeoutSeconds` larger than the global per-statement deadline, then the global deadline applies; a smaller value applies to that check.
- [ ] AC-12: Given `checks.disable` in the configuration with a check id, then that check is not registered; a listed id that matches no check fails startup with `UNKNOWN_CHECK_IN_CONFIGURATION`.

**Process controls**
- [ ] AC-13: Given an external check process, then its environment contains exactly `PATH=/usr/local/bin:/usr/bin:/bin`, `LANG=C.UTF-8`, `TZ=UTC`, `HOME` and `TMPDIR` (both a private temporary directory per statement), and no other variable; a test with a secret in the OFE's environment asserts that the check cannot see it.
- [ ] AC-14: Given a process, then its working directory is that private temporary directory, it inherits no open files or sockets besides stdin, stdout and stderr, and the directory is deleted after the statement, keeping only accepted evidence (PROJ-8).
- [ ] AC-15: Given a process (and its children) still running at the deadline, then it receives `SIGTERM`, then `SIGKILL` 5 seconds later, the whole process tree is gone afterwards, and the record is `CHECK_TIMEOUT`.
- [ ] AC-16: Given Linux, then the process runs with limits (configurable): 2 GiB address space, CPU time up to the deadline, maximum file size = the configured per-file evidence limit, 64 processes; a check exceeding one ends with `CHECK_FAILED` or `CHECK_TIMEOUT`; on Windows and macOS only the time limit applies and the engine logs a warning once.
- [ ] AC-17: Given the CLI, then external checks run locally under these controls with the user's network; `ofe checks list` marks them as external.

**Python reference check**
- [ ] AC-18: Given `checks/python-attribute-completeness/` (uv project with `check.py`, `check.json`, `definitions/`), then its check id is `https://open-fitness-framework.org/ofe/checks/python-attribute-completeness`, it speaks protocol v1, implements the attribute completeness definition of PROJ-9 for single-file CSV and GeoPackage with exactly PROJ-9's rules and limitation codes, and uses only the Python standard library at runtime (`csv`, `sqlite3` opened read-only, `decimal`).
- [ ] AC-19: Given the image, then it contains the check at `/opt/ofe/checks/python-attribute-completeness`, and the default configuration does not register it; enabling it requires pointing the external-checks directory there and listing the Java completeness check in `checks.disable`.
- [ ] AC-20: Given the parity fixture set (PROJ-10 buildings as CSV and GeoPackage; 2 of 3 present; zero records; missing column; empty strings; whitespace-only values; an unreadable file; an ambiguous GeoPackage; a directory snapshot), when the Java check and the Python check (through the real launcher and protocol) run on each, then their results are identical: status, value string, details and limitation codes.
- [ ] AC-21: Given the Python check's own tests, then `pytest` runs via uv in CI, and a protocol test runs the check from the OFE's side.

## Edge Cases
- EC-1: The check writes a huge amount to stdout → reading stops at 1 MiB, the process is killed, `CHECK_OUTPUT_INVALID`.
- EC-2: The check never reads stdin → the request write does not block the OFE beyond the deadline; `CHECK_TIMEOUT`.
- EC-3: The check forks a daemon and exits 0 → the daemon is killed with the process tree after the response is read.
- EC-4: The check references evidence outside `outputDir` (absolute path, `..`, symbolic link) → `CHECK_OUTPUT_INVALID` (PROJ-6 AC-18).
- EC-5: `python3` is not installed where the CLI runs → `COMMAND_NOT_FOUND` at startup, only if the external-checks directory is configured.
- EC-6: Two declarations in one directory tree for the same definition → `DUPLICATE_CHECK`.
- EC-7: The response contains a value for a test result, or an outcome for a measurement → `CHECK_OUTPUT_INVALID`.

## Technical Requirements (optional)
- The launcher is part of `off-engine-core` and is the one the runner (PROJ-14) uses.
- Codes of our own (`INVALID_DECLARATION`, `UNSUPPORTED_PROTOCOL`, `COMMAND_NOT_FOUND`) in the documented enum.
- Python ≥ 3.12 for the reference check (`docs/stack.md`).

## Open Questions
- [ ] _none_

## Product Decisions
- PROJ-10 added to the dependencies (2026-12-05): the parity test (AC-20) uses its buildings fixtures. Handed over too early once (#39, closed); it is handed over again after PROJ-8, PROJ-9 and PROJ-10.
- External check ids are absolute URIs like Java check ids (PROJ-6 AC-23, #35); the reference check is `https://open-fitness-framework.org/ofe/checks/python-attribute-completeness` (2026-12-05).
- Protocol v1: one JSON request on stdin, one JSON response on stdout, data and evidence passed as paths; exit 0 means "response present"; the response is exactly the PROJ-6 result model (2026-12-05).
- The protocol, request, response and declaration are one versioned JSON Schema artifact (`…/ofe/check-protocol/v1`) (2026-12-05).
- External checks are declared by `check.json` in their own directory, run as argument lists without a shell, and join the registry under the same rules as Java checks; they are never run at startup (2026-12-05).
- The OFE contains every external process itself (clean environment, private directory, no inherited handles, killed process tree, Linux limits); network isolation stays with the runner (2026-12-05).
- Evidence files never go through stdout; the file size limit of a check follows the configured evidence limit (2026-12-05).
- The Python reference check ships in the image but is not active by default; switching to it requires disabling the Java check explicitly (`checks.disable`), so no duplicate is ever resolved silently (2026-12-05).
- Parity with the Java check is proven on a shared fixture set through the real protocol (2026-12-05).
