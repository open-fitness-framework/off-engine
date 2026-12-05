# QA Report: PROJ-6 Check SPI, Definition Registry and In-Process Plug-ins (#28)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `292f34e` (code state; this report is committed on top)

## Result
**Production-ready:** Yes
- Acceptance criteria: 22 of 22 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `Check` declares `id()`, `version()` and a non-empty set of exact `ArtifactRef`s; `execute` receives a `CheckContext` record with snapshot root, file list (copied, unmodifiable), validated parameters, definition ref and document, optional configuration, an empty output directory and the deadline (`checkGetsAReadOnlyCompleteContext`: deadline = fixed clock + 3 minutes).
- ✅ AC-2: `CheckResult.Test` (outcome + optional reason) and `CheckResult.Measurement` (status + value) with details, evidence files and limitations; neither has id, definition, parameters or assertedBy. The records carry the statement's id, definition and parameters and no `assertedBy`.
- ✅ AC-3: The SPI uses off-core's `ArtifactRef`, `AssertionDefinition`, `JsonObject`, `TypedValue`, `Outcome`, `ResultReason`, `ExecutionStatus`, `EvidenceRole`. `Check.definitionPlugin` supplies an optional `DefinitionPlugin`; the registry keeps it in `definitionsWithPlugins()` and the execution API never runs it (it uses the "generic only" set). A plug-in for another definition is refused (`INVALID_CHECK`).
- ✅ AC-4: Built-in checks via `ServiceLoader` on the engine's class path plus checks from plug-in JARs (JARs compiled at test time, so their classes exist only in the JAR); source reported as `built-in` or `plug-in <jar>`. Verified manually with the runnable `ofe.jar` and a hand-built plug-in JAR.
- ✅ AC-5: Wrong bytes → `DEFINITION_DIGEST_MISMATCH`, missing document or a throwing `openDefinition` → `DEFINITION_NOT_FOUND`, each naming check and definition. Bytes with the right digest that are not a valid definition (or whose id differs from the ref) → `DEFINITION_INVALID`.
- ✅ AC-6: Two checks for the same ref (built-in/built-in and built-in/plug-in) → `DUPLICATE_CHECK` naming both checks with their sources; nothing is chosen.
- ✅ AC-7: Same id with another digest and an unknown id find no check; such statements become `NO_CHECK` records.
- ✅ AC-8: Same set in another order → same digest; a changed version, id or definition ref, or a removed check → another digest; the source is not part of the digest; the empty registry has the fixed digest `eb974a7f…faf1` (= SHA-256 of `{"checks":[]}`), and two `checks list --json` runs give identical output.
- ✅ AC-9: `ofe checks list` and `--json` print id, version, definitions (id and digest), source (and JAR name) and the registry digest; plug-in directory via `--plugin-dir` or `OFE_PLUGIN_DIR`.
- ✅ AC-10: One record per statement in statement order, with the accepted evidence files (`<recordId>-e1` ids, relative path, real file, media type, role).
- ✅ AC-11: Parameters violating the `parameterSchema` → `SCHEMA_VIOLATION` at `/1/parameters…`; duplicate id → `DUPLICATE_LOCAL_ID` at `/1/id`; invalid id → `INVALID_LOCAL_ID`; no check ran and no output directory was created.
- ✅ AC-12: Valid test and measurement results become records that pass off-core's generic record checks (checked again in the test).
- ✅ AC-13: 11 statements (slow checks, crashes, a statement without check) with limit 3 never ran more than 3 checks at once, limit 1 never more than 1, and both runs give equal records.
- ✅ AC-14: Each statement gets its own new, empty directory `statement-<i>`; directories are distinct and not nested.
- ✅ AC-15: Throwing check and `null` result → `earl:cantTell` / `EXECUTION_ERROR` (test) or `error` without value (measurement), limitation `CHECK_FAILED: …`.
- ✅ AC-16: A check that ignores interrupts with timeout 300 ms and limit 1 → `CHECK_TIMEOUT`; the next statement still passes; the call returns in well under the 10 s bound; the late result is ignored.
- ✅ AC-17: Out-of-range value without required detail → `CHECK_OUTPUT_INVALID … (MISSING_REQUIRED_DETAIL, OUT_OF_RANGE)`; wrong kind → `KIND_MISMATCH`; reason with `passed` → `INVALID_VALUE`; value without `completed` → `RECORD_FORM_MISMATCH`; wrong unit → `UNIT_MISMATCH`; wrong type → `VALUE_TYPE_MISMATCH`. Value, details, evidence and the check's limitations are dropped; its files are deleted.
- ✅ AC-18: Missing file (`NOT_FOUND`), absolute path, `..`, symbolic link to a file outside, directory (`INVALID_PATH`), invalid or missing media type (`INVALID_MEDIA_TYPE`), no role (`INVALID_ENUM_VALUE`), the same file twice (`DUPLICATE_ENTRY`) → replaced as in AC-17; the outside file is untouched.
- ✅ AC-19: No registered check → `earl:untested` or `notExecuted` with `NO_CHECK`; the statement is kept in place.
- ✅ AC-20: Every replaced record is checked: never `earl:failed`, only the fixed limitation line, no details, value or evidence; the crashing check's exception message does not appear in the record. The log lines (`check.failed`, `check.timeout`, `check.output_invalid`, `check.missing`) carry statement index, check id, definition id and exception class or violation codes only.
- ✅ AC-21: Crashing statements between passing ones; all others produce their records.
- ✅ AC-22: The misbehaving checks (crashing, silent, stack overflow, out of memory, hanging, invalid output, evidence outside, wrong kind) live in test scope; `CheckRegistry.builtInChecks()` is empty in the core module and the shipped `ofe checks list` shows 0 checks.

