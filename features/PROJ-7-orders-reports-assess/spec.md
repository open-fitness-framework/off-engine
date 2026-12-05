# PROJ-7: Assessment Orders, Report Building and Signing (`assess`)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-4 (Snapshot binding: `bind`, `verifyBinding`, manifest format artifact)
- PROJ-5 (Issuer configuration, signing key, report ids, validity)
- PROJ-6 (Check SPI, registry, execution API)
- Uses off-core 0.1.0: `FitnessProfile` reader, `ArtifactRef`, resolvers (index and content-addressed directories), `Records`, `ReportIssuer`, `ReportVerifier`, report validation.

## User Stories
- As a data publisher I want to assess my snapshot against a fitness profile with one command so that I get a signed report whose records match the profile exactly.
- As an assessment provider I want to run a list of statements without a profile so that I can produce reusable evidence for several profiles.
- As a report consumer I want every report to name the exact method, tools and configuration used so that my trust policy can decide whether to accept it.
- As an issuer I want to issue a correction of an earlier report so that a mistake is fixed with a new report instead of an edited one (OFF 0.3 §10.2).
- As the HTTP service (PROJ-13) I want one engine call that turns an order into a signed report so that CLI and API behave identically.

## Out of Scope
- Evidence items in reports and evidence storage (PROJ-8): until then reports carry `"evidence": []` and records no evidence references
- HTTPS downloads of snapshot data (PROJ-12); here `location` is a local path
- Per-order check configuration; per-order methods
- Fetching profiles over the network (e.g. from the OFC)
- Checking that a report named in `corrects` exists
- Pre-flight evaluation or any statement about fitness; the OFE never reads `condition`
- Extensions (E1–E5): profiles that require them are rejected
- Storing issued reports (the CLI writes where it is told; the HTTP service stores them, PROJ-13)

## Acceptance Criteria

**Order format**
- [ ] AC-1: Given the engine, when the order-format artifact is requested (`ofe order-format`, `--ref`), then it returns one JSON Schema 2020-12 document with `$id` `https://open-fitness-framework.org/ofe/order/v1` and its `ArtifactRef`; v1 bytes never change.
- [ ] AC-2: Given an order, then it has `format` (= the order format id), `snapshot`, exactly one of `profile` (an `ArtifactRef`) or `statements` (non-empty array of `id`, `definition`, `parameters`), and optionally `corrects`; any other member, both or neither of `profile`/`statements`, or an empty `statements` array rejects the order with exit 2 and violation codes with JSON Pointers.
- [ ] AC-3: Given `snapshot` with a `binding`, a `location.path` and, for `manifest` bindings, an optional `manifest.path`, when the order runs, then the data is verified against the binding (PROJ-4) before any check runs; on a mismatch the order is rejected with exit 2, the differences are listed, no check runs and nothing is signed.
- [ ] AC-4: Given `snapshot` without a binding but with `assetId`, `representationId`, `snapshotId` and `location.path`, when the order runs, then the OFE binds the data itself (PROJ-4) and uses that binding as `subject`.
- [ ] AC-5: Given `ofe assess --order <file>`, or the shortcuts `--profile <ref>` / `--profile-file <file>`, `--data <path>`, `--binding <file>`, `--manifest <file>` and the three id options, then the shortcuts build an order with the same meaning, and an order built from shortcuts produces the same report as the equivalent order file (apart from ids and times).

**Profiles and statements**
- [ ] AC-6: Given `profile` as an `ArtifactRef`, then the profile is resolved only from the configured artifact directories (index or content-addressed) or from `--profile-file`, and must match the digest; a mismatch rejects with `DIGEST_MISMATCH`, a missing profile with `ARTIFACT_NOT_FOUND`; nothing is downloaded.
- [ ] AC-7: Given a profile that does not parse strictly with off-core, or declares `requiredExtensions`, then the order is rejected with off-core's violation codes or `UNSUPPORTED_EXTENSION`.
- [ ] AC-8: Given a valid profile, then the report has exactly one record per requirement, in requirement order, whose `id` is the requirement `id` and whose `definition` and `parameters` are copied verbatim from the requirement's `statement`; `condition` is never read.
- [ ] AC-9: Given `statements`, then the report has exactly one record per statement, in order, with the statement's `id`, `definition` and `parameters`.
- [ ] AC-10: Given a statement or requirement whose definition has no registered check, then its record is `earl:untested` / `notExecuted` (PROJ-6) and the order is not rejected; definition documents are only ever taken from the registry, never from the order or the artifact directories.

**Assessment and report**
- [ ] AC-11: Given the engine, when the method artifact is requested (`ofe method`, `--ref`), then it returns the OFE's method document `https://open-fitness-framework.org/ofe/method/v1` with its `ArtifactRef`; the document states how statements are executed, that snapshots are verified against their binding before checks run, the manifest format used (as `ArtifactRef` to PROJ-4's format) and the failure semantics of PROJ-6.
- [ ] AC-12: Given an issued report, then `assessment.method` is the `ArtifactRef` of AC-11, `mode` is `earl:automatic`, `id` is `<issuer>/runs/<UUIDv7>`, `operator` comes from the configuration, `startedAt` is the start of check execution, `endedAt` the end of the last check, and `tools` lists the OFE (`https://open-fitness-framework.org/ofe` with its version) and every check that produced at least one record (check id and version), and no other check.
- [ ] AC-13: Given a `checkConfiguration` file in the OFE configuration, then it is pinned at startup, each check receives its own entry, and every report carries its `ArtifactRef` as `assessment.configuration`; without the file the member is absent; a check id in the file that is not registered fails startup with `UNKNOWN_CHECK_IN_CONFIGURATION`.
- [ ] AC-14: Given an issued report, then `issuer`, the report `id`, `validFrom`, `validUntil` and `issuedAt` follow PROJ-5, `scope` is `{"kind": "whole"}`, `coverage` is `{"kind": "complete"}`, `subject` is the order's binding, and `credentialSubject.id` equals `subject.snapshotId`.
- [ ] AC-15: Given `corrects`, then it must be an HTTPS URI that starts with this issuer's `reportIdBase` and differs from the new report's id; otherwise the order is rejected with `INVALID_CORRECTS`; when valid it is written to the report body.

