# PROJ-9: Schema Conformity and Attribute Completeness Checks

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-6 (Check SPI, registry), PROJ-8 (evidence files)
- PROJ-7 for the end-to-end use in reports (tested in PROJ-10)
- Uses off-core 0.1.0: JSON Schema validation (networknt 2020-12, remote `$ref` off), `DefinitionPlugin`, typed decimal values; off-core's Appendix A fixture definitions for the test configuration.

## User Stories
- As a data publisher I want to show that every record of my CSV or GeoPackage file conforms to a pinned JSON Schema so that consumers can rely on its structure (OFF 0.3 §7.2).
- As a data publisher I want the completeness of an attribute measured with exact, documented rules so that profiles with different thresholds can reuse the same measurement (§7.3).
- As a profile publisher I want concrete, published definitions with stable ids and digests so that my profiles can pin them.
- As a data protection officer I want the checks' evidence to contain no attribute values so that reports do not spread personal data (§13).
- As a maintainer I want both checks to be unable to reach the network or start processes so that crafted data cannot make them leak or fetch anything.

## Out of Scope
- Directory (`manifest`) snapshots, choosing a table or file inside a snapshot, filters on records (scope and coverage, E1)
- Geometry parsing and geometry rules; `BLOB` columns
- Schema languages other than JSON Schema 2020-12 in JSON (CSVW, Frictionless Table Schema, XSD, YAML serialisation): later definitions and checks
- Placeholder conventions for missing values (`NA`, `-9999`, …)
- Publishing the definitions to the OFC (PROJ-17); the external Python check (PROJ-11)
- The end-to-end success criteria with off-core's evaluator (PROJ-10)

## Acceptance Criteria

**Definitions**
- [ ] AC-1: Given the engine, then it ships two `AssertionDefinition` documents (§7.1) with ids `https://open-fitness-framework.org/defs/schema-conformity/1.0` (kind `test`) and `https://open-fitness-framework.org/defs/attribute-completeness/1.0` (kind `measurement`, `valueType` `decimal`, unit `http://qudt.org/vocab/unit/UNITLESS`, range 0 to 1, `requiredDetails` `eligibleRecords` and `presentRecords`); both parse strictly with off-core, their digests are pinned by a test, and `ofe checks list` shows them.
- [ ] AC-2: Given the definitions, then their `interpretation` and `indeterminateCases` state every rule of AC-4 to AC-23, so that another implementer can build a compatible check from the documents alone.
- [ ] AC-3: Given the test configuration, then the same two checks additionally declare off-core's Appendix A fixture definitions (`https://defs.example.org/off/schema-conformity/1.0`, `…/attribute-completeness/1.0`, exact `ArtifactRef`s); the shipped registry never declares them.

**Input handling (both checks)**
- [ ] AC-4: Given a `content` snapshot, then the format is detected from the content: a SQLite file with the GeoPackage `application_id` is a GeoPackage; any other valid UTF-8 text is read as CSV (RFC 4180, comma, mandatory header row, optional BOM); the file extension does not decide.
- [ ] AC-5: Given a GeoPackage, then it is opened read-only, without extension loading and without `ATTACH`, and its single table with `data_type` `features` or `attributes` in `gpkg_contents` is the dataset; every row is a record.
- [ ] AC-6: Given a `manifest` snapshot, then the record is `earl:untested` / `notExecuted` with limitation `UNSUPPORTED_SNAPSHOT`.
- [ ] AC-7: Given a file that is neither a GeoPackage nor UTF-8 text, then the record is `earl:untested` / `notExecuted` with limitation `UNSUPPORTED_FORMAT`.
- [ ] AC-8: Given a GeoPackage with no or more than one features/attributes table, then the record is `earl:untested` / `notExecuted` with limitation `AMBIGUOUS_DATASET`.
- [ ] AC-9: Given a file that is detected as CSV or GeoPackage but cannot be read as one (malformed CSV, inconsistent column count, corrupt database), then the record is `earl:cantTell` with reason `EXECUTION_ERROR` / `executionStatus: error` with limitation `UNREADABLE_DATASET`; never `earl:failed`.
- [ ] AC-10: Given a file with 1,000,000 records, when either check runs with a 256 MB maximum heap, then it completes; records are streamed.

**Attribute completeness**
- [ ] AC-11: Given parameter `attribute`, then it names a CSV header or GeoPackage column, matched exactly and case-sensitively; a missing column gives `executionStatus: error` with limitation `ATTRIBUTE_NOT_FOUND`, never a value of 0.
- [ ] AC-12: Given records, then a value is missing if it is SQL `NULL`, an empty CSV field or an empty string; every other value is present, including `0`, `false`, whitespace-only text, `"NULL"` and `"NA"`.
- [ ] AC-13: Given at least one record, then the result is `executionStatus: completed` with value `presentRecords / eligibleRecords` truncated downward to 12 decimal places, as a `decimal` with unit UNITLESS and no trailing zeros, and `details` `eligibleRecords` and `presentRecords` as integer strings; all records are eligible, duplicates counted as they are.
- [ ] AC-14: Given 1000 records of which 987 have a height, then the value is `0.987` with details `"1000"` and `"987"`; given 3 records with 2 present, then the value is `0.666666666666`.
- [ ] AC-15: Given a dataset without records, then the result is `inconclusive` without value.
- [ ] AC-16: Given the check's `DefinitionPlugin`, when a completeness record's value differs from the truncated ratio of its counts, or a count is not a non-negative integer string, or `presentRecords` exceeds `eligibleRecords`, then off-core excludes the record with `INVALID_VALUE`.
- [ ] AC-17: Given a completeness run, then it produces no evidence file; the counts in `details` are the result.

