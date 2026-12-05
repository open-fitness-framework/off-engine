# QA Report: PROJ-8 Evidence Items, Evidence Store and Size Limits (#38)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `c1067d7` (plus this report)

## Result
**Production-ready:** Yes
- Acceptance criteria: 17 of 17 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: every distinct combination of bytes, media type, role and description becomes one item; `resource.id` = `href` = base URL + SHA-256 hex, digest, media type, role and description as returned (`EvidenceAssessTest.evidenceFilesBecomeContentAddressedItemsSharedAcrossRecords`, CLI `evidenceDirReceivesTheFilesTheReportPins`).
- ✅ AC-2: byte-identical files with equal metadata from two records share one item; both records reference it (same test).
- ✅ AC-3: ids `e1`, `e2`, … in order of first use, each record lists exactly its own ids (once), the signed report passes off-core's verification; ids stay gapless when the plug-in pass replaces a record (`itemsAreNumberedAgainWhenThePluginReplacesARecord`).
- ✅ AC-4: `http`, user info, query, fragment, missing trailing `/` and non-URLs fail with `INVALID_EVIDENCE_BASE_URL` (engine setup, `config show`, `ofe assess` exit 2).
- ✅ AC-5: without `evidenceBaseUrl` files are discarded, no references, `"evidence": []`, `config show` prints `evidence: off`.
- ✅ AC-6: reports contain only items built from check files; a report without check evidence has no items and writes nothing.
- ✅ AC-7: evidence on without `--evidence-dir` → `EVIDENCE_DIR_REQUIRED`, exit 2, checked at setup before any check runs (also verified manually with the runnable JAR).
- ✅ AC-8: `<dir>/<sha256-hex>` with the pinned bytes plus `<sha256-hex>.json` (`{"mediaType":…,"size":…}`); the sidecar is never in the report.
- ✅ AC-9: `EvidenceStore.inDataDirectory` stores under `evidence/`; existing files are reused, never overwritten (modification time unchanged on the second run).
- ✅ AC-10: a stored file with other bytes, a directory or a symbolic link under the name → `EVIDENCE_STORE_CORRUPT`, the file is left as it is; CLI exit 3.
- ✅ AC-11: files are written to a temporary file, re-read and verified, published with a non-replacing hard link, verified again, all before signing; a store failure gives no report (`EVIDENCE_STORE_FAILED`, CLI exit 3).
- ✅ AC-12: the store never deletes anything but its own temporary files.
- ✅ AC-13: defaults 1 MiB / 64 KiB / 16 MiB / 256 MiB, configurable by file, environment and option, all four shown by `config show` (text and JSON) with their source; invalid values → `INVALID_CONFIG`.
- ✅ AC-14: `details` above the limit → `earl:cantTell`/`executionStatus: error` with `CHECK_OUTPUT_INVALID: … (DETAILS_TOO_LARGE)`, no check output kept; details exactly at the limit are kept.
- ✅ AC-15: a file above the file limit, or new distinct files above the per-report total, → `EVIDENCE_TOO_LARGE`, that record's files dropped and not stored, other records keep theirs; already counted files do not count twice.
- ✅ AC-16: the exact JWS size is measured before signing; above the limit → `REPORT_TOO_LARGE`, nothing signed, no evidence stored, CLI exit 3 and no output file; a limit equal to the real size issues the report.
- ✅ AC-17: `OffEngine.assess` returns `AssessmentResult` (report + stored files with digest, media type, size, path); the CLI uses it and prints the list in `--json`.

## Edge Cases
- ✅ EC-1: an empty file is stored and gets the digest of the empty input.
- ✅ EC-2: same bytes with another media type → one stored file, separate item; the sidecar keeps the media type of first use.
- ✅ EC-3: an evidence directory that cannot be created/written → no report, `EVIDENCE_STORE_FAILED` with the exception class.
- ✅ EC-4: the same order twice → same stored files (reused), same items, different report ids.
- ✅ EC-5: records replaced by a failure (here: the plug-in pass, a limit) lose their files, other records keep theirs.
- ✅ EC-6: `--evidence-dir` with evidence off → warning on stderr, nothing written, report has no evidence.

## Bugs
- None found.

## Security
- No findings. Store file names are the hex digest computed by the OFE (no path from the check reaches the store); evidence files are read without following a final symbolic link; existing files are never replaced (hard link instead of rename); messages and logs carry codes, digests and sizes only, never file contents.

## Automated Tests
- `./mvnw -B verify` green (format, Error Prone + NullAway, javadoc, JaCoCo gates): SPI 5, core 341, server 9, CLI 71 tests.
- New: `EvidenceAssessTest` (18), `EvidenceStoreTest` (9), `EvidenceSettingsTest` (6), 7 CLI tests in `AssessCommandTest`.
- No E2E test: the HTTP service does not run assessments yet (PROJ-13).

## Screenshots
- None: no graphical UI (CLI and library feature).