## Edge Cases
- ✅ EC-1: The hanging check's thread is interrupted and abandoned (daemon thread); the call does not wait for it.
- ✅ EC-2: `StackOverflowError` and `OutOfMemoryError` → `CHECK_FAILED`; the next statement passes.
- ✅ EC-3: A valid `earl:failed` with the check's own limitation is kept unchanged.
- ✅ EC-4: Unreadable JAR → `PLUGIN_LOAD_FAILED` naming the JAR; a service entry naming a missing class → `PLUGIN_LOAD_FAILED`; the registry is refused (no partial set).
- ✅ EC-5: Empty directory → only built-in checks; missing directory (or a plain file) → `PLUGIN_LOAD_FAILED`; `ofe serve` exits 2 before the service starts.
- ✅ EC-6: A check listed twice in one service file → `DUPLICATE_CHECK` (read from the JAR, because `ServiceLoader` ignores the repeat); two JARs with the same check → `DUPLICATE_CHECK` (manual run).
- ✅ EC-7: Empty statement list → empty result, no directory created.
- ✅ EC-8: Unreferenced files and folders in the output directory are deleted at the end of the statement; referenced files stay.

## Bugs
- none

## Security
- No findings. Plug-in code runs in the engine's JVM by design (process isolation is PROJ-14). Evidence paths are confined to the output directory, also through symbolic links and `..`; files are never followed outside it when cleaning up. Replaced records and logs contain no exception messages or check output. No network, no secrets, no key material.

## Automated Tests
- Unit: `CheckResultTest` (SPI, 5), `CheckRegistryTest` (24), `CheckExecutorTest` (23), `ChecksCommandTest` (CLI, 7); full `./mvnw -B verify` green (format, Error Prone + NullAway, javadoc, coverage). Coverage of `off-engine-core`: 94.5 % lines, 89.4 % branches (new packages 92.1 % / 89.3 %); `off-engine-spi`: 100 % lines.
- E2E: not applicable (no HTTP change).

## Screenshots
- none (no UI; CLI output is quoted above and in the PR)
