# Design: PROJ-9 Schema Conformity and Attribute Completeness Checks

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-spi (check SPI, additive change only)
+-- ArtifactAccess            new: "give me the verified bytes of exactly this ArtifactRef", or "not available"
+-- CheckContext              gains artifact access (PROJ-6 AC-24); the existing constructor stays and means
                              "no artifacts available"

off-engine-core (engine, knows neither HTTP nor CLI)
+-- execution
|   +-- CheckExecutor         passes an artifact access to every check (new constructor; old one = none)
|   +-- internal: DirectoryArtifacts   the access backed by the configured artifact directories:
|                             off-core's index and content-addressed resolvers, digest verified, off-core's
|                             per-artifact size limit (16 MiB), nothing downloaded, a fresh copy per call
+-- report
    +-- ArtifactDirectories   now documented as the source of profiles and of check artifacts
    +-- internal Assessor     hands the configured directories to the executor

off-engine-checks (new code; no network, no processes)
+-- CheckLimitation           enum of the checks' own limitation codes (UNSUPPORTED_SNAPSHOT, UNSUPPORTED_FORMAT,
|                             AMBIGUOUS_DATASET, UNREADABLE_DATASET, ATTRIBUTE_NOT_FOUND, SCHEMA_NOT_AVAILABLE,
|                             SCHEMA_INVALID, SCHEMA_REF_UNRESOLVED, SCHEMA_UNSUPPORTED)
+-- OfeDefinitions            the two published definition references (id + pinned digest)
+-- schema
|   +-- SchemaConformityCheck  check id …/ofe/checks/schema-conformity, version = engine version
|   +-- internal: schema loading (strict JSON, 2020-12 only, local refs only), record → JSON object
|                 conversion, the value-free error log
+-- completeness
|   +-- AttributeCompletenessCheck  check id …/ofe/checks/attribute-completeness, version = engine version
|   +-- internal: the ratio rule, the DefinitionPlugin (consistency of value and counts)
+-- input.internal            format detection, CSV reader (FastCSV), GeoPackage reader (sqlite-jdbc)
+-- resources/artifacts       schema-conformity-1.0.json, attribute-completeness-1.0.json (the published documents)
+-- META-INF/services         registers both checks as built-in checks

off-engine-checks tests
+-- test configuration        both checks additionally declaring off-core's Appendix A fixture definitions
                              (copied byte for byte); also packaged as a test JAR for PROJ-10
```

## B) Data Model
**Published definitions** (JSON files in the checks JAR; the digest of their exact bytes is pinned in code and by a test):
- `https://open-fitness-framework.org/defs/schema-conformity/1.0`: kind `test`, parameter `schema` (an `ArtifactRef`).
- `https://open-fitness-framework.org/defs/attribute-completeness/1.0`: kind `measurement`, parameter `attribute` (non-empty string), `decimal`, unit UNITLESS, range 0 to 1, required details `eligibleRecords` and `presentRecords`.
- Their `interpretation` and `indeterminateCases` spell out every rule below, so another implementer can build a compatible check from the documents alone.

**A dataset** (what both checks read): an ordered list of column names and a stream of records. Each record has a position (CSV data row number starting at 1, or GeoPackage `rowid`) and one value per column: missing (SQL `NULL` / empty CSV field), text, whole number, decimal number or binary.

**Evidence of schema conformity** (one JSON file, media type `application/json`, role `log`):
- `records`: number of records validated;
- `invalidRecords`: number of records with at least one error;
- `errorCount`: total number of errors;
- `errors`: the first 1,000 errors, each with `record` (position), `pointer` (JSON Pointer into the record, a column name) and `keyword` (the failing schema keyword);
- `truncated`: whether errors were left out.
No attribute values, no validator messages (they can quote values).

**Completeness result**: value `presentRecords / eligibleRecords` truncated to 12 decimals, details `eligibleRecords` and `presentRecords` as integer strings; no evidence file.