**Validation, signing and output**
- [ ] AC-16: Given the report body is built, then it is validated completely with off-core before signing; with a profile, it is additionally checked that there is exactly one record per requirement and that each record's `definition` and `parameters` equal its requirement's `statement`; any failure means nothing is signed and exit 3.
- [ ] AC-17: Given a valid body, then it is signed with off-core's `ReportIssuer`, and the JWS is verified with the public key of the configured key before it is returned.
- [ ] AC-18: Given a successful run, then the compact JWS is written to `--out` or stdout; `--decoded` prints the readable credential instead; with `--json` a summary (report id, `ArtifactRef` of the JWS, number of records per outcome and status) goes to stderr; no output contains a verdict such as "fit", "unfit" or "pass".
- [ ] AC-19: Given a report was issued, then `assess` exits 0, also when records are `failed`, `cantTell`, `untested` or `error`; an invalid order, profile, binding mismatch or configuration exits 2 before any check runs; an internal error exits 3.
- [ ] AC-20: Given the engine API, then `assess(order)` returns the issued report (JWS bytes, credential, `ArtifactRef`) or violations, and the CLI only calls it.
- [ ] AC-21: Given the Appendix A profile and its two definitions registered with test checks that return `earl:passed` and `0.987`, when `assess` runs, then the report verifies with off-core's `ReportVerifier` against the issuer key and its records match the profile exactly (end to end with the real checks follows in PROJ-10).
- [ ] AC-22: Given the report body is built and before AC-16's validation, then every record whose check supplies an off-core `DefinitionPlugin` is checked with off-core's `SupportedDefinitions.checkRecord` against the final report context (subject, assessment, evidence items); a record that the plug-in rejects is replaced exactly as in PROJ-6 AC-17 (`earl:cantTell` with `EXECUTION_ERROR`, or `executionStatus: error`, limitation `CHECK_OUTPUT_INVALID` with the violation code, none of the check's output kept), evidence items referenced only by that record are removed, the body is rebuilt, and the report is still issued.
- [ ] AC-23: Given a test check with a `DefinitionPlugin` that rejects its own result (e.g. a completeness value that does not match its counts), when `assess` runs, then the report contains that record as `CHECK_OUTPUT_INVALID`, all other records unchanged, and the report passes AC-16.

## Edge Cases
- EC-1: Every statement has no check → a report with only `untested` / `notExecuted` records is still issued; `tools` lists only the OFE.
- EC-2: Two requirements in a profile share definition and parameters → two records with different ids; both run.
- EC-3: A `manifest` binding is given without `manifest.path` → verified by digest only (PROJ-4 AC-19); a mismatch rejects the order without a difference list.
- EC-4: The data changes between binding verification and check execution → not detected in v1 beyond PROJ-4's `SNAPSHOT_CHANGED` during binding; the order should point at an immutable copy (documented).
- EC-5: The signing key is not configured → exit 2 before anything runs (PROJ-5 codes).
- EC-6: The same order is run twice → two reports with different report ids, run ids and times; the records are equal.
- EC-7: `--profile-file` and `--profile` name different digests → `DIGEST_MISMATCH`.
- EC-8: A check takes longer than the deadline → `CHECK_TIMEOUT` record (PROJ-6); the report is still issued.

## Technical Requirements (optional)
- Order format, method document and manifest format are versioned artifacts shipped with the engine; tests pin their digests.
- Codes of our own (`INVALID_CORRECTS`, `UNKNOWN_CHECK_IN_CONFIGURATION`, …) in the documented enum; off-core's codes are passed through unchanged.
- Clock and id generator injected (PROJ-5), so that reports are reproducible in tests.
- CLI behaviour follows `docs/design-system.md`.

## Open Questions
- [ ] _none_

## Product Decisions
- Orders are the OFE's own versioned JSON format (`…/ofe/order/v1`, JSON Schema); assessment requests are outside the OFF specification (§5.2) (2026-12-05).
- An order names either a profile or explicit statements; profile statements are copied verbatim, record id = requirement id, conditions are never read (2026-12-05).
- The OFE uses one built-in method artifact (`…/ofe/method/v1`) that also pins the manifest format; orders cannot choose a method, so the OFE only claims what it did (2026-12-05).
- Check configuration is per instance, not per order: one pinned document from the OFE configuration, recorded in every report; settings that change meaning belong in definition parameters (2026-12-05).
- Definition documents come only from the registry; only profiles are resolved per order, from local artifact directories or a file given on the CLI; no network (2026-12-05).
- Binding verification, profile checks and order validation happen before any check runs; a report is validated completely and its signature verified before it is returned (2026-12-05).
- `assess` exits 0 whenever a report was issued, whatever the outcomes; the OFE never prints a verdict (2026-12-05).
- `corrects` is checked only syntactically and for the issuer's own `reportIdBase` (2026-12-05).
- Evidence is added by PROJ-8 without changing the rest of the report (2026-12-05).
- Revision after the factory's question in #28 (2026-12-05): the check's `DefinitionPlugin` runs here, once, on the final report context (AC-22, AC-23), because off-core needs subject, assessment and evidence items for it; PROJ-6 runs only the generic checks.
