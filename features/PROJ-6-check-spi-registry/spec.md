# PROJ-6: Check SPI, Definition Registry and In-Process Plug-ins

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- None among the product features (runs in parallel with PROJ-4 and PROJ-5). Uses off-core 0.1.0: `ArtifactRef`, `AssertionDefinition`, `JsonObject`, `TypedValue`, EARL outcomes, `ExecutionStatus`, `Validation`/`Violation`, `Records`/`RecordDraft`, `EvidenceItems`, `SupportedDefinitions`/`RecordCheck`, `DefinitionPlugin`, the local resolvers.
- Used by PROJ-7 (orders, reports), PROJ-9 (first checks), PROJ-11 (external checks), PROJ-14 (runner).

## User Stories
- As a check author I want a small, stable Java SPI so that I can implement a definition without knowing how reports are built or signed.
- As an assessment provider I want to add third-party Java checks by dropping JARs into a plug-in directory so that I can extend the OFE without rebuilding it.
- As a report consumer I want a crashing, hanging or misbehaving check to produce an inconclusive record, never `earl:failed` and never invalid output, so that reports stay trustworthy (OFF 0.3 §6.3).
- As an operator I want to see which checks and definitions are registered so that I know what the OFE can assess.
- As the OFE (PROJ-7, PROJ-14) I want one execution API that turns statements into validated record drafts so that the CLI, the HTTP service and the runner execute checks the same way.

## Out of Scope
- Parsing orders and profiles, building the report body, signing (PROJ-7)
- Evidence items in the report and evidence storage (PROJ-8); here only the accepted evidence files per statement
- The first real checks (PROJ-9), external check programs and their protocol (PROJ-11), the runner process (PROJ-14)
- Downloading definitions or plug-ins; any network access
- Isolating Java plug-ins from each other or from the engine inside the JVM (the runner provides process isolation)
- Fuzzy matching of definitions (newer version, similar name)

## Acceptance Criteria

**Check SPI (`off-engine-spi`)**
- [ ] AC-1: Given the SPI, then a check declares its own id (an absolute URI, which reports use as the tool id in `assessment.tools`, OFF 0.3 §6.2) and version and a non-empty set of exact definition `ArtifactRef`s (id and digest) it implements, and its execution method receives a read-only context with: the snapshot root (file or directory), for directories the list of files it may read (relative paths, supplied by the caller), the statement's validated `parameters`, the definition document, an optional check configuration (JSON object), an empty output directory for evidence files, and a deadline.
- [ ] AC-2: Given the SPI, then a check returns only a result: for a test an EARL outcome (`passed`, `failed`, `cantTell`, `inapplicable`, `untested`) with an optional reason; for a measurement an `executionStatus` with a typed value only for `completed`; plus optional `details` (JSON object), evidence files (relative path in the output directory, media type, role from §6.4) and `limitations` (strings). It cannot set the record `id`, `definition`, `parameters` or `assertedBy`.
- [ ] AC-3: Given the SPI types, then they reuse off-core's model types (`ArtifactRef`, `AssertionDefinition`, `JsonObject`, `TypedValue`, outcome and execution status enums) instead of defining parallel ones, and a check may additionally supply an off-core `DefinitionPlugin` for definition-specific consistency rules; the registry keeps it with the check, and PROJ-7 runs it on the final report (PROJ-6 does not, because it needs report data).

**Registry**
- [ ] AC-4: Given the built-in checks of `off-engine-checks` and a configured plug-in directory with JARs, when the engine starts, then the registry contains every built-in check and every check found in the plug-in JARs through `ServiceLoader`; no other source of code is used.
- [ ] AC-5: Given a registered check, then the registry holds the definition document of every `ArtifactRef` it declares, resolved locally and verified against the digest; a check whose definition bytes are missing or do not match the digest is refused at startup with code `DEFINITION_DIGEST_MISMATCH` or `DEFINITION_NOT_FOUND`, naming check and definition.
- [ ] AC-6: Given two checks that declare the same `ArtifactRef`, when the engine starts, then startup fails with code `DUPLICATE_CHECK` naming both checks and their sources; no check is chosen silently.
- [ ] AC-7: Given a statement, then it is matched to a check only by an exact `ArtifactRef` (id and digest); a statement whose definition has the same id but another digest, or a similar name, is treated as having no check.
- [ ] AC-8: Given the same set of checks, versions and definitions, then the registry digest is identical across restarts and platforms, and it changes when any check, version or definition ref changes.
- [ ] AC-9: Given `ofe checks list` (and `--json`), then it shows every registered check with id, version, implemented definitions (id and digest) and source (built-in or plug-in JAR file name), plus the registry digest.

