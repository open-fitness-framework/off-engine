# QA Report: PROJ-19 Plug-in isolation (#76)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** branch `factory/76` (see the PR for the verified commit)

## Result
**Production-ready:** Yes
- Acceptance criteria: 21 of 21 passed
- Edge cases: 12 of 12 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `ofe plugin-manifest` writes the JSON Schema 2020-12 with `$id` `https://open-fitness-framework.org/ofe/plugin-manifest/v1`, `--ref` its `ArtifactRef`; the v1 bytes are pinned by their SHA-256 (`PluginManifestFormatTest`, `ChecksCommandTest.pluginManifestWritesTheSchemaOrItsRef`).
- ✅ AC-2: the manifest is read only from `META-INF/ofe/plugin-manifest.json` with exactly `format` and `checks`; unknown members, empty lists, wrong types, invalid paths and a definition listed twice are refused (`PluginManifestsTest.strictMembersAndTypes`, `validPaths`, `invalidPaths`, schema tests).
- ✅ AC-3: a JAR without manifest, with an invalid or oversized manifest, or that is not a zip stops startup with `PLUGIN_MANIFEST_INVALID` naming the JAR, in both loading modes; no partial plug-in set (`PluginRegistryTest.aJarWithoutManifestIsRefusedInEveryMode`, `PluginManifestsTest`, `CheckRegistryTest`, `ChecksCommandTest.aJarWithoutManifestIsRefused`).
- ✅ AC-4: definitions are read from the manifest `path` and verified (`DEFINITION_NOT_FOUND`, `DEFINITION_DIGEST_MISMATCH`, `DEFINITION_INVALID`); `openDefinition` of plug-in checks is never called, also when classes are loaded (`definitionsAreVerifiedFromTheManifestPaths`, `loadingClassesNeverUsesOpenDefinition`); `INVALID_CHECK`, `DUPLICATE_CHECK` and `checksDisable` apply to manifest entries.
- ✅ AC-5: `serve` with the runner, `publish`, `conformance info` and `checks list` register plug-ins from the manifests only: a test plug-in whose every method sets a marker leaves none (`PluginRegistryTest.manifestOnlyRunsNoPluginCode`, `ChecksCommandTest.listRunsNoPluginCodeAndVerifyDoes`, `PluginIsolationIT`). JARs are read with `ZipFile` and size limits; nothing is extracted.
- ✅ AC-6: `PluginIsolationIT` (runnable JAR, `ofe serve` and `ofe runner` as two processes): the canary writes `<method>-<pid>` marker files; after a job no marker has the pid of `ofe serve`, `execute` and `checkRecord` markers come from the runner, and the job ends with a report.
- ✅ AC-7: where classes are loaded, version, definitions, `definitionPlugin` flags, a class without entry and an entry without class give `PLUGIN_MANIFEST_MISMATCH` naming the JAR and the check (`PluginRegistryTest` mismatch tests).
- ✅ AC-8: a runner with a mismatched JAR exits with code 2 and `PLUGIN_MANIFEST_MISMATCH`; `/readyz` stays 503 (`PluginIsolationIT.aRunnerWithAMismatchedPluginRefusesToStart`).
- ✅ AC-9: the registry digest includes `jarSha256` per plug-in check: same manifest with other bytes gives another digest; manifest-only and class loading give the same, stable digest (`sameManifestOtherBytesGivesAnotherDigest`, `bothWaysGiveTheSameDigestAndItIsStable`).
- ✅ AC-10: runner protocol v3 with exactly six message types; `validate` carries the declared records and the report context within the open job, `validated` answers per record (`RunnerMessagesTest`, `PluginValidationTest`, `PluginIsolationIT` checks `runner.validate_sent` / `runner.validated`).
- ✅ AC-11: a rejection replaces the record exactly as in-process (`CHECK_OUTPUT_INVALID`, evidence dropped, `report.plugin_rejected`); an answer naming an unknown record, missing one or malformed fails the job with `RUNNER_FAILED` and no report (`PluginValidationTest`, `ForgedRunnerTest`).
- ✅ AC-12: no answer within `checkTimeout` + grace fails the job with `RUNNER_FAILED` (`PluginValidationTest.noAnswerInTimeFailsTheJob`; the grace is shortened in the test).
- ✅ AC-13: a throwing `DefinitionPlugin` replaces only its record with `DEFINITION_PLUGIN_FAILED`; the log names check and exception class, not the message; the report is issued (`PluginValidationTest`).
- ✅ AC-14: the same records local and through the runner (`PluginValidationTest.theRunnerJudgesThePluginRecordsAndTheRecordsEqualLocalMode`).
- ✅ AC-15: protocol id v3 is part of `hello`; a v2 peer is a mismatch; `validate` holds no key material, tokens or evidence contents (`validateCarriesTheContextButNoEvidenceContents`, `RunnerMessagesTest`).
- ✅ AC-16: `checks list` (text and `--json`) shows `[plug-in <file> sha-256:<hex>]` / `jarDigest`, runs no plug-in code, and prints the same registry digest as with `--verify` (`ChecksCommandTest`).
- ✅ AC-17: `checks list --verify` loads classes, exit 0 on match and exit 2 with `PLUGIN_MANIFEST_MISMATCH` otherwise; its help says "RUNS PLUGIN CODE" (`ChecksCommandTest`).
- ✅ AC-18: `checks.plugins_in_process` (WARN, JARs with SHA-256) for `assess` and `serve --checks-runner local` with plug-ins; none without plug-ins and none with the runner (`ServeCommandTest`, `PluginIsolationIT`).
- ✅ AC-19: `docs/operations.md` (sections 1, 3 and 8), the README and the SPI package documentation state the trust model; the runner section describes protocol v3.
- ✅ AC-20: the SPI package Javadoc describes location, members, an example, the consistency rule and the codes; the CHANGELOG marks the manifest as breaking with migration steps from 0.1.0.
- ✅ AC-21: the Appendix A test plug-in and all test JARs (`TestJars`) carry manifests; the Appendix A, runner, job API and publishing end-to-end tests pass unchanged.

