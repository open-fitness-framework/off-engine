# QA Report: PROJ-7 Assessment Orders, Report Building and Signing (`assess`) (#35)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `29d7c92` (code state; this report is committed on top)

## Result
**Production-ready:** Yes
- Acceptance criteria: 23 of 23 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `ofe order-format` prints the shipped JSON Schema 2020-12 bytes exactly (`$id` `https://open-fitness-framework.org/ofe/order/v1`), `--ref` / `--json` its `ArtifactRef` as JCS, `--out` writes the same bytes; the digest `ffdeba38…8d23` is pinned in a test.
- ✅ AC-2: `format`, `snapshot`, exactly one of `profile` / `statements`, optional `corrects`. 27 invalid variants (unknown member, other `format`, both or neither of profile/statements, empty `statements`, binding together with ids, manifest without binding, wrong types, invalid URIs and local ids, non-integer parameters) are rejected with codes and JSON Pointers (input `order`); the CLI exits 2 and prints `order at /…: CODE`. The published schema rejects the same variants (except integer-only parameters, a rule the schema cannot express and documents).
- ✅ AC-3: A manifest binding with the bound manifest and changed, added and removed files gives three `BINDING_MISMATCH` violations with their paths; no check ran and no work directory was created. Content bindings are verified by digest. A missing or unreadable manifest file, or one that is not bound, rejects the order (`NOT_FOUND`, `UNREADABLE`, `MANIFEST_NOT_BOUND`).
- ✅ AC-4: Without a binding, the subject equals the binding `ofe bind` gives for the same data and ids.
- ✅ AC-5: `--order` with a profile ref and `--artifact-dir`, `--profile-file` alone and `--profile <ref>` with `OFE_ARTIFACT_DIRS` give equal records, subject, tools and method. `--order` combined with a shortcut, or `--data` without a profile, is a usage error (exit 2).
- ✅ AC-6: Profiles resolve from index and content-addressed directories and from `--profile-file` (asked first). Not configured / not present → `ARTIFACT_NOT_FOUND` at `/profile`; other bytes → `DIGEST_MISMATCH` at `/profile/digest`; nothing is downloaded (off-core local resolvers only). A profile whose `id` differs from the reference → `PROFILE_ID_MISMATCH`.
- ✅ AC-7: A profile with an unknown member, invalid JSON or `requiredExtensions` is rejected with off-core's codes (`UNKNOWN_MEMBER`, `JSON_SYNTAX`, `UNSUPPORTED_EXTENSION`), input `profile`.
- ✅ AC-8: With the Appendix A profile, one record per requirement in order, record id = requirement id, `definition` equal and `parameters` JCS-equal to the statement. The condition is never read: with no registered checks, both requirements (one with a decimal condition) become `test` records with `earl:untested`.
- ✅ AC-9: Statements `b`, `a` give records `b`, `a` with the statements' ids, definitions and parameters.
- ✅ AC-10: An unregistered definition gives `earl:untested` with `NO_CHECK`; the order is not rejected. Definition documents come only from the registry (the Assessor never resolves definitions from the order or the artifact directories).
- ✅ AC-11: `ofe method` prints the shipped method document (`https://open-fitness-framework.org/ofe/method/v1`, digest `01002571…422b` pinned); it names the manifest format as `ArtifactRef` (equal to `ManifestFormat.v1().ref()`), the binding verification before any check, the execution rules and the failure semantics (`NO_CHECK`, `CHECK_FAILED`, `CHECK_TIMEOUT`, `CHECK_OUTPUT_INVALID`).
- ✅ AC-12: `method` = the method ref, `mode` `earl:automatic`, `id` `<issuer>/runs/<UUID>`, `operator` from `--operator`, `startedAt`/`endedAt` from the injected clock (whole seconds), `tools` = the OFE (`https://open-fitness-framework.org/ofe`, build version) and exactly the checks that produced records (a registered but unused check is absent).
- ✅ AC-13: The check configuration file is pinned (`assessment.configuration` = file `id` + SHA-256 of the exact bytes); a check receives only its own entry; without the file the member is absent. A missing/invalid `id`, missing or non-object `checks`, a non-object entry, another top-level member, invalid JSON or an unreadable file → `INVALID_CONFIG`; an unregistered check id → `UNKNOWN_CHECK_IN_CONFIGURATION` (also stops `ofe serve` and `ofe assess` with exit 2).
- ✅ AC-14: `issuer`, report id under `reportIdBase`, `validFrom` = `issuedAt` = signing time, `validUntil` = + `validFor` (P30D tested), `scope` whole, `coverage` complete, `subject` = binding, `credentialSubject.id` = `snapshotId`.
- ✅ AC-15: A `corrects` under the issuer's `reportIdBase` is written to the body; `http:`, another issuer, the bare base, a fragment, a non-URI and the new report's own id → `INVALID_CORRECTS` at `/corrects` before any check.
- ✅ AC-16: Every body is built with off-core's validating builders, every record with a registered check is checked again with the plug-in set, and with a profile the record/requirement match is checked; failures throw (exit 3) and nothing is signed. Exercised indirectly by every issued report (all pass); the failure path is covered by the code review, not by a test, because no valid input reaches it.
- ✅ AC-17: Signed with off-core's `ReportIssuer`; the JWS is verified with `ReportVerifier` against the signing key's public key and must give the same credential. Tests verify every issued report again independently.
- ✅ AC-18: JWS to stdout or `--out`; `--decoded` prints the credential (parses with off-core); `--json` puts one JSON summary on stderr (report id, `ArtifactRef` of the JWS, record count, counts per outcome/status). No "fit", "unfit" or "pass" outside the EARL outcome name `earl:passed`.
- ✅ AC-19: Exit 0 for issued reports also with `cantTell`/`untested`; exit 2 for invalid order, profile, binding mismatch, `corrects`, configuration and missing key; internal errors map to exit 3 (CLI exception mapper).
- ✅ AC-20: `OffEngine.assess(order[, profileFile])` returns off-core's `IssuedReport` (JWS bytes, credential, `ArtifactRef`) or violations; `AssessCommand` only builds the order and calls it.
- ✅ AC-21: Appendix A profile (A.1, bytes from the specification) with test checks returning `earl:passed` and `0.987` (1000/987): the report verifies with `ReportVerifier` against the issuer key and its records match the profile exactly.
- ✅ AC-22: The plug-in runs once on the final report context; a rejection replaces the record exactly like PROJ-6 AC-17 (`executionStatus: error` or `earl:cantTell`/`EXECUTION_ERROR`, `CHECK_OUTPUT_INVALID` with the codes, no value/details/evidence); evidence items only a replaced record used are dropped (unit test); a throwing plug-in counts as a rejection (`PLUGIN_FAILURE`).
- ✅ AC-23: A completeness check whose plug-in requires value = present/eligible reports 0.987 with 990 present: the record becomes `CHECK_OUTPUT_INVALID (INVALID_VALUE)`, the schema record stays `earl:passed`, the report verifies. With 987 present the value is kept.