**Execution API**
- [ ] AC-10: Given a snapshot and a list of statements (local record id, definition `ArtifactRef`, `parameters`, optional check configuration), when the execution API runs, then it returns exactly one validated record draft per statement, in the order of the statements, plus the accepted evidence files per statement.
- [ ] AC-11: Given a statement whose `parameters` violate the definition's `parameterSchema`, or two statements with the same local record id, when the execution API is called, then it returns violations (with the statement index and JSON Pointer) and runs no check at all.
- [ ] AC-12: Given a check that returns a valid result, then the record draft carries the statement's id, definition and parameters, and the check's outcome or status, value, details, evidence references and limitations, and it passes off-core's generic record checks for that definition (kind, `parameterSchema`, value type, unit, range, required details); the check's own `DefinitionPlugin` is not run here, but in PROJ-7 with the final report context.
- [ ] AC-13: Given a parallelism limit (configured; default the number of CPU cores, minimum 1), when an order with more statements than the limit runs, then at most that many checks run at the same time, and the records are identical to a run with limit 1.
- [ ] AC-14: Given several statements, then each gets its own empty output directory; a check sees neither the output of other statements nor anything outside its own directory as an output location.

**Failures and missing checks**
- [ ] AC-15: Given a check that throws or returns no result, then the record is `earl:cantTell` with reason `EXECUTION_ERROR` (test) or `executionStatus: error` without value (measurement), with the limitation code `CHECK_FAILED`.
- [ ] AC-16: Given a check that exceeds the per-statement deadline (configured, default 10 minutes), then the record is written as in AC-15 with the limitation code `CHECK_TIMEOUT`, the job continues with the other statements, and the check's late result is ignored.
- [ ] AC-17: Given a check that returns a result of the wrong kind, or a result that fails off-core's generic record checks (value type, unit, range, required details), then the record is written as in AC-15 with the limitation code `CHECK_OUTPUT_INVALID` and the violation code; none of the check's value, details, evidence or limitations are kept.
- [ ] AC-18: Given a check that references an evidence file that is missing, lies outside its output directory (including via `..` or a symbolic link), or has an invalid role or media type, then the record is written as in AC-17.
- [ ] AC-19: Given a statement whose definition has no registered check, then the record is `earl:untested` (test) or `executionStatus: notExecuted` (measurement) with the limitation code `NO_CHECK`, and the statement is never dropped.
- [ ] AC-20: Given any replaced record (AC-15 to AC-19), then no `earl:failed` is ever produced, the limitation text contains only the code and a fixed short English text, and neither exception messages nor check output appear in the record; the engine log records the cause (exception class, violation codes) without record contents.
- [ ] AC-21: Given one failing statement in an order, then all other statements still run and produce their records.
- [ ] AC-22: Given the test checks shipped in test scope (crashing, hanging, invalid-output, evidence-outside-directory, wrong-kind), then every row of AC-15 to AC-19 is covered by a test, and none of these checks is part of the shipped registry.
- [ ] AC-23: Given a check whose id is not an absolute URI (built-in, plug-in JAR or external check), when the engine starts, then startup fails with code `INVALID_CHECK` naming the check and its source; the SPI Javadoc's examples use absolute URIs (e.g. `https://example.org/checks/topology`).
- [ ] AC-24: Given a check that names an artifact in its parameters (e.g. a pinned schema), when it asks its context for that artifact by exact `ArtifactRef`, then it gets the verified bytes read-only (bytes or a read-only stream, never a path into the artifact directories), resolved only from the configured `artifactDirectories` with off-core's local resolvers and off-core's per-artifact size limit; a missing artifact, a digest mismatch or an oversized artifact gives "not available", never other bytes, and nothing is downloaded.