## Edge Cases
- ✅ EC-1: no zip / oversized manifest → `PLUGIN_MANIFEST_INVALID`; reading stops at 1 MiB + 1 byte; definitions use off-core's per-artifact limit (`PluginManifestsTest`).
- ✅ EC-2: absolute, `\`, `.`/`..` and directory paths → `PLUGIN_MANIFEST_INVALID` (`invalidPaths`, `aDirectoryEntryIsNoManifest`); a path without trailing slash that names a directory entry of the JAR (`canary` for `canary/`) → `PLUGIN_MANIFEST_INVALID` with the JSON pointer of the path (`aManifestPathNamingADirectoryEntryIsInvalid`; fixed after acceptance round 1).
- ✅ EC-3: `definitionPlugin` flag differs from the class → `PLUGIN_MANIFEST_MISMATCH` (`aDefinitionPluginTheManifestDoesNotDeclareIsAMismatch`).
- ✅ EC-4: duplicates across JARs found from the manifests (`duplicatesAcrossJarsAreFoundFromTheManifests`).
- ✅ EC-5: `checksDisable` applies to manifest entries (`checksDisableAppliesToManifestEntries`).
- ✅ EC-6: the JAR digest is fixed at startup and part of the registry digest; differing bytes → different digest → `RUNNER_MISMATCH`.
- ✅ EC-7: no declared records → no `validate` (`onlyRecordsOfDeclaredDefinitionPluginsAreSent`).
- ✅ EC-8: runner gone during `validate` → `RUNNER_FAILED`, no report (`aRunnerThatGoesAwayDuringValidateFailsTheJob`).
- ✅ EC-9: a hanging plug-in → late answer → AC-12 (`noAnswerInTimeFailsTheJob`).
- ✅ EC-10: only the exact top-level entry counts (`onlyTheTopLevelEntryCounts`); nested JARs are never opened.
- ✅ EC-11: manifest without service file → `PLUGIN_MANIFEST_MISMATCH` (`aManifestEntryWithoutAClassIsAMismatch`).
- ✅ EC-12: `definitionPlugin: false` → not sent (`aManifestEntryWithoutDefinitionPluginIsNotRemote`).

## Bugs
- Acceptance round 1, F-1 (fixed): `docs/operations.md` named the runner protocol v3 message types wrongly (`hello-ack`, `job`); it now names `hello`, `ping`, `run`, `result`, `validate`, `validated`.
- Acceptance round 1, F-2 (fixed): a manifest path naming a directory entry gave `DEFINITION_NOT_FOUND` instead of `PLUGIN_MANIFEST_INVALID`.

## Security
- With the runner, the OFE never creates a class loader for plug-in JARs; JARs are read as zip archives with exact entry names and size limits, nothing is extracted.
- `validate` holds records, subject, assessment and evidence item metadata only; no evidence contents, keys or tokens. Forged, incomplete, malformed or late answers end the connection and fail the job without a report.
- Logs name checks and exception classes only, never plug-in exception messages (tested with a message that must not appear).
- In-process plug-in code (CLI, `checks.runner=local`) is announced by `checks.plugins_in_process`.

## Automated Tests
- Unit/integration: `./mvnw -B verify` (format, Error Prone + NullAway, JaCoCo gates, javadoc); new tests in `PluginManifestFormatTest`, `PluginManifestsTest`, `PluginRegistryTest`, `PluginValidationTest`, `RunnerMessagesTest`, `ForgedRunnerTest`, `CheckRegistryTest`, `ChecksCommandTest`, `ServeCommandTest`.
- E2E: `PluginIsolationIT` (canary, two processes), plus the existing runner, job API, publishing and Appendix A end-to-end tests.

## Screenshots
None: no visible UI (CLI and HTTP API only).