**Schema conformity**
- [ ] AC-18: Given parameter `schema` (an `ArtifactRef`), then the schema is resolved only from the local artifact directories and verified by digest; any schema declared by the data itself (e.g. `$schema`, `xsi:schemaLocation`, GeoPackage schema metadata) is ignored; a missing schema or digest mismatch gives `earl:cantTell` with reason `EXECUTION_ERROR` and limitation `SCHEMA_NOT_AVAILABLE`.
- [ ] AC-19: Given the schema, then it must be a JSON Schema 2020-12 document in JSON; a document that is not valid JSON Schema, or YAML, gives `earl:cantTell`/`EXECUTION_ERROR` with `SCHEMA_INVALID`; a schema that needs a remote `$ref` gives `earl:cantTell`/`INCONCLUSIVE` with `SCHEMA_REF_UNRESOLVED`; a keyword the validator does not support gives `earl:cantTell`/`INCONCLUSIVE` with `SCHEMA_UNSUPPORTED`.
- [ ] AC-20: Given a GeoPackage record, then it is validated as a JSON object with one property per column: `INTEGER` → integer, `REAL` → number, `TEXT` → string, `NULL` → property absent; the geometry column and `BLOB` columns are left out.
- [ ] AC-21: Given a CSV record, then every field is a string, except where the schema declares the property's `type` as `integer`, `number` or `boolean`: then the text is converted (JSON number syntax; `true`/`false`); a value that does not convert is a validation error of that record; an empty field → property absent.
- [ ] AC-22: Given all records validate, then the outcome is `earl:passed`; given at least one record with a validation error, then `earl:failed`; given a dataset without records, then `earl:inapplicable`.
- [ ] AC-23: Given a schema conformity run with records, then it produces one evidence file (`application/json`, role `log`) with the number of records, the number of invalid records and, for the first 1,000 errors, the record position (CSV data row number starting at 1, or GeoPackage `rowid`), the JSON Pointer and the failing schema keyword, and never any attribute value; a test with known values asserts that none of them appears in the file.

**Hardening**
- [ ] AC-24: Given the build, then forbidden-apis rules fail it if `off-engine-checks` uses `java.net`, sockets, `HttpClient`, `URL.openConnection`, `ProcessBuilder` or `Runtime.exec`.
- [ ] AC-25: Given a GeoPackage that tries to load an extension or attach another database (e.g. through triggers or views), when a check reads it, then nothing is loaded or attached and the check returns its normal result or `UNREADABLE_DATASET`.
- [ ] AC-26: Given `ofe checks list`, then the schema conformity check has the id `https://open-fitness-framework.org/ofe/checks/schema-conformity` and the attribute completeness check `https://open-fitness-framework.org/ofe/checks/attribute-completeness`, each with the engine's version, and these ids appear in `assessment.tools` of reports that used them.

## Edge Cases
- EC-1: CSV with duplicate header names → `UNREADABLE_DATASET`, because columns would be ambiguous.
- EC-2: CSV with a row that has more or fewer fields than the header → `UNREADABLE_DATASET`.
- EC-3: A CSV numeric conversion of `1e3`, `01` or `+5` → follows JSON number syntax: `1e3` converts, `01` and `+5` do not (validation error of that record).
- EC-4: A GeoPackage `REAL` value of NaN or infinity → property treated as invalid for the record (validation error), never a crash.
- EC-5: More than 1,000 validation errors → the log lists the first 1,000 by position and states the total.
- EC-6: The attribute is the geometry column → counted like any other column (`NULL` missing), without parsing the geometry.
- EC-7: A UTF-8 text file that is not tabular (e.g. a JSON document) → read as CSV; usually `UNREADABLE_DATASET` or a one-column CSV; the format is never guessed further.

## Technical Requirements (optional)
- Both checks implement the PROJ-6 SPI; completeness supplies a `DefinitionPlugin`.
- JSON Schema validation through off-core's networknt setup; SQLite through `sqlite-jdbc`; CSV through FastCSV (`docs/stack.md`).
- Limitation codes of our own in the documented enum.

## Open Questions
- [ ] _none_

## Product Decisions
- The two checks have the ids `https://open-fitness-framework.org/ofe/checks/schema-conformity` and `…/attribute-completeness` (AC-26): check ids are absolute URIs since #35, because they become tool ids in reports (2026-12-05).
- The OFE publishes its own definitions under `https://open-fitness-framework.org/defs/…`; off-core's `example.org` fixtures are only declared in a test configuration, so PROJ-10 can run off-core's Appendix A profile unchanged (2026-12-05).
- Single-file snapshots only, no dataset selection parameter: choosing tables or files belongs with scope and coverage (2026-12-05).
- Unsupported input (directory, other format, ambiguous GeoPackage) is `untested`/`notExecuted`: the check did not assess anything; unreadable data is `cantTell`/`error`; never `failed` (2026-12-05).
- Completeness: missing = `NULL`, empty field or empty string, identical across formats; no placeholder conventions; value truncated to 12 decimals; a missing column is an error, not 0 (2026-12-05).
- Schema conformity always validates against the pinned schema from the parameters; schemas declared by the data never override it (2026-12-05).
- JSON Schema 2020-12 in JSON only: YAML adds no expressiveness and makes the pinned bytes ambiguous across parsers; other schema languages are separate definitions (2026-12-05).
- Evidence names records by position and keyword, never by value (§13); completeness needs no evidence file (2026-12-05).
