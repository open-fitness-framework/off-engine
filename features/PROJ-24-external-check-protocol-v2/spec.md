# PROJ-24: External Check Protocol v2 with Artifact Access

**Status:** Planned
**Created:** 2026-12-08

## Dependencies
- PROJ-6 (artifact access for Java checks, AC-24: exact `ArtifactRef`, configured artifact directories, off-core's local resolvers and per-artifact limit, "not available", never a path into the artifact directories)
- PROJ-11 (external check protocol v1, declaration, launcher, private directory per statement, failure mapping, `INVALID_DECLARATION`, `UNSUPPORTED_PROTOCOL`)
- PROJ-14 (the runner resolves artifacts from the same artifact directories, mounted read-only, AC-20)

## User Stories
- As a check author I want my external check (Python, a wrapped native tool) to read pinned artifacts named in its parameters, such as a schema bundle or codelist snapshots, so that checks needing them can run as separate processes instead of in-JVM plug-ins.
- As an operator I want third-party checks that need artifacts to be able to run with process isolation, so that I don't have to trust them inside a JVM.
- As a report consumer I want an external check to see exactly the verified artifact bytes a Java check would see, so that results don't depend on the language a check is written in.
- As a maintainer of an existing external check I want protocol v1 to keep working unchanged, so that nothing breaks.

## Out of Scope
- Asking for artifacts while the process runs (a two-way protocol)
- Detecting artifact references in `parameters` automatically; only declared pointers are resolved
- Artifacts from anywhere but the configured artifact directories (from the order, downloaded, from the OFC)
- A shipped v2 reference check, and moving the Python reference check (PROJ-11) to v2
- Changes to the response format other than its `protocol` id
- Pinning external check directories (PROJ-25)
- Network access for external checks
- A file system sandbox for external checks in the CLI (they run as the operator's user, PROJ-11)

## Acceptance Criteria

**Protocol v2**
- [ ] AC-1: Given the engine, when `ofe check-protocol --version 2` runs (with `--ref` / `--json`), then it returns one JSON Schema 2020-12 document with `$id` `https://open-fitness-framework.org/ofe/check-protocol/v2` (or its `ArtifactRef`); v2 bytes never change; without `--version`, and with `--version 1`, it returns v1 exactly as today.
- [ ] AC-2: Given the v2 schema, then v2 equals v1 except for exactly these changes: `protocol` is the v2 id in declaration, request and response; the declaration may have `artifactParameters`, a non-empty array of JSON Pointers into `parameters` in which a segment `*` matches every element of an array; the request has `artifacts` if and only if the declaration has `artifactParameters`; `artifacts` is an array whose entries are either `{"artifact": <ArtifactRef>, "path": <absolute path>}` or `{"artifact": <ArtifactRef>, "available": false}`; the response is otherwise unchanged. The schema's descriptions state every rule of AC-5 to AC-8 that the schema cannot express.
- [ ] AC-3: Given external checks, then a declaration chooses its protocol with `protocol`: v1 checks keep working exactly as today, v2 checks get the request of AC-2; a v1 declaration with `artifactParameters` fails startup with `INVALID_DECLARATION`; any other protocol fails with `UNSUPPORTED_PROTOCOL` as today.
- [ ] AC-4: Given a v2 declaration whose `artifactParameters` contains an entry that is not a valid JSON Pointer (with `*` segments allowed), then startup fails with `INVALID_DECLARATION` naming the check directory and the entry.

**Resolving artifacts**
- [ ] AC-5: Given a statement for a v2 check, when the OFE prepares its process, then every value in the statement's `parameters` that a declared pointer matches and that is an `ArtifactRef` is resolved exactly as for Java checks (PROJ-6 AC-24): only from the configured artifact directories, with off-core's local resolvers, verified against id and digest, at most off-core's per-artifact limit (16 MiB), nothing downloaded.
- [ ] AC-6: Given a resolved artifact, then the process gets a read-only copy with exactly the verified bytes inside its private directory (PROJ-11 AC-14), listed in `artifacts` with the copy's absolute path; an artifact that is missing, does not match its digest, is too large or cannot be read is listed with `"available": false`, without a reason; the process never gets a path into the artifact directories, and no artifact content travels in the request itself.
- [ ] AC-7: Given the same `ArtifactRef` at several matched pointers, then it is copied once and listed once; `artifacts` is sorted by `id`, then by digest value; it is an empty array when the declaration has pointers but none of them matches an `ArtifactRef` in this statement.
- [ ] AC-8: Given a statement has ended, then the copies are deleted with the private directory, as everything else in it except accepted evidence (PROJ-11, PROJ-8); a test check that tries to modify its copy is refused on Linux (read-only file); in the runner, the artifact directories are not writable for the process (mounted read-only, PROJ-14 AC-20); in the CLI the process gets no path into them (AC-6), and its file access is not restricted beyond PROJ-11.
- [ ] AC-9: Given creating a copy fails (for example the job volume is full), then the record is replaced as `CHECK_FAILED` (PROJ-6) and the process is not started.

**Runner and results**
- [ ] AC-10: Given `ofe serve` with the check runner, then the runner resolves and copies the artifacts from the same artifact directories, mounted read-only (PROJ-14 AC-20); the `run` message carries no artifact contents; a job gives the same records in the runner and in the CLI.
- [ ] AC-11: Given a v2 response, then it goes through exactly the same validation and failure mapping as a v1 response (PROJ-6, PROJ-11): same limitation codes, same evidence rules, same 1 MiB response limit.

**Proof and parity**
- [ ] AC-12: Given a test-only v2 external check (Python standard library only) that declares artifact pointers, including one with `*`, reads every listed copy and reports in `details` which artifacts it saw and the SHA-256 it computed for each, when it runs through the real launcher in the CLI and in the runner, then: an available artifact is listed with a path whose bytes have the expected digest; a missing artifact, one with other bytes in the artifact directory and one above 16 MiB are each listed as not available; two references under `*` are both listed.
- [ ] AC-13: Given the same parameters and artifact directories, then a Java test check (through `CheckContext.artifact`) and the v2 test check find exactly the same artifacts available and not available.

**Listing and documentation**
- [ ] AC-14: Given `ofe checks list` (and `--json`), then each external check additionally shows its protocol version and, for v2, its artifact pointers.
- [ ] AC-15: Given `docs/operations.md`, `docs/design-system.md`, the README and the CHANGELOG, then they describe protocol v2 (declaration, request, copies, limits, `ofe check-protocol --version 2`) and that v1 stays supported; the CHANGELOG lists v2 under "Added".

## Edge Cases
- EC-1: A declared pointer matches nothing in a statement (an optional parameter is absent) → no entry for it; with no match at all, `artifacts` is an empty array (AC-7).
- EC-2: A value at a declared pointer is not an `ArtifactRef` (a string, another object) → it is not resolved and not listed; the check still sees the raw `parameters` and decides itself.
- EC-3: A `*` segment meets a value that is not an array → it matches nothing.
- EC-4: No artifact directory is configured → every matched `ArtifactRef` is listed as not available.
- EC-5: An artifact exactly at off-core's limit (16 MiB) is available; one byte more is not.
- EC-6: Many statements in one job use the same artifact → each statement's process gets its own copy in its own private directory.
- EC-7: The process deletes or renames its copy → only its own private directory is affected; nothing outside changes.
- EC-8: On Windows and macOS, the copies and the time limit work as on Linux; the other process limits apply only on Linux, as in PROJ-11.

## Technical Requirements (optional)
- The launcher, the declaration reader and the request writer are extended, not duplicated: one launcher serves v1 and v2 (PROJ-11).
- The v2 schema is a new pinned artifact next to v1; v1 bytes and its `ArtifactRef` stay unchanged.

## Open Questions
- [ ] _none_

## Product Decisions
- Declared pointers (2026-12-08): the declaration names, as JSON Pointers with `*` for array elements, where artifact references sit in `parameters`; the OFE resolves exactly those before the process starts, so the protocol stays one request, one response. Asking for artifacts at runtime was rejected because it needs a two-way protocol with its own deadlock and size rules; resolving every value that looks like an `ArtifactRef` was already rejected in PROJ-6.
- Read-only copies in the private directory (2026-12-08), never paths into the artifact directories and never contents in the request: the same rule Java checks have (PROJ-6 AC-24), and requests stay small.
- "Not available" without a reason (2026-12-08), exactly as Java checks see it, so that the same artifact directories give the same view in both languages.
- v1 stays the default of `ofe check-protocol` and stays supported unchanged (2026-12-08): existing checks and scripts that pin the v1 `ArtifactRef` keep working; v2 is opt-in per declaration.
- A test-only v2 check proves the protocol (2026-12-08); a shipped v2 reference check was rejected because it would need a JSON Schema library beyond Python's standard library and a second reference check to maintain; a real example can come from the INSPIRE-TN repository later.
- Pre-check clarifications (2026-12-08): a v2 response carries the v2 id like declaration and request, and a wrong id is handled as in v1 (AC-11); the artifact directories are unwritable for external checks only in the runner (read-only mount), while in the CLI they run as the operator's user without a file system sandbox (PROJ-11), so the spec promises only that the process gets no path into them there.