## Edge Cases
- EC-1: A Java check ignores the deadline → its thread is abandoned, the record is written as `CHECK_TIMEOUT`, the job finishes; the abandoned thread is not waited for. Process isolation is the runner's job (PROJ-14).
- EC-2: A check throws an `OutOfMemoryError` or `StackOverflowError` → treated as `CHECK_FAILED` for that statement where the JVM can continue; other statements still run.
- EC-3: A check returns `earl:failed` together with an execution problem it reports itself → kept as `failed` only if the result is valid; the engine never turns a valid result into another outcome.
- EC-4: A plug-in JAR cannot be read or its `ServiceLoader` entry fails to load → startup fails with code `PLUGIN_LOAD_FAILED` naming the JAR; the engine never starts with a partial plug-in set.
- EC-5: The plug-in directory is configured but empty or missing → empty: only built-in checks; missing: startup fails with a clear message.
- EC-6: The same check is listed twice in one JAR → `DUPLICATE_CHECK`.
- EC-7: A statement list is empty → the execution API returns an empty list without running anything.
- EC-8: A check writes evidence files it does not reference → they are discarded at the end of the statement.

## Technical Requirements (optional)
- SPI in `off-engine-spi`; registry and execution API in `off-engine-core`; all codes of our own (`DEFINITION_DIGEST_MISMATCH`, `DEFINITION_NOT_FOUND`, `DUPLICATE_CHECK`, `INVALID_CHECK`, `PLUGIN_LOAD_FAILED`, `CHECK_FAILED`, `CHECK_TIMEOUT`, `CHECK_OUTPUT_INVALID`, `NO_CHECK`) in one documented enum.
- Javadoc of the SPI states every rule of AC-1 to AC-3 and the failure mapping, so that a plug-in author can work from the Javadoc alone.
- No network, no clock (the deadline is passed in), no global mutable state in the SPI and the registry.

## Open Questions
- [ ] _none_

## Product Decisions
- Revision after the factory's question in #44 (2026-12-05): checks get read-only, digest-verified access to artifacts named in their parameters (AC-24), served from the configured artifact directories. Alternatives rejected: per-check directory settings in the check configuration (every check reinvents resolution, operators keep a second list) and the engine resolving every parameter that looks like an `ArtifactRef` (it would act on references it doesn't understand).
- Revision after the factory's question in #35 (2026-12-05): check ids must be absolute URIs (AC-1, AC-23), because reports list checks as tools and OFF 0.3 §6.2 requires tool ids to be absolute URIs. Wrapping other ids (`urn:x-ofe-check:…`) or mapping them into the OFF namespace was rejected: identifiers should be chosen by the check's author and must not suggest that OFF endorses third-party checks.
- The OFE has its own check SPI that produces results; off-core's `DefinitionPlugin` stays the validation SPI and can be supplied by a check in addition (2026-12-05).
- Revision after the factory's question in #28 (2026-12-05): off-core 0.1.0 runs a `DefinitionPlugin` only through `SupportedDefinitions.checkRecord(record, ReportContext)`, which needs the report's subject, assessment and evidence items; the execution API has none of them. PROJ-6 therefore runs only the generic record checks and the evidence file rules; the plug-in check runs once in PROJ-7 on the final report, with the same `CHECK_OUTPUT_INVALID` replacement (option B). Provisional report data (option A) was rejected: a plug-in should judge real data, and PROJ-7 would have to repeat the check anyway.
- Reuse off-core's model types in the SPI; `off-engine-spi` therefore depends on off-core, which plug-in authors need anyway (2026-12-05).
- A check returns only the assessment result; the OFE builds the record, so a check can never make a record about another definition or parameters (2026-12-05).
- Plug-ins come only from built-in modules and a configured JAR directory via `ServiceLoader`; definitions are matched by exact `ArtifactRef`; conflicts fail startup (2026-12-05).
- Every failing, hanging, invalid or missing check becomes an inconclusive record (`cantTell`/`EXECUTION_ERROR`, `error`, `untested`, `notExecuted`) with a fixed limitation code; check output of a failed check is dropped entirely; never `earl:failed` (2026-12-05).
- Invalid parameters or duplicate record ids reject the whole call before any check runs: a broken order is an input error (2026-12-05).
- Statements run in parallel up to a configured limit; records come back in statement order and never depend on the degree of parallelism (2026-12-05).
- For directory snapshots the caller supplies the file list, so that PROJ-6 does not depend on the manifest reader of PROJ-4 and both can be built in parallel (2026-12-05).
