# PROJ-10: Specification Example End to End and off-conformance Issuer Adapter

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-4 (`bind`), PROJ-5 (keys, JWKS), PROJ-6 (registry), PROJ-7 (`assess`), PROJ-8 (evidence), PROJ-9 (the two checks and the test configuration with off-core's fixture definitions)
- off-core 0.1.0 (`Evaluator`, `ReportVerifier`, trust policy and request model); off-core's Appendix A fixture definitions
- off-conformance release `0.3.0.dev1` (adapter protocol version 1, class `core-issuer`)

## User Stories
- As the OFF project I want the specification's illustrative example (§15.2, Appendix A) to run end to end with the real OFE and off-core's evaluator so that the reference implementation demonstrably works as the specification describes.
- As a policy owner I want to see that one report serves profiles with different thresholds and is rejected for other snapshots, other methods or after tampering so that I can trust how OFE reports behave in evaluation.
- As the OFF project I want the OFE's signing checked by the off-conformance suite so that its reports are interoperable with every other conformant implementation.
- As a newcomer I want a script that reproduces the example by hand so that I can follow it without reading test code.

## Out of Scope
- The Python reference check and its parity with the Java check (PROJ-11)
- The HTTP service and the runner (PROJ-13, PROJ-14); this test uses the CLI
- off-conformance classes other than `core-issuer` (evaluator, verifier and validator belong to off-core's adapter)
- The other spec guides (tree vitality, INSPIRE, clinical trial): they need checks the OFE does not have
- Publishing anything (OFC, PROJ-17)

## Acceptance Criteria

**Test data and profile**
- [ ] AC-1: Given the fixture script, when it runs, then it generates `buildings.gpkg` (one features table, 1,000 buildings, 987 with `height`, 13 with `NULL`, all other columns conforming to the schema) and `buildings.csv` with the same content, deterministically from a fixed seed; the committed files and their recorded digests match a fresh generation.
- [ ] AC-2: Given the project's test fixtures, then they contain `buildings-2.1.schema.json`, a JSON Schema 2020-12 for one building record, pinned under the id `https://schemas.example.org/buildings/2.1` with its real digest, and an artifact index for it.
- [ ] AC-3: Given the profile fixtures, then there are two re-pinned copies of the Appendix A profile (A.1) with the same ids, requirements, parameters, purpose and evidence constraint as A.1, where only the schema digest (now real), the definition digests (off-core's fixture definitions) and, in the second copy, the completeness threshold (`gte 0.995` instead of `0.98`) and the profile version differ.

**End to end through the CLI**
- [ ] AC-4: Given the runnable JAR started as a separate process with a generated test issuer (`https://issuer.test.example/ofe`) and key, the test configuration of PROJ-9 and evidence on (`evidenceBaseUrl` and `--evidence-dir` in a temporary directory), when `ofe bind` and then `ofe assess` with the 0.98 profile run on `buildings.gpkg`, then both exit 0 and a report is written.
- [ ] AC-5: Given that report, then it verifies with off-core's `ReportVerifier` against the key from `ofe keys export-jwks`, and its records match the profile exactly: record `schema` is `earl:passed` with the profile's statement; record `height-completeness` is `completed` with value `0.987` (decimal, UNITLESS) and details `eligibleRecords` `"1000"`, `presentRecords` `"987"`.
- [ ] AC-6: Given that report, then it has exactly one evidence item (the schema conformity log, role `log`), its file exists in the evidence directory with the pinned digest, and the file contains no attribute value of the dataset.
- [ ] AC-7: Given `buildings.csv` instead of the GeoPackage, when the same steps run, then the records have the same outcomes, values and details.

**Evaluation with off-core**
- [ ] AC-8: Given a trust policy that trusts exactly the test issuer's key for both definitions with `allowedMethods` = the OFE's method `ArtifactRef`, and an `EvaluationRequest` with the report's binding, the 0.98 profile and its purpose and an `evaluatedAt` within the report's validity, when off-core's `Evaluator` runs, then the decision is `FIT` with `schema` and `height-completeness` both `PASS` (`PREDICATE_SATISFIED`).
- [ ] AC-9: Given the same report and the 0.995 profile, then the decision is `NOT_FIT` with `schema` `PASS` and `height-completeness` `FAIL` (`PREDICATE_VIOLATED`).
- [ ] AC-10: Given the same report and a request with another snapshot digest, then the report is excluded with `SUBJECT_MISMATCH` and the decision is not `FIT`.
- [ ] AC-11: Given a trust policy whose `allowedMethods` does not contain the OFE's method, then the report is excluded with `METHOD_NOT_ALLOWED`.
- [ ] AC-12: Given the report's JWS with one payload byte changed, then it is excluded with `INVALID_SIGNATURE`.
- [ ] AC-13: Given `scripts/appendix-a-demo`, when a person runs it on a fresh checkout after the build, then it performs the steps of AC-4 to AC-9 and prints the report summary and both decisions (`FIT`, `NOT_FIT`) in readable form.

**off-conformance issuer adapter**
- [ ] AC-14: Given `ofe conformance info --out <file>`, then it writes JCS JSON with `name` `off-engine`, its `version`, `protocolVersion` `1`, `specVersion` `0.3-draft`, `classes` `["core-issuer"]`, `extensions` `[]` and the registry's definitions as `supportedDefinitions`, and writes nothing to stdout.
- [ ] AC-15: Given an issuer case directory, when `ofe conformance sign --case <dir> --out <file>` runs, then it signs the case's report body with the case's issuer, id, validity, `kid` and test key through the same key loading (PROJ-5) and credential building and signing code as `assess` (PROJ-7), writes the compact JWS (ASCII, no trailing newline) and exits 0.
- [ ] AC-16: Given case inputs, then the `kid` naming rule and the file permission check of PROJ-5 are not applied to them, while every other key check (P-256, `d` matching `x`/`y`, ES256 only) is.
- [ ] AC-17: Given a malformed case (missing input, digest mismatch), then the adapter exits 2 as the protocol defines; an internal error exits 3.
- [ ] AC-18: Given CI, then a job runs the pinned off-conformance release `0.3.0.dev1` against the built JAR, all `core-issuer` cases pass, and the JSON and JUnit reports are kept as workflow artifacts; the suite version changes only through an explicit PR.

## Edge Cases
- EC-1: `evaluatedAt` outside the report's validity → not part of the success test; the test fixes `evaluatedAt` within validity through the injected clock of PROJ-5.
- EC-2: A new off-conformance release adds issuer cases the OFE fails → the version bump PR stays red until fixed; the pinned version keeps CI green meanwhile.
- EC-3: The generated GeoPackage differs between SQLite versions → the committed file is the reference; the generator check compares content (rows), and the digest test uses the committed bytes.
- EC-4: The demo script runs without a built JAR → it stops with a message to build first.

## Technical Requirements (optional)
- End-to-end tests live in a test module that starts the runnable JAR as a process (not engine classes in-process).
- Test keys are generated per run or committed as clearly marked test-only files, never real keys.
- The conformance job installs off-conformance with uv from its pinned release.

## Open Questions
- [ ] _none_

## Product Decisions
- off-core's Appendix A profile is re-pinned, because its schema digest is illustrative and no schema document exists; only digests and the threshold change, ids and structure stay as in A.1 (2026-12-05).
- The project writes the buildings schema 2.1 as a test fixture under the example id (2026-12-05).
- The success test runs through the real CLI as a separate process and evaluates with off-core's `Evaluator`; one report serves both thresholds, and three negative checks show the binding (2026-12-05).
- The OFE's conformance adapter supports only `core-issuer`; `sign` uses the OFE's real signing path, with the case dictating `kid` and key file (2026-12-05).
- The off-conformance version is pinned in CI and raised only by an explicit PR (2026-12-05).
