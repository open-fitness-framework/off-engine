# Design: PROJ-8 Evidence Items, Evidence Store and Size Limits

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-spi (check SPI)
+-- EvidenceFile              gains an optional description (path, media type, role, description);
                              the existing three-part form stays and means "no description"

off-engine-core (engine, knows neither HTTP nor CLI)
+-- OffEngine.assess          now returns the issued report together with the stored evidence files
|                             (AssessmentResult); the CLI and later the HTTP service call the same method
+-- OfeCode                   new codes: INVALID_EVIDENCE_BASE_URL, EVIDENCE_DIR_REQUIRED,
|                             EVIDENCE_STORE_CORRUPT, EVIDENCE_STORE_FAILED, DETAILS_TOO_LARGE,
|                             EVIDENCE_TOO_LARGE, REPORT_TOO_LARGE
+-- evidence
|   +-- EvidenceSettings      evidenceBaseUrl (or "off") and the four size limits, read from the configuration
|   +-- SizeLimits            report, details per record, evidence file, evidence per report
|   +-- StoredEvidence        one stored file: digest, media type, size, path
|   +-- EvidenceStore         the write-once, content-addressed folder (<folder>/<sha256-hex> + sidecar)
|   +-- internal: turning accepted files into numbered evidence items, the size checks
+-- report
|   +-- AssessmentSetup       also holds the evidence settings and the evidence folder (checked at startup)
|   +-- AssessmentResult      the issued report + the list of stored evidence files
|   +-- AssessmentFailedException  "no report" with a code (REPORT_TOO_LARGE, EVIDENCE_STORE_…)
|   +-- internal Assessor     new steps between "run checks" and "sign" (see C)
+-- config                    five new settings: evidenceBaseUrl and the four limits

off-engine-cli (picocli, only translates)
+-- ofe assess --evidence-dir <dir>   where the evidence files of the report go (required when evidence is on)
+-- ofe config show                   shows "evidence: off" or "evidence: on (<base URL>)" and all four limits
+-- every command with configuration  --evidence-base-url, --max-report-bytes, --max-details-bytes,
                                      --max-evidence-file-bytes, --max-evidence-bytes-per-report