## C) Technical Decisions
- **Artifact access through the context (as decided in #44):** a check asks its context for an artifact by exact `ArtifactRef` and gets a fresh copy of the verified bytes or "not available". It never sees a path into the artifact directories. Missing, digest mismatch, too large or unreadable are all "not available".
- **Format from content, never from the file name:** a file starting with the SQLite header and carrying a GeoPackage `application_id` (`GPKG`, `GP10`, `GP11`) is a GeoPackage; otherwise the whole file is checked to be valid UTF-8 and then read as CSV; anything else is "unsupported format".
- **GeoPackage locked down:** opened read-only through sqlite-jdbc with extension loading off, the number of attached databases limited to zero, `trusted_schema` off and query-only mode, so a crafted file cannot load code or open other files. The dataset is the single `features`/`attributes` entry in `gpkg_contents`, and it must be a real table.
- **CSV strictly by RFC 4180:** comma, double quotes, a mandatory header row, optional BOM; duplicate header names, a row with a different number of fields, broken quoting or oversized fields make the file unreadable, never "failed". Empty lines are not skipped (RFC 4180): in a one-column file an empty line is a record with a missing value, in a multi-column file it is a row with the wrong field count and makes the file unreadable; only the final line break of the file starts no new row. An empty first line is no header.
- **Streaming everywhere:** both checks look at one record at a time; only counters and the first 1,000 errors are kept, so 1,000,000 records fit into a 256 MB heap. Completeness on a GeoPackage counts inside SQLite.
- **JSON Schema with networknt directly** (same version as off-core, 2020-12 dialect, remote fetching off, `format` annotation-only): the schema must be strict JSON (off-core's parser), valid against the 2020-12 meta-schema, have no `$schema` other than 2020-12 and no required vocabulary outside 2020-12, and may reference only itself. A reference to another document gives `SCHEMA_REF_UNRESOLVED`; unknown non-standard keywords are ignored as annotations.
- **CSV value conversion:** every field is a string; where the schema's top-level `properties.<column>.type` names `integer`, `number` or `boolean`, a field in JSON number syntax becomes a number and `true`/`false` becomes a boolean; anything else stays a string, which the schema then reports as a `type` error of that record.
- **GeoPackage values:** by the SQLite storage class of the value: INTEGER → integer, REAL → number, TEXT → string, NULL → property absent; the geometry column and binary values are left out. NaN or infinity is a `type` error of that record and the property counts as absent.
- **Fixture definitions only in tests:** the check classes have a public constructor that accepts additional definitions (reference + document bytes). The shipped registry uses the no-argument constructor; only the test configuration adds off-core's Appendix A documents.
- **Hardening by build rule:** forbidden-apis fails the build if `off-engine-checks` uses anything from `java.net` (sockets, `URL`, `HttpClient`, …), `ProcessBuilder` or `Runtime.exec`.
- **Versions:** both checks report the engine version, read from a filtered resource in the checks JAR.

## D) Dependencies
- `de.siegmar:fastcsv`: streaming RFC 4180 CSV reader (already in `docs/stack.md`).
- `org.xerial:sqlite-jdbc`: SQLite for GeoPackage (already in `docs/stack.md`).
- `com.networknt:json-schema-validator` (same version as off-core, now a direct runtime dependency of `off-engine-checks`) with Jackson 3 databind, which it already brings.
- `de.thetaphi:forbiddenapis` build plugin (already pinned in the parent POM).

## E) Backend Needed?
No. Two in-process checks and a small, additive SPI change; no database, no service, no network.

## F) Operations
- **New dependencies → health check:** none (no external dependency).
- **New state → `state`:** none (checks write only into their per-statement output directory).
- **New secrets (names only):** none.
- **Feature flag:** none; the checks only run when a profile or order names their definitions.
- `docs/operations.md`: note that the artifact directories also serve check artifacts (schemas) and that the runner will need them read-only (PROJ-14).

## Decision Log
- **Decision:** artifact access returns bytes (a fresh copy), not a stream | **Alternative:** read-only stream | **Trade-off:** schemas are small and limited to 16 MiB anyway; bytes are simpler and cannot leak a file handle (2026-12-05)
- **Decision:** a `$schema` other than 2020-12 gives `SCHEMA_UNSUPPORTED` | **Alternative:** `SCHEMA_INVALID` | **Trade-off:** such a document is a valid schema of another dialect the validator is not set up for; "unsupported" tells the author what to change (2026-12-05)
- **Decision:** forbid all of `java.net` in `off-engine-checks` | **Alternative:** forbid only sockets and connections | **Trade-off:** also excludes harmless `java.net.URI`; references are therefore checked without URI parsing, which is simpler to audit (2026-12-05)
- **Decision:** a `gpkg_contents` entry that is a view or missing from the file is `UNREADABLE_DATASET` | **Alternative:** read views | **Trade-off:** views have no `rowid` for positions and run stored SQL; tables are what GeoPackage producers write (2026-12-05)
- **Decision:** empty CSV lines are skipped | **Alternative:** treat them as records | **Trade-off:** a trailing blank line is common and should not make a file unreadable; a one-column CSV cannot express an empty value on its own line (2026-12-05)
- **Decision:** CSV conversion looks only at `properties.<column>.type` of the root schema | **Alternative:** follow `$ref`, `allOf`, … | **Trade-off:** a simple, documented rule that another implementer can reproduce exactly; anything else is validated as a string (2026-12-05)

## Implementation
- **SPI (additive):** `ArtifactAccess` and `CheckContext.artifact(ArtifactRef)`; the old eight-argument `CheckContext` constructor stays and means "no artifacts". `CheckExecutor` has a new constructor with the access; `ArtifactDirectories.artifactAccess()` serves verified copies through off-core's `VerifiedResolution` (16 MiB limit); `Assessor` passes the configured directories.
- **Checks:** `SchemaConformityCheck` and `AttributeCompletenessCheck` (registered through `META-INF/services`), a shared base for id, engine version and definitions, the `CheckLimitation` enum and `OfeDefinitions` with the pinned digests. Readers in `input.internal` (`Datasets`, `CsvDataset`, `GeoPackageDataset`), schema handling in `schema.internal` (`SchemaCompiler`, `CompiledSchema`, `RecordConverter`, `ValidationLog`), the ratio and the `DefinitionPlugin` in `completeness.internal`.
- **Order of decisions in a run:** snapshot kind → format → dataset (ambiguous/unreadable) → for completeness the attribute, for schema conformity the schema (not available → invalid → unsupported/remote reference) → records.
- **Remote references:** networknt's schema loader blocks every external load and records the attempt; any compile or validation failure after such an attempt is `SCHEMA_REF_UNRESOLVED`. This also covers references to the 2020-12 meta-schema and `file:` or `classpath:` IRIs, which networknt would otherwise load from its bundled copies or the class path.
- **SQLite type affinity:** GeoPackage values are mapped by the storage class SQLite reports for each value, which is the class after the column's affinity (e.g. `12` inserted into a `TEXT` column is stored as text). This is what AC-20 means by the value's type; the definition states it.
- **Hardening seen in tests:** with extension loading off, SQLite refuses SQL in views or generated columns that calls `load_extension` ("unsafe use"), so such a GeoPackage is `UNREADABLE_DATASET`; `ATTACH` fails with "too many attached databases - max 0"; writes fail in query-only mode. The file is opened as an `immutable=1` URI with a percent-encoded path, so characters such as `?` or `#` in the path are never read as parameters.
- **Evidence log:** written as JCS with JSON numbers for counts and positions. The pointer of `required`, `additionalProperties` and similar keywords is the property's pointer (from the validator's property name), never a value.
- **Test configuration (AC-3):** `TestConfiguration` in the test sources (and the module's test JAR) builds both checks with the Appendix A fixture documents, copied byte for byte into `src/test/resources/appendix-a/`.
- **Heap test (AC-10):** `LargeDatasetTest` starts a JVM with `-Xmx256m` per check and format and reads 1,000,000 records each (about 10 s in total).
- **AC-24:** the forbidden-apis plugin runs on the main classes of `off-engine-checks` with `src/build/forbidden-apis.txt` (all of `java.net`, socket channels, `ProcessBuilder`, `ProcessHandle`, `Runtime.exec`, and enabling SQLite extensions); `ForbiddenApisTest` shows the rules reject a socket, `HttpClient`, `URL.openConnection`, `ProcessBuilder` and `Runtime.exec`, and that the checks pass.
- **Deviation:** none from the spec. `docs/stack.md` records the direct networknt dependency of `off-engine-checks` (as confirmed in #44).
