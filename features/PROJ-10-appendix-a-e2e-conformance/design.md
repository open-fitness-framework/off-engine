# Design: PROJ-10 Specification Example End to End and off-conformance Issuer Adapter

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, no HTTP, no CLI)
+-- keys
|   +-- KeyStore               new: load a test-only key handed in by a conformance case
|                              (same JWK checks as PROJ-5, minus the kid naming rule and the
|                              file permission check; the case dictates the kid)
+-- report
    +-- ReportSigning          new: the one place that builds, signs and self-verifies a report
                               credential; assess (PROJ-7) and conformance sign both use it

off-engine-cli (picocli)
+-- ConformanceCommand         new: `ofe conformance info` and `ofe conformance sign`
                               (off-conformance adapter protocol version 1, class core-issuer)

off-engine-e2e (not published; tests only)
+-- test resources appendix-a/
|   +-- buildings.gpkg, buildings.csv          1,000 buildings, 987 with height
|   +-- buildings-2.1.schema.json              JSON Schema 2020-12 for one building record
|   +-- profile-0.98.json, profile-0.995.json  the two re-pinned copies of profile A.1
|   +-- artifacts.json                         artifact index: schema and both profiles
|   +-- fixtures.sha256                        recorded digests of every fixture file
+-- BuildingsGenerator         the fixture generator (fixed seed), run by scripts/generate-appendix-a-fixtures
+-- AppendixAPlugin            writes the test-only plug-in JAR that installs the PROJ-9 test configuration
+-- AppendixAEvaluation        off-core verification and evaluation of a report (FIT, NOT_FIT, exclusions)
+-- AppendixATool              command-line entry the demo script calls (plug-in JAR, evaluation, summary)
+-- AppendixAEndToEndIT        starts the runnable JAR as separate processes: bind, assess, export-jwks;
|                              then verifies and evaluates (AC-4 to AC-12)
+-- FixturesTest               generator determinism and recorded digests (AC-1 to AC-3)

scripts/
+-- generate-appendix-a-fixtures   regenerates the fixtures
+-- appendix-a-demo                the example by hand (AC-13)

.github/workflows/ci.yml
+-- job conformance            pinned off-conformance 0.3.0.dev1 against the built JAR (AC-18)
```

## B) Data Model
**Buildings dataset** (generated from a fixed seed, never by hand):
- one GeoPackage features table `buildings` with a point geometry and the attribute columns `fid` (integer key), `buildingId` (text `B-0001` …), `use` (one of four use classes), `storeys` (integer 1–40) and `height` (decimal metres, `NULL` for exactly 13 buildings);
- `buildings.csv` holds the same rows and attribute columns (RFC 4180, CRLF, header row); geometry is not an attribute and is not part of the CSV (the schema check leaves geometry out for GeoPackage too, PROJ-9 AC-20), so both formats give the same records.
- `fixtures.sha256` records the SHA-256 of every committed fixture file.

**Buildings schema 2.1**: JSON Schema 2020-12 for one record; requires `fid`, `buildingId`, `use`, `storeys`; `height` optional; no other properties. Pinned as `https://schemas.example.org/buildings/2.1` with the digest of its exact bytes, listed in `artifacts.json`.

**Profiles**: byte copies of A.1 where only the schema digest (now real), the definition digests (those of off-core's fixture definitions, which happen to equal A.1's) and, in the 0.995 copy, the threshold and `version` (`1.1.0`) differ. Both have the id of A.1 and are listed in `artifacts.json`.

**Conformance info** (JCS): `name` `off-engine`, `version`, `protocolVersion` 1, `specVersion` `0.3-draft`, `classes` `["core-issuer"]`, `extensions` `[]`, `supportedDefinitions` (the registry's definitions) and `genericSupport` `none` (required by protocol version 1).

Nothing is stored at runtime; tests and the demo work in temporary directories.

## C) Technical Decisions
- **Test configuration in a separate process through a test-only plug-in JAR:** the runnable JAR is started unchanged. The test writes a plug-in JAR (PROJ-6 plug-in directory) containing PROJ-9's `TestConfiguration` and two thin checks that run exactly the built-in check code with off-core's Appendix A fixture definitions. The registry refuses two checks with the same id, so the plug-in checks carry their own ids (`…/ofe/checks/schema-conformity/appendix-a-test`, `…/attribute-completeness/appendix-a-test`) and declare only the fixture definitions; the shipped registry is untouched.
- **End-to-end test runs in `verify` (failsafe), not in `test`:** it needs the runnable JAR, which exists only after the CLI module is packaged. It runs in every full build (`./mvnw -B verify`) and in CI; `BASE_URL` is not needed.
- **Evaluation time:** the CLI process uses the system clock, so the request's `evaluatedAt` is the report's `validFrom` plus one minute: always inside the validity, independent of when the test runs (EC-1).
- **One signing path:** credential building, ES256 signing and the self-verification move from the assessor into `ReportSigning`; `assess` and `conformance sign` both call it, and both load keys through `KeyStore`.
- **Case keys:** the off-conformance keys carry neither `kid` nor `alg`. For case inputs the kid comes from the case, the permission check is skipped (the runner copies the case), a missing `alg` is accepted, and every other check stays: P-256, private `d` matching `x`/`y` (self-test signature), `alg` other than ES256 rejected.
- **Case reading:** `case.json` and the artifact index are read with off-core's strict JSON and verified resolution; a missing member, an input not in the index or a digest mismatch exits 2; anything unexpected exits 3. Nothing is written to stdout.
- **Pinned suite:** the CI job downloads the release archive of `0.3.0.dev1` from GitHub, checks it against a SHA-256 written in the workflow, and runs it with `uv run --locked`. Raising the version means editing both values in a PR (EC-2).
- **Demo script:** a bash script that shows the real `ofe` commands (keys, bind, assess, export-jwks) and calls a small Java tool for the plug-in JAR and the off-core evaluation; it runs on the class path of the runnable JAR plus the e2e test classes, so no extra download is needed. Without a build it stops with "build first" (EC-4).

## D) Dependencies
- `off-engine-e2e` (test scope): off-core, `off-engine-checks` and its test JAR (the PROJ-9 test configuration), `sqlite-jdbc` (generator and row comparison); all already in the build. `off-engine-cli` as a `pom`-less ordering dependency is not needed: the module order already builds the CLI first.
- CI: `astral-sh/setup-uv` (pinned by commit) to run off-conformance.

## E) Backend Needed?
No. A CLI subcommand, a refactoring inside the engine and tests.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none.
- **New secrets (names only):** none. Test keys are generated at test time; off-conformance's TEST-ONLY keys come from its release archive and are never committed.
- **Feature flag:** none.
- `.github/workflows/ci.yml` gets the job `conformance` (owner review, CODEOWNERS).

## Decision Log
- **Decision:** test-only plug-in JAR with own check ids | **Alternative:** a test launcher class that replaces the built-in checks | **Trade-off:** keeps "the runnable JAR, unchanged" at the price of different tool ids in the test report; the records come from the same check code (2026-12-05)
- **Decision:** conformance job in `ci.yml` | **Alternative:** a job in the delivery caller workflow | **Trade-off:** the delivery caller must not get jobs of its own (conventions) (2026-12-05)
- **Decision:** fixture generator in Java | **Alternative:** Python script | **Trade-off:** uses the same sqlite-jdbc as the engine and needs no extra toolchain in the Java CI job (2026-12-05)
- **Decision:** `evaluatedAt` derived from the report's `validFrom` | **Alternative:** a clock option on the CLI | **Trade-off:** no test-only option in the shipped CLI (2026-12-05)