```

## B) Data Model
**Evidence item in the report** (OFF 0.3 §6.4), one per distinct combination of file bytes, media type, role and description:
- `id`: `e1`, `e2`, … in order of first use (record order, then file order within a record);
- `resource.id` and `href`: `<evidenceBaseUrl><sha256-hex of the bytes>`;
- `resource.digest`: SHA-256 of the bytes;
- `mediaType`, `role`, `description`: exactly as the check returned them (no description if the check gave none).
Each record's `evidence` lists the ids of its own files (an item used twice by the same record is listed once).

**Evidence folder** (the CLI's `--evidence-dir`, later the service's `<data directory>/evidence`):
- `<sha256-hex>`: the exact bytes the report pins;
- `<sha256-hex>.json`: the sidecar `{"mediaType": …, "size": …}` (JCS), written once; it never appears in a report.
Files are never overwritten, replaced or deleted by the OFE.

**Size limits** (configuration, whole numbers of bytes, all positive):
| Setting | Environment | Option | Default |
|---|---|---|---|
| `maxReportBytes` | `OFE_MAX_REPORT_BYTES` | `--max-report-bytes` | 1 MiB (1048576), the signed JWS |
| `maxDetailsBytes` | `OFE_MAX_DETAILS_BYTES` | `--max-details-bytes` | 64 KiB (65536), the JCS bytes of one record's `details` |
| `maxEvidenceFileBytes` | `OFE_MAX_EVIDENCE_FILE_BYTES` | `--max-evidence-file-bytes` | 16 MiB (16777216) per file |
| `maxEvidenceBytesPerReport` | `OFE_MAX_EVIDENCE_BYTES_PER_REPORT` | `--max-evidence-bytes-per-report` | 256 MiB (268435456), distinct files of one report |

`evidenceBaseUrl` (`OFE_EVIDENCE_BASE_URL`, `--evidence-base-url`): unset means evidence is off.

**Engine result:** `AssessmentResult` = off-core's `IssuedReport` + the list of `StoredEvidence` (digest, media type of first use in this report, size, absolute path), one per distinct file, in order of first use; empty when evidence is off.

## C) Technical Decisions
- **Order of the new steps (after the checks ran, before signing):**
  1. details limit per record → record replaced (`CHECK_OUTPUT_INVALID (DETAILS_TOO_LARGE)`), its files dropped;
  2. evidence off → all files discarded, no references, `"evidence": []`;
  3. evidence on → per record in order: every file above the file limit, or new distinct files that would take the report's running total above the per-report limit → record replaced (`CHECK_OUTPUT_INVALID (EVIDENCE_TOO_LARGE)`), its files dropped, other records unaffected; otherwise its files are read once, digested and turned into evidence items through off-core's `EvidenceItems`;
  4. definition plug-in pass with the real evidence items (as in PROJ-7); if a record is replaced there, its files are dropped and the item ids are renumbered so they stay `e1`, `e2`, … without gaps;
  5. final validation (as in PROJ-7, includes off-core's check that every reference resolves);
  6. report size: the exact size of the signed JWS is measured from the signing input before anything is signed (an ES256 signature always has the same length); above the limit → `REPORT_TOO_LARGE`, exit 3, nothing signed, nothing stored;
  7. store every evidence file and re-read and verify it (write-once);
  8. sign, self-verify, return the report with the stored files.
  The replaced records are written exactly like PROJ-6's `CHECK_OUTPUT_INVALID` (`earl:cantTell` / `EXECUTION_ERROR` or `executionStatus: error`, the limitation line names the code).
- **Running total counts distinct files.** A file used by two records counts once (it is stored once); the first record that would cross the limit becomes inconclusive, later smaller records may still fit.
- **Limits apply to files only when evidence is on.** With evidence off nothing is stored, so there is nothing to limit; the details limit applies always.
- **Write-once store:** the file is copied to a temporary file in the same folder, flushed, re-read and checked against its digest, then published under its final name with a hard link that fails if the name exists (falls back to a non-replacing move on file systems without hard links). An existing file is read and checked: equal bytes → reused; different bytes → `EVIDENCE_STORE_CORRUPT`, the run stops, the file stays as it is. The sidecar is written the same way only if it is missing; an existing sidecar is kept (same bytes with another media type keep the first one; the evidence item in the report always carries the check's own media type).
- **Storage failures** (folder not writable, disk full) → `EVIDENCE_STORE_FAILED` with the exception class as cause, no report, exit 3. Files already stored for that run stay (content-addressed, harmless, the OFE never deletes evidence).
- **Evidence folder is part of the startup setup:** `AssessmentSetup.load` refuses evidence on without a folder (`EVIDENCE_DIR_REQUIRED`, exit 2 before anything runs) and an invalid base URL (`INVALID_EVIDENCE_BASE_URL`: not HTTPS, user info, query, fragment, or not ending with `/`). A folder given while evidence is off is ignored; the CLI prints a warning (EC-6). The CLI creates the folder if it does not exist.
- **"No report" errors carry a code:** `AssessmentFailedException` (an `IllegalStateException`, so the CLI's exit 3 mapping stays) with `REPORT_TOO_LARGE`, `EVIDENCE_STORE_CORRUPT` or `EVIDENCE_STORE_FAILED`; the message starts with the code and names digests, never file contents.
- **Description validated by off-core:** the evidence file check of PROJ-6 also asks off-core whether the description is valid; an invalid one makes the result `CHECK_OUTPUT_INVALID` like an invalid media type.
- **Logs:** `evidence.limit_exceeded` (record id, code), `evidence.stored` (count, reused count), `report.too_large` (size, limit), `evidence.store_failed` (code, digest); never file contents.

## D) Dependencies
- No new packages (off-core's `EvidenceItems` and `Digests`).

## E) Backend Needed?
No server logic in this feature. The data directory store is the same `EvidenceStore` pointed at `<data directory>/evidence`; serving `/evidence/{digest}` and wiring it into jobs is PROJ-13.

## F) Operations
- **New dependencies → health check:** none (the data directory is already covered by `storage`).
- **New state → `state`:** none in this project (nothing deployed). `docs/operations.md` section 3 now names the evidence layout inside `ofe-data` (`evidence/<sha256-hex>` + `.json` sidecar), the write-once rule and that `evidenceBaseUrl` must point to where these files are published.
- **New secrets (names only):** none.
- **Feature flag:** none (evidence is off unless `evidenceBaseUrl` is configured).

## Decision Log
- **Optional `description` on `EvidenceFile`** | **Alternative:** no description | **Trade-off:** one more SPI component, but AC-1 needs it; the three-part constructor stays, so existing checks compile unchanged (2026-12-05)
- **Sidecar keeps the media type of first use** | **Alternative:** overwrite or fail on a different media type | **Trade-off:** the sidecar may name another media type than a later report's item, but write-once holds and the report itself is always exact (2026-12-05)
- **Per-report total counts distinct files in record order** | **Alternative:** count every reference | **Trade-off:** matches what is actually stored and served; deterministic because records are processed in order (2026-12-05)
- **Report size measured before signing** | **Alternative:** sign, then check the length | **Trade-off:** relies on ES256 signatures having a fixed length, but nothing is ever signed above the limit (AC-16) and no evidence is stored for a report that will not be issued (2026-12-05)
- **Separate `EVIDENCE_STORE_FAILED` code for I/O failures** | **Alternative:** a plain internal error | **Trade-off:** one more code, but EC-3 asks for the cause and operators can tell a full disk from a corrupt store (2026-12-05)
- **Item ids renumbered after the plug-in pass** | **Alternative:** keep the first numbering with gaps | **Trade-off:** one more pass, but AC-3 demands `e1`, `e2`, … in order of first use (2026-12-05)
- **Limits are plain byte counts** | **Alternative:** units such as `16MiB` | **Trade-off:** less readable, but unambiguous across file, environment and option (2026-12-05)

## Implementation
- **Built as planned:** `EvidenceFile.description` (SPI, three-part constructor kept), `evidence` package in `off-engine-core` (`EvidenceSettings`, `SizeLimits`, `EvidenceStore`, `StoredEvidence`, internal `EvidenceAssembly`), five new configuration settings, `AssessmentSetup` with evidence settings and store, `OffEngine.assess` returning `AssessmentResult`, `ofe assess --evidence-dir`, `ofe config show` with `evidence: off|on (<url>)` and the four limits (unset limits are shown with their default and source `default`).
- **Deviation:** `AssessmentFailedException` lives in the root package `org.openfitnessframework.off.engine` (next to `OfeCode`) instead of `report`, because the evidence store throws it as well.
- **Deviation:** no separate validation of the description. off-core accepts any string as an evidence description, so a check's description is taken as it is.
- **Report size:** measured with a signer that only records the length of the signing input and stops; the JWS length is that length + 1 + 86 (ES256). After the real signature the length is checked again.
- **Test plug-in:** the generated test plug-in JAR now writes one evidence file (`check.log`), so the CLI tests cover the whole path from check to stored file.
