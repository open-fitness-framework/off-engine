# Design: PROJ-6 Check SPI, Definition Registry and In-Process Plug-ins

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-spi (small and stable, for check authors; depends only on off-core and JSpecify)
+-- Check                 what a check author implements: id, version, the exact definitions (ArtifactRefs),
|                         the bytes of each definition document, optionally an off-core DefinitionPlugin
|                         per definition, and execute(context) → result
+-- CheckContext          read-only input of one execution: snapshot root, file list, validated parameters,
|                         definition (ref + parsed document), optional check configuration, empty output
|                         directory, deadline
+-- CheckResult           the only thing a check returns
|   +-- Test              EARL outcome (+ optional reason)
|   +-- Measurement       execution status (+ typed value only for completed)
|   (both: optional details, evidence files, limitations)
+-- EvidenceFile          relative path in the output directory, media type, role (§6.4)

off-engine-core (engine, knows neither HTTP nor CLI)
+-- OfeCode               gets the new codes: DEFINITION_DIGEST_MISMATCH, DEFINITION_NOT_FOUND,
|                         DEFINITION_INVALID, INVALID_CHECK, DUPLICATE_CHECK, PLUGIN_LOAD_FAILED,
|                         CHECK_FAILED, CHECK_TIMEOUT, CHECK_OUTPUT_INVALID, NO_CHECK
+-- registry
|   +-- CheckRegistry     loads built-in checks + plug-in JARs once, verifies everything, refuses on any
|   |                     problem; lookup by exact ArtifactRef; registry digest; the supported definitions
|   +-- RegisteredCheck   one check with id, version, source and its verified definitions
|   +-- CheckSource       "built-in" or "plug-in <jar file name>"
|   +-- internal: plug-in JAR loader (one class loader per JAR, ServiceLoader), definition reader
+-- execution
|   +-- CheckExecutor     the execution API: statements in → one validated record per statement out
|   +-- CheckStatement    local record id, kind, definition ArtifactRef, parameters, optional configuration
|   +-- CheckSnapshot     snapshot root + file list supplied by the caller
|   +-- ExecutionSettings parallelism limit (default: CPU cores, minimum 1) and per-statement timeout
|   |                     (default 10 minutes)
|   +-- StatementResult   the record + its accepted evidence files
|   +-- AcceptedEvidence  engine-assigned local evidence id, relative path, file, media type, role
|   +-- internal: result validation, evidence file checks, replacement records, supervisor/worker threads
+-- config                three new settings: pluginDirectory, checkParallelism, checkTimeout

