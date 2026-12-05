# PROJ-8: Evidence Items, Evidence Store and Size Limits

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-7 (Assessment orders, report building and signing): PROJ-8 adds evidence to reports without changing anything else in them
- PROJ-6 (check results with evidence files), PROJ-5 (configuration sources)
- Uses off-core 0.1.0: `EvidenceItems`, `Digests.sha256`, report validation.

## User Stories
- As a check author I want the validator logs and result listings my check writes to be published as evidence so that consumers can look at the supporting material behind a result.
- As a report consumer I want every evidence link to return exactly the bytes the signed report pins so that a link can never be swapped for other content (OFF 0.3 §4.3, §6.4).
- As an operator I want to decide where evidence is published, or to switch evidence off, so that no report ever links to files that do not exist.
- As an operator I want firm size limits for reports, details and evidence so that one check cannot produce reports evaluators reject or fill the disk.
- As a data protection officer I want the OFE to publish only what a check deliberately emits so that no personal data is added on the engine's own initiative (§13).

## Out of Scope
- Serving `/evidence/{digest}` over HTTP (PROJ-13); uploading evidence to the OFC (PROJ-17)
- Access-controlled or retrievable-evidence semantics (extension E2)
- Deleting or expiring evidence
- Inspecting, sniffing or rewriting the content or media type of evidence files
- What individual checks put into their files (each check's spec, e.g. PROJ-9)

## Acceptance Criteria

**Evidence items in the report**
- [ ] AC-1: Given `evidenceBaseUrl` is configured and a check returns evidence files, when the report is built, then every distinct combination of file bytes (by SHA-256), media type, role and description becomes one evidence item with `resource.id` and `href` both `<evidenceBaseUrl><sha256-hex>`, `resource.digest` the SHA-256 of the file bytes, and `mediaType`, `role` and `description` as returned by the check.
- [ ] AC-2: Given two records whose checks produced byte-identical files with the same media type, role and description, then the report has one evidence item for them, and both records reference its id.
- [ ] AC-3: Given a report with evidence, then the item ids are `e1`, `e2`, … in order of first use (record order, then the order of files within a record), each record's `evidence` lists the ids of exactly its own files, and the report passes off-core's validation (every reference resolves within the report).
- [ ] AC-4: Given `evidenceBaseUrl` is not HTTPS, contains user info, a query or a fragment, or does not end with `/`, then startup fails with `INVALID_EVIDENCE_BASE_URL`.
- [ ] AC-5: Given `evidenceBaseUrl` is not configured, then evidence is off: evidence files are discarded, records carry no evidence references, the report has `"evidence": []`, and `ofe config show` shows `evidence: off`.
- [ ] AC-6: Given any report, then it contains no evidence item the OFE created on its own; only files returned by checks are published.

**Storing evidence files**
- [ ] AC-7: Given evidence is on, when `ofe assess` runs without `--evidence-dir`, then it exits 2 before any check runs, with code `EVIDENCE_DIR_REQUIRED`.
- [ ] AC-8: Given `--evidence-dir <dir>`, when a report is issued, then every evidence file of the report exists as `<dir>/<sha256-hex>` with exactly the pinned bytes, plus `<dir>/<sha256-hex>.json` with `mediaType` and `size`; the sidecar never appears in the report.
- [ ] AC-9: Given the service data directory (PROJ-13 uses it), then evidence files are stored as `evidence/<sha256-hex>` with the same sidecar, write-once: a file with the same digest is reused and never overwritten.
- [ ] AC-10: Given an existing stored file whose bytes do not match its name, when it would be reused, then the run fails with `EVIDENCE_STORE_CORRUPT` and the file is neither reused nor replaced silently.
- [ ] AC-11: Given evidence files are stored, then they are written and their digests re-read and verified before the report is signed; if storing fails, no report is issued (exit 3 for the CLI).
- [ ] AC-12: Given a report was issued, then the OFE never deletes any of its evidence files.

**Size limits**
- [ ] AC-13: Given the limits (configurable; defaults 1 MiB per signed report, 64 KiB `details` per record, 16 MiB per evidence file, 256 MiB of evidence files per report), then all four are shown by `ofe config show`.
- [ ] AC-14: Given a check result with `details` above the per-record limit, then the record becomes inconclusive with `CHECK_OUTPUT_INVALID` (PROJ-6) and limitation code `DETAILS_TOO_LARGE`; nothing of the check's output is kept.
- [ ] AC-15: Given an evidence file above the per-file limit, or evidence files that would bring the report above the per-report total, then the affected record becomes inconclusive with `CHECK_OUTPUT_INVALID` and limitation code `EVIDENCE_TOO_LARGE`, and its files are dropped; other records keep their evidence.
- [ ] AC-16: Given a report whose signed JWS would exceed the report size limit, then nothing is signed and `assess` exits 3 with `REPORT_TOO_LARGE`.

**Engine API**
- [ ] AC-17: Given the engine API, then `assess` returns the issued report together with the list of stored evidence files (digest, media type, size, path), and the CLI and the HTTP service use the same call.

## Edge Cases
- EC-1: A check returns an empty evidence file → allowed; it gets the digest of the empty input.
- EC-2: Two files with the same bytes but different media types or roles from different records → one stored file; separate evidence items are created only if media type, role or description differ, with ids in order of first use.
- EC-3: The evidence directory is not writable or the disk is full → no report is issued; exit 3 with the cause.
- EC-4: The same order runs twice → the evidence files are reused (same digests), the reports differ only in ids and times.
- EC-5: A record's check failed (PROJ-6) → its files are dropped; files of other records remain.
- EC-6: `--evidence-dir` is given while evidence is off → warning on stderr, nothing is written.

## Technical Requirements (optional)
- Evidence items through off-core's `EvidenceItems`; digests through off-core.
- Codes of our own (`INVALID_EVIDENCE_BASE_URL`, `EVIDENCE_DIR_REQUIRED`, `EVIDENCE_STORE_CORRUPT`, `DETAILS_TOO_LARGE`, `EVIDENCE_TOO_LARGE`, `REPORT_TOO_LARGE`) in the documented enum.
- Writes are atomic (temporary file, then rename), as in PROJ-5.

## Open Questions
- [ ] _none_

## Product Decisions
- Evidence is content-addressed: `resource.id` = `href` = `<evidenceBaseUrl><sha256-hex>`; one item per distinct file per report; deterministic item ids (2026-12-05).
- The report stays small and interpretable on its own: results and the definition's required details go into records, listings and logs into evidence files (§6.4) (2026-12-05).
- Evidence is off unless `evidenceBaseUrl` is configured; with evidence on, the CLI requires `--evidence-dir`, so no report links to files that exist nowhere (2026-12-05).
- Evidence files are stored write-once and verified before signing; the OFE never deletes evidence (2026-12-05).
- Default limits follow off-core's evaluator: 16 MiB per evidence file and 256 MiB per report, like `maxArtifactBytes` and `maxTotalResolvedBytes`; the signed report is capped at 1 MiB and `details` at 64 KiB, far below the evaluator's 16 MiB document limit (2026-12-05).
- The OFE publishes only what checks emit; the content of evidence files is each check's responsibility (2026-12-05).
