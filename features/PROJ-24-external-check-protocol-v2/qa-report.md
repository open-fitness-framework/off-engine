# QA Report: PROJ-24 External Check Protocol v2 with Artifact Access (#89)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-08 · **Commit:** the head of `factory/89` (see the PR)

## Result
**Production-ready:** Yes
- Acceptance criteria: 15 of 15 passed (AC-8 and EC-8 on Windows/macOS: code path reviewed only, the build runs on Linux)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `ofe check-protocol --version 2` prints the pinned v2 schema (`$id` `…/check-protocol/v2`, valid against the 2020-12 meta-schema, digest pinned by a test: `075b5ce6…25acf54`); `--ref` / `--json` print its `ArtifactRef`; `--out` writes the file. Without `--version` and with `--version 1` the output is byte-identical to the shipped v1 file (smoke test with the runnable JAR, v1 digest `3a0998ee…dc876` unchanged). `--version 5` and `--version two` exit 2. `ofe --version` still prints the OFE version (`BindingCommandsTest`, `CheckProtocolV2Test`).
- ✅ AC-2: A test removes exactly the listed additions (`artifactParameters`, `artifacts`, `jsonPointer`, `artifactEntry`) and the version texts from v2 and gets the v1 schema back. Artifact entries have exactly the two shapes (`path` or `"available": false`); a reason, contents or `available: true` are refused. The schema description states the rules of AC-5 to AC-8 (rules 9–13). Requests captured from a real v2 check validate against `#/$defs/request` of v2.
- ✅ AC-3: v1 and v2 checks load side by side; a v1 check's request is unchanged (validates against v1, no `artifacts`); a v1 declaration with `artifactParameters` fails with `INVALID_DECLARATION`; `…/v3` fails with `UNSUPPORTED_PROTOCOL` (message names v1 and v2).
- ✅ AC-4: An entry `codelists/*` (no leading `/`), `/a~2`, `/a~`, an empty list or a duplicate fails startup with `INVALID_DECLARATION`; the problem's source is `external check <directory>` and the message names `/artifactParameters/1` and the entry. Reader and schema agree on every case.
- ✅ AC-5: Resolution goes through the statement's `ArtifactAccess`, the same object Java checks use (`ArtifactDirectories`: configured directories only, off-core resolvers, digest verified, 16 MiB limit, no download).
- ✅ AC-6: Available artifacts are copies with exactly the verified bytes (SHA-256 computed by the check equals the digest), absolute paths inside the private directory, never below the artifact directory; missing, mismatching and oversized artifacts are `"available": false` without a reason; the captured request contains no artifact content.
- ✅ AC-7: The same reference at `/schema` and under `/codelists/*` is listed and copied once; the list is sorted by id, then digest value; pointers matching nothing give `"artifacts": []`.
- ✅ AC-8: Copies are gone after the statement (paths checked after the run, private directories deleted); the test check's attempt to append to its copy is refused (file mode `r--------`, folder `r-x------`); in the runner the copies come from the runner's own read-only directories. In the CLI the process gets only paths into its private directory.
- ✅ AC-9: A copy writer that fails like a full volume makes the launcher return a failure (`CHECK_FAILED`), the program never runs (marker file absent), the private directory is deleted, `external_check.artifact_copy_failed` is logged.
- ✅ AC-10: Through the real runner socket with the OFE side having no artifact access at all, the v2 check gets its artifacts from the runner's directories; details, result and limitations equal a local (CLI) run of the same statements (`WorkerRunnerArtifactsTest`). The runner messages are unchanged.
- ✅ AC-11: A v2 response with the v1 id is `CHECK_OUTPUT_INVALID` (`INVALID_VALUE`), a v1 response with the v2 id too; the 1 MiB limit and unknown members are handled as in v1; all PROJ-11 launch tests still pass.
- ✅ AC-12: The test-only check `src/test/resources/external-v2/artifact-reader/check.py` (standard library only) declares `/schema`, `/codelists/*`, `/missing`, `/mismatch`, `/exact`, `/large`, `/absent`; through the real launcher in the CLI path (`CheckExecutor`, and `ofe assess` with `--external-checks-dir` / `--artifact-dir`, signed report verified) and in the runner it reports: schema, both codelists and the artifact exactly at 16 MiB available with the right SHA-256; missing, other bytes and 16 MiB + 1 not available.
- ✅ AC-13: A Java check reading through `CheckContext.artifact` reports exactly the same list as the v2 check, with and without artifact directories, locally and in a runner worker JVM.
- ✅ AC-14: `ofe checks list` prints `  protocol v1` or `  protocol v2  artifactParameters: …` per external check; `--json` adds `protocol`, `protocolVersion` and, for v2, `artifactParameters`.
- ✅ AC-15: `docs/operations.md` (v2 paragraph, runner bullet, new log event), `docs/design-system.md` (CLI and versioned artifacts), README (section "External checks: protocol v1 and v2") and CHANGELOG ("Added") describe v2 and that v1 stays supported.

## Edge Cases
- ✅ EC-1: `/absent` and pointers to missing members add no entry; no match at all gives `[]`.
- ✅ EC-2: A string and a malformed object at a pointer are neither resolved nor listed; strict shape required (uppercase hex, relative id, `sha-512`, extra member are not references).
- ✅ EC-3: `*` on an object or string matches nothing; `*` never names a member.
- ✅ EC-4: Without artifact directories all seven references are not available, for both checks.
- ✅ EC-5: 16 MiB available, 16 MiB + 1 byte not available (both generated at test time).
- ✅ EC-6: Two statements with the same artifact get different copies in different private directories.
- ✅ EC-7: A check that unlocks, overwrites and renames its copy changes nothing in the artifact directory; the next statement gets the verified bytes again.
- ✅ EC-8: Non-POSIX systems mark the copy read-only (`setWritable(false)`); time limit unchanged. Reviewed only (no Windows/macOS in CI).

## Bugs
- none

## Security
- Copy file names are running numbers in a folder the launcher creates in the fresh private directory; nothing from the parameters becomes part of a path, so no traversal.
- Artifact access failures (exceptions) count as not available, never as other bytes.
- No contents in the request or logs; the new log line carries only the check id and exception class names.
- The owner of a copy can still `chmod` it (same OS user, as stated in the spec for the CLI); it only affects its own private directory (EC-7).

## Automated Tests
- Unit: `ArtifactPointersTest`, `ArtifactCopiesTest`, `CheckProtocolV2Test`, `ExternalChecksTest` (new cases), `CheckProtocolTest` (adjusted: v2 is now spoken, v3 is the unsupported example)
- Integration: `ExternalCheckV2LaunchTest`, `WorkerRunnerArtifactsTest`, `AssessCommandTest`, `ChecksCommandTest`, `BindingCommandsTest`
- Full `./mvnw -B verify` green (format, Error Prone + NullAway, tests, coverage gates, javadoc, E2E).

## Screenshots
- none (no UI)