off-engine-cli
+-- ofe checks list [--json]   every check (id, version, definitions, source) + registry digest
+-- ofe serve                  loads the registry before the service starts; any registry problem stops it
```

## B) Data Model
**A statement** (input, one per requirement in PROJ-7): local record id, record kind, definition `ArtifactRef`, `parameters`, optional check configuration (JSON object). The kind is only used when the definition has no registered check (then there is no definition document to read the kind from); with a registered check the definition's kind always wins.

**A statement result** (output, in statement order): an off-core `AssertionRecord` that has passed record building and off-core's generic record checks, without `assertedBy` (PROJ-7 sets it), plus the accepted evidence files. Evidence references in the record are local evidence ids the engine assigns (`<recordId>-e1`, `<recordId>-e2`, …); each accepted file carries its id, so PROJ-8 can turn files into evidence items with exactly these ids. Relative paths cannot be used directly, because a local id may only contain letters, digits, `_` and `-`.

**Registry digest**: SHA-256 over the canonical JSON (JCS) of all checks sorted by id, each with id, version and its definition refs sorted by id and digest. The source (built-in or JAR name) is not part of it, so moving a JAR or renaming it does not change the digest; changing a check, its version or a definition ref does.

**Replacement records** (fixed texts, never check output):

| Case | test | measurement | limitation |
|---|---|---|---|
| throws / returns nothing (also `OutOfMemoryError`, `StackOverflowError`) | `earl:cantTell`, reason `EXECUTION_ERROR` | `error`, no value | `CHECK_FAILED: …` |
| deadline exceeded | same | same | `CHECK_TIMEOUT: …` |
| wrong kind, invalid record, generic check fails, invalid evidence file | same | same | `CHECK_OUTPUT_INVALID: … (<violation codes>)` |
| no registered check | `earl:untested` | `notExecuted` | `NO_CHECK: …` |

Stored in: nothing persistent. Each statement gets its own new, empty output directory below the work directory the caller passes in (PROJ-7 passes the per-job directory, which is deleted at the end of the job). Unreferenced files and all files of a replaced record are deleted at the end of the statement.

## C) Technical Decisions
- **The engine builds the record, the check only reports a result.** The record's id, definition and parameters come from the statement, so a check can never produce a record about something else (AC-2).
- **Generic checks through off-core.** The registry builds an off-core `SupportedDefinitions` set with "generic only" entries; every record is checked with it (kind, `parameterSchema`, value type, unit, range, required details). Because no plug-in is in that set, off-core's report context is never read; the engine passes one fixed placeholder context only to satisfy the method signature. A second set with the checks' `DefinitionPlugin`s is kept in the registry for PROJ-7, which runs it on the final report (option B in #28).
- **Parameter check before any execution.** Every statement is turned into a probe record and checked first: invalid record ids, duplicate ids and parameters that violate the `parameterSchema` give violations at `/<statement index>/…` and no check runs (AC-11).
- **One class loader per plug-in JAR.** Only providers whose class really comes from that JAR count, so the source of every check is known and nothing from the engine's own class path is loaded twice. The JAR's service file is also read directly, so a check listed twice gives `DUPLICATE_CHECK` instead of being silently ignored by `ServiceLoader`.
- **Collect, then refuse.** Like the configuration in PROJ-5, the registry gathers every problem (definition missing or wrong digest, duplicates, unreadable JARs) and refuses to start with the complete list; it never starts with a partial set.
- **Supervisor and worker threads.** A fixed pool of supervisors (the parallelism limit) takes the statements; each starts the check on its own daemon thread and waits until the deadline. On timeout the worker is interrupted and abandoned, the supervisor moves on, and a late result is ignored. A hanging check therefore never blocks the other statements, even with limit 1. Results are collected by statement index, so the order and content never depend on the parallelism (AC-13).
- **Deadline from the injected clock.** The executor computes `now + timeout` with the injected `Clock` and passes it to the check; neither the SPI nor the registry reads a clock.
- **Logs hold causes, records don't.** A replaced record carries only the code and a fixed English sentence. The log line (`check.failed`, `check.timeout`, `check.output_invalid`) names check, definition, statement index, exception class or violation codes, never messages or record contents.
- **Configuration**: `pluginDirectory` (`OFE_PLUGIN_DIR`, `--plugin-dir`), `checkParallelism` (`OFE_CHECK_PARALLELISM`, `--check-parallelism`) and `checkTimeout` (`OFE_CHECK_TIMEOUT`, `--check-timeout`, ISO 8601 duration) through the same loader as PROJ-5. A configured but missing plug-in directory stops startup (`PLUGIN_LOAD_FAILED`), an empty one means built-in checks only.

## D) Dependencies
- `off-engine-spi` gets `off-core` and JSpecify (decided in the spec); `off-engine-checks` gets `off-engine-spi`; `off-engine-core` and `off-engine-cli` get the modules they need. No new third-party packages.

## E) Backend Needed?
No server-side change beyond `serve` loading the registry at startup. Engine logic only; no database, no HTTP endpoint.

## F) Operations
- **New dependencies → health check:** none (the plug-in directory is checked once at startup, as `docs/operations.md` already states).
- **New state → `state`:** none (the plug-in directory is read-only and already listed in `docs/operations.md`; output directories live in the existing job directory).
- **New secrets (names only):** none.
- **Feature flag:** none (library feature, no user-facing switch).

## Decision Log
- **Statement carries a kind** | **Alternative:** read the kind only from the definition document | **Trade-off:** without a registered check there is no document, but AC-19 needs `untested` vs. `notExecuted`; PROJ-7 takes the kind from the requirement (2026-12-05)
- **Engine-assigned local evidence ids** | **Alternative:** relative paths as references (the assumption in the approval) | **Trade-off:** off-core refuses paths as local ids; ids derived from the record id are unique and valid, PROJ-8 keeps them (2026-12-05)
- **Placeholder report context for the generic checks** | **Alternative:** re-implement the generic checks | **Trade-off:** the context is never read because no plug-in is in the generic set; re-implementing schema validation would duplicate off-core (2026-12-05)
- **Extra codes `DEFINITION_INVALID` and `INVALID_CHECK`** | **Alternative:** fold them into `DEFINITION_NOT_FOUND` / `PLUGIN_LOAD_FAILED` | **Trade-off:** a definition with the right digest that is not a valid `AssertionDefinition`, and a check without id or definitions, are different problems an operator must be able to tell apart (2026-12-05)
- **Abandoned threads are not counted against the limit** | **Alternative:** keep the permit until the thread really ends | **Trade-off:** a check that ignores its deadline would otherwise block the whole job (EC-1); process isolation is the runner's job (PROJ-14) (2026-12-05)

## Implementation
- **SPI** (`off-engine-spi`): `Check`, `CheckContext` (record), `CheckResult` (sealed: `Test`, `Measurement`) and `EvidenceFile`; the package Javadoc states every rule of AC-1 to AC-3 and the failure mapping. The module depends only on off-core and JSpecify.
- **Registry** (`off-engine-core`, `registry`): `CheckRegistry.load(pluginDirectory)` uses `ServiceLoader` on the engine's class path for built-in checks and one `URLClassLoader` per plug-in JAR; definition bytes are read through off-core's `VerifiedResolution` (digest and 16 MiB limit) and checked with `SupportedDefinitions`. Codes were added to the existing `OfeCode` enum, so all codes of our own stay in one documented enum.
- **Execution API** (`execution`): `CheckExecutor.execute(snapshot, statements, workDirectory)` returns `Validation<List<StatementResult>>`; input violations carry pointers `/<statement index>/id` or `/<statement index>/parameters…`.
- **Configuration and CLI**: `pluginDirectory`, `checkParallelism`, `checkTimeout` in `ConfigKey` (file, `OFE_…`, options on every command, shown by `config show`); `ofe checks list [--json]`; `ofe serve` loads the registry and the execution settings before the service starts. `serve` now validates the issuer configuration only when an issuer setting is present, so a plug-in directory alone does not require an issuer.
- **Test fixtures**: `off-engine-core` publishes its test classes as a test JAR (test scope only) so that the CLI tests can build plug-in JARs. The misbehaving checks (crashing, silent, stack overflow, hanging, invalid output, evidence outside the directory, wrong kind) are only in test scope and in no service file.
- **Deviation from the plan:** none. `off-engine-checks` still has no checks (PROJ-9); it now depends on the SPI, and the CLI depends on it, so its future checks are found as built-in checks.
