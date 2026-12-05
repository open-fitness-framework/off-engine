# QA Report: PROJ-9 Schema Conformity and Attribute Completeness Checks (#44)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** branch `factory/44` (this report's commit)

## Result
**Production-ready:** Yes
- Acceptance criteria: 26 of 26 passed
- Edge cases: 7 of 7 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one Medium found during QA and fixed, see below)

## Acceptance Criteria
- ✅ AC-1: both documents parse strictly with off-core (`AssertionDefinition.read`); schema conformity is kind `test`, attribute completeness kind `measurement`, `decimal`, UNITLESS, range 0 to 1, required details `eligibleRecords` and `presentRecords`; the digests (`f83fa5af…` and `53b0215b…`) are pinned in `OfeDefinitions` and in `DefinitionsTest`; `ofe checks list` shows both checks with their definitions (`ChecksCommandTest`, also run by hand with the runnable JAR).
- ✅ AC-2: `interpretation` and `indeterminateCases` state every rule of AC-4 to AC-23 (format detection, CSV and GeoPackage reading, every limitation code, missing values, truncation with the 0.987 and 0.666666666666 examples, the plug-in rules, schema resolution and rules, `format` annotation-only, unknown keywords ignored, value mapping, outcomes, the log); `DefinitionsTest.theDocumentsStateEveryRule` asserts each rule's wording.
- ✅ AC-3: `TestConfiguration` (test sources and the module's test JAR) builds both checks with off-core's Appendix A fixture definitions (byte-identical copies, digests `d45f9d55…` and `9e2efca9…`); the shipped registry (`CheckRegistry.builtInChecks()`) does not declare them (`DefinitionsTest`); the fixtures run through the engine (`EngineIntegrationTest.theTestConfigurationRunsTheAppendixADefinitions`).
- ✅ AC-4: a CSV named `.gpkg` is read as CSV, a GeoPackage named `.csv` as GeoPackage; BOM, quoted commas and line breaks, CRLF work; `GPKG` and `GP10` application ids are recognised.
- ✅ AC-5: the single `features` or `attributes` table is the dataset (other `gpkg_contents` entries such as `tiles` are ignored); the connection is read-only, immutable, query-only, without extensions and attachments (`GeoPackageHardeningTest`).
- ✅ AC-6: a directory snapshot gives `earl:untested` / `notExecuted` with `UNSUPPORTED_SNAPSHOT`.
- ✅ AC-7: binary data, a plain SQLite file without GeoPackage id and truncated UTF-8 give `UNSUPPORTED_FORMAT`, untested / notExecuted.
- ✅ AC-8: no features/attributes table, two tables, or no `gpkg_contents` give `AMBIGUOUS_DATASET`.
- ✅ AC-9: duplicate headers, wrong field counts (also after valid rows), unclosed quotes, an empty file, a corrupt database and a dataset entry that is missing or a view give `earl:cantTell`/`EXECUTION_ERROR` or `executionStatus: error` with `UNREADABLE_DATASET`; never `earl:failed`.
- ✅ AC-10: `LargeDatasetTest` runs each check on 1,000,000 CSV records and 1,000,000 GeoPackage rows in a separate JVM with `-Xmx256m`; all four runs complete (about 10 s in total).
- ✅ AC-11: the attribute is matched exactly and case-sensitively (`Height` ≠ `height`, `Height ` ≠ `Height`); a missing column gives `executionStatus: error` with `ATTRIBUTE_NOT_FOUND` and no value.
- ✅ AC-12: `0`, `false`, `" "`, `NULL`, `NA` and binary values are present; an empty field, `""`, SQL `NULL` and an empty TEXT value are missing.
- ✅ AC-13: value truncated to 12 decimals without trailing zeros (`1`, `0`, `0.25`, `0.999999999999`), UNITLESS decimal, counts as integer strings, duplicates counted.
- ✅ AC-14: 987 of 1000 → `0.987` with `"1000"` / `"987"`; 2 of 3 → `0.666666666666` (CSV, GeoPackage and through `ofe assess`).
- ✅ AC-15: a header-only CSV and an empty table give `inconclusive` without value.
- ✅ AC-16: the plug-in rejects a value that differs from the truncated ratio, counts that are not non-negative integer strings (number, `-3`, `03`, `1.0`), `presentRecords > eligibleRecords` and a completed record with 0 eligible records, each with `INVALID_VALUE`; through the engine, off-core excludes such a record (`CHECK_OUTPUT_INVALID … (INVALID_VALUE)`, `EngineIntegrationTest`).
- ✅ AC-17: a completeness run leaves its output directory empty and references no evidence.
- ✅ AC-18: the schema is read only through the context's artifact access, i.e. the configured artifact directories with digest verification (PROJ-6 AC-24, `ArtifactAccessTest`: verified copy, exact id for index directories, missing, mismatch, oversized, no directories); a missing schema and a file with other bytes under the digest give `earl:cantTell`/`EXECUTION_ERROR` with `SCHEMA_NOT_AVAILABLE`; a `$schema` column in the data is validated as data, never used as schema.
- ✅ AC-19: YAML, duplicate members, a meta-schema violation, an unresolved local `$ref`, an array and a string give `SCHEMA_INVALID`; references to another document (absolute, relative to `$id`, the meta-schema, `file:`, `classpath:`) give `INCONCLUSIVE` with `SCHEMA_REF_UNRESOLVED`; a draft-07 `$schema`, a required `format-assertion` vocabulary and a regular expression Java cannot compile give `INCONCLUSIVE` with `SCHEMA_UNSUPPORTED`. `format` and unknown keywords never fail a record; boolean schemas work.
- ✅ AC-20: GeoPackage values keep the SQLite storage class (INTEGER → integer, REAL → number, TEXT → string, after SQLite's column affinity), `NULL` absent, geometry and binary values left out.
- ✅ AC-21: CSV values are strings, converted only where `properties.<column>.type` declares integer/number/boolean; large integers and decimals keep their exact value (`9007199254740993`, `multipleOf 0.01`); text that does not convert is a `type` error of that record.
- ✅ AC-22: all valid → `earl:passed`, one invalid → `earl:failed`, no records → `earl:inapplicable` (without evidence).
- ✅ AC-23: one JSON log (`application/json`, role `log`) with `records`, `invalidRecords`, `errorCount`, `truncated` and per error `record`, `pointer`, `keyword`; a test with known values (names, e-mail, numbers, a street) asserts that none of them appears; checked byte for byte through the engine.
- ✅ AC-24: forbidden-apis runs on `off-engine-checks` in every build; `ForbiddenApisTest` shows the same rules reject a socket, `HttpClient`, `URL.openConnection`, `ProcessBuilder` and `Runtime.exec`, and that the checks' classes pass.
- ✅ AC-25: a view or a generated column that calls `load_extension` makes the dataset `UNREADABLE_DATASET` (SQLite refuses it as unsafe), triggers and unrelated views never run, `ATTACH` fails (limit 0) and creates no file, writes fail; paths with `?`, `#`, `%`, `&` are not read as URI parameters.
- ✅ AC-26: the check ids `…/ofe/checks/schema-conformity` and `…/ofe/checks/attribute-completeness` with the engine version appear in `ofe checks list` and in `assessment.tools` (`EngineIntegrationTest`, and by hand with `ofe assess`).

## Edge Cases
- ✅ EC-1: duplicate CSV header names → `UNREADABLE_DATASET`.
- ✅ EC-2: more or fewer fields than the header → `UNREADABLE_DATASET`, including an empty line in a file with several columns (an empty line is a row with one empty field, RFC 4180).
- ✅ EC-3: `1e3` converts; `01` and `+5` stay strings and fail `type`.
- ✅ EC-4: REAL infinity (`1e999`, `-1e999`) → `type` error of that record, no crash (SQLite stores NaN as NULL, so infinity is the case that occurs).
- ✅ EC-5: 1,200 errors → 1,000 listed in record order, `errorCount` 1200, `truncated` true.
- ✅ EC-6: the geometry column counts like any other column (`NULL` missing), not parsed (also a text value in it).
- ✅ EC-7: a JSON document is read as CSV: `{` becomes the header, the next line is malformed → `UNREADABLE_DATASET`; a JSON array with one value per line becomes a one-column CSV.

## Bugs
- Found and fixed during QA (Medium): a binary value in a GeoPackage column that is not declared `BLOB` was read into memory before being left out, so one very large blob could exhaust a small heap. SQLite now replaces such values by an empty blob inside the query; tests insert a 1 MB blob into a `TEXT` column.

- Found in acceptance round 1 and fixed (F-1, High): empty CSV lines were skipped instead of read per RFC 4180, so a one-column CSV with an empty record overstated completeness (`h\n1\n\n2\n` gave `1` instead of `0.666666666666`) and an empty line in a multi-column CSV was not `UNREADABLE_DATASET`. Empty lines are now rows with one empty field; only the final line break of the file starts no new row; an empty first line is no header row. Both definitions' `interpretation` states this rule, so their bytes and pinned digests changed (they are not published yet). New tests in `AttributeCompletenessCheckTest` and `SchemaConformityCheckTest` cover both cases (LF, CRLF, a blank last line).

## Security
- No network or process APIs in the checks (forbidden-apis, all of `java.net`); networknt's schema loader has remote fetching off and blocks every external load, so no schema is ever fetched or read from disk or the class path.
- GeoPackages: read-only, immutable, `query_only`, `trusted_schema` off, extensions never enabled (enabling them is a forbidden API), no attachments; crafted SQL in views or generated columns is refused.
- No attribute values in evidence, limitations or exceptions: the log holds positions, pointers (column names) and keywords only; limitation lines are fixed texts; reader exceptions carry fixed messages without paths or values. The checks write no log lines.
- Residual risk (Low, by design): a schema `pattern` with catastrophic backtracking can run until the statement deadline; the engine then abandons the check (`CHECK_TIMEOUT`), and process isolation is the runner's job (PROJ-14).

## Automated Tests
- Unit/integration (`off-engine-checks`, 75 tests): `AttributeCompletenessCheckTest`, `SchemaConformityCheckTest`, `CompletenessPluginTest`, `DefinitionsTest`, `EngineIntegrationTest`, `GeoPackageHardeningTest`, `ForbiddenApisTest`, `LargeDatasetTest`; coverage 92.4 % lines, 85.8 % branches (gates 90 % / 85 %).
- `off-engine-core`: `ArtifactAccessTest`; `off-engine-spi`: `CheckResultTest` (context with artifacts); `off-engine-cli`: `ChecksCommandTest` (built-in checks).
- `./mvnw -B verify` green for all modules (format, Error Prone + NullAway, forbidden-apis, tests, coverage, javadoc). No HTTP changes, so no E2E change.

## Screenshots
None: the feature has no UI. Checked by hand with the runnable JAR: `ofe checks list` and `ofe assess` with a CSV snapshot, a content-addressed artifact directory and both statements (schema conformity `earl:failed` with the log `{"errorCount":1,"errors":[{"keyword":"type","pointer":"/height","record":3}],…}`, completeness `0.666666666666`).