## Edge Cases
- ✅ EC-1: Only unregistered definitions → report with `earl:untested` records; `tools` lists only the OFE.
- ✅ EC-2: Two statements with equal definition and parameters → two records `a`, `b`; both ran.
- ✅ EC-3: Manifest binding without manifest → one `BINDING_MISMATCH` for the whole snapshot, no list.
- ✅ EC-4: Documented in the method document and design (no detection beyond PROJ-4 in v1).
- ✅ EC-5: No signing key → exit 2 `INVALID_KEY` before anything runs; no issuer → `ISSUER_MISSING`.
- ✅ EC-6: The same order twice → different report and run ids, equal records.
- ✅ EC-7: `--profile` and `--profile-file` with other bytes → `DIGEST_MISMATCH`, exit 2.
- ✅ EC-8: Timeouts and crashes are PROJ-6's execution API (its tests); a crashing check inside `assess` gives `CHECK_FAILED` and the report is still issued.

## Bugs
- None found.

## Security
- No findings. Logs contain only codes, ids and counts (`assess.started`, `assess.issued`, `assess.rejected`, `report.plugin_rejected`); a manual run confirmed no parameters or data contents in stderr. Check ids are now absolute URIs (`INVALID_CHECK` otherwise), so no unresolvable tool ids reach reports. Profiles are read only locally through off-core's confined resolvers with digest check and a 16 MiB limit; the check configuration is limited to 16 MiB. Test keys are generated at test time; nothing key-like is committed. The work directory of each assessment is deleted at the end (also after rejection or failure).

## Automated Tests
- Unit/integration: core 308 tests (new: `AssessTest` 31, `OrderTest` 33, `ReportSetupTest` 18, `AssessorTest` 3, config list tests, registry URI tests), CLI 64 tests (new: `AssessCommandTest` 12). `./mvnw -B verify` green with all coverage gates (core 94.9 % lines, 90.6 % branches).
- E2E: none for this feature (no HTTP endpoint; the job API is PROJ-13).

## Screenshots
- None: CLI and library feature, no visible UI.
