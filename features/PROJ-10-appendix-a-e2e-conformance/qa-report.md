# QA Report: PROJ-10 Specification Example End to End and off-conformance Issuer Adapter (#47)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `64c0a7d`

## Result
**Production-ready:** Yes
- Acceptance criteria: 18 of 18 passed (AC-18 locally against the pinned release; the CI job runs on the PR)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one found and fixed during QA, see below)

## Acceptance Criteria
- ✅ AC-1: `scripts/generate-appendix-a-fixtures` (seed 20261101) writes `buildings.gpkg` (one features table `buildings`, 1,000 rows, `count(height)` 987, 13 `NULL`) and `buildings.csv` (same rows, CRLF); two runs give identical bytes here; `FixturesTest` regenerates into a temporary folder and compares CSV, profiles and index by bytes, the GeoPackage by content (EC-3), and the committed bytes against `fixtures.sha256`.
- ✅ AC-2: `buildings-2.1.schema.json` (`$schema` 2020-12, `$id` `https://schemas.example.org/buildings/2.1`), listed in `artifacts.json` with the digest of its bytes; every index entry matches its file.
- ✅ AC-3: `profile-0.98.json` differs from A.1 in one line (schema digest), `profile-0.995.json` in three (version 1.1.0, schema digest, `"0.995"`); the definition digests are those of off-core's fixture definitions, which equal A.1's, so their lines are unchanged. Both parse with off-core.
- ✅ AC-4: `AppendixAEndToEndIT` runs `java -jar ofe.jar` as separate processes: `keys generate` (issuer `https://issuer.test.example/ofe`), `bind`, `assess` (plug-in directory with the PROJ-9 test configuration, `--evidence-base-url`, `--evidence-dir`), `keys export-jwks`; all exit 0, the report is written.
- ✅ AC-5: verifies with `ReportVerifier` against the JWKS key; records `schema` (`earl:passed`) and `height-completeness` (`completed`, decimal `0.987`, UNITLESS, details `"1000"`/`"987"`) in profile order with the profile's definitions and parameters.
- ✅ AC-6: one evidence item (`e1`, role `log`), referenced only by `schema`; the file `evidence/<sha256>` has the pinned digest; none of the 1,000 building ids, use values or heights appears in it (content: `{"errorCount":0,"errors":[],"invalidRecords":0,"records":1000,"truncated":false}`).
- ✅ AC-7: `buildings.csv` gives the same outcomes, values and details.
- ✅ AC-8: policy trusting exactly the issuer key for both fixture definitions, `allowedMethods` = `ofe method --ref` → `FIT`, both `PASS` with reason `PREDICATE_SATISFIED`.
- ✅ AC-9: 0.995 profile → `NOT_FIT`, `schema` `PASS`, `height-completeness` `FAIL` (`PREDICATE_VIOLATED`).
- ✅ AC-10: other snapshot digest → excluded with `SUBJECT_MISMATCH`, not `FIT`.
- ✅ AC-11: other method only → `METHOD_NOT_ALLOWED`.
- ✅ AC-12: one decoded payload byte changed (a letter of the evidence description, re-encoded) → `INVALID_SIGNATURE`.
- ✅ AC-13: `scripts/appendix-a-demo` run after `./mvnw -B -DskipTests install`: prints each `ofe` command, the report summary and both decisions (`FIT`, `NOT_FIT`), exit 0.
- ✅ AC-14: `ofe conformance info --out` writes JCS (`off-engine`, version, `protocolVersion` 1, `0.3-draft`, `["core-issuer"]`, `[]`, the registry's two definitions, plus `genericSupport` `none`, which protocol version 1 requires); stdout empty.
- ✅ AC-15: `ofe conformance sign` loads the key through `KeyStore` and signs through `ReportSigning`, which `assess` now uses too; compact ASCII JWS without newline, header exactly `alg/typ/cty/kid`; verified in `ConformanceCommandTest` and by the suite.
- ✅ AC-16: case keys without `kid`/`alg` and with mode 0644 are accepted with the case's `kid`; `alg` ES384, another curve, a missing or foreign `d` are rejected (`CaseKeyTest`, `ConformanceCommandTest`); the configured signing key still needs `kid` and `alg`.
- ✅ AC-17: missing input, input not in the index, digest mismatch, missing `case.json`, invalid timestamp, invalid body or index path → exit 2; other exceptions map to exit 3 through the existing exit-code mapper of `ofe`.
- ✅ AC-18: off-conformance 0.3.0.dev1 (archive verified against `SHA256SUMS`) run locally: core-issuer 18 passed, 0 failed, no protocol warnings. CI job `conformance` in `ci.yml` pins version and SHA-256 and uploads `summary.json`, `junit.xml` and the text report; `actionlint` clean.

## Edge Cases
- ✅ EC-1: `evaluatedAt` is the report's `validFrom` plus one minute (the CLI process signs with the system clock; see design.md).
- ✅ EC-2: the version only changes by editing `OFF_CONFORMANCE_VERSION` and `OFF_CONFORMANCE_SHA256` in a PR.
- ✅ EC-3: the GeoPackage is compared by rows, tables and pragmas; its recorded digest is checked against the committed bytes only.
- ✅ EC-4: without build output, both scripts print "The build output is missing. Build first … ./mvnw -B -DskipTests install" and exit 2 (tested on a copy without `target/`).

## Bugs
- Fixed during QA (Low): the scripts stopped silently under `set -o pipefail` when the test JARs were missing, instead of printing the build hint (EC-4). Fixed with `|| true` on the lookup.

## Security
- No key material in the repository: issuer keys are generated per run in temporary folders; the suite's TEST-ONLY keys stay in its archive.
- Error messages of `conformance sign` never quote key members (test with a foreign `d`).
- The case's artifact paths are confined by off-core's `LocalDirectoryResolver`; `inputs.artifacts` must be a relative path without `..`.
- The test-only plug-in JAR is built at test/demo time and never shipped; the shipped registry is unchanged.

## Automated Tests
- Unit: `ConformanceCommandTest` (17), `CaseKeyTest` (8), `ReportSigningTest` (5), `FixturesTest` (8); all existing tests green.
- E2E: `AppendixAEndToEndIT` (9) in every `./mvnw -B verify`; `./mvnw -B verify` green.

## Screenshots
None: no UI (CLI and tests only).
