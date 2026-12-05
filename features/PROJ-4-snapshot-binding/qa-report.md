# QA Report: PROJ-4 Snapshot Binding (#26)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `bc091fe` (code under test; this report is committed on top)

## Result
**Production-ready:** Yes
- Acceptance criteria: 27 of 27 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (one Low found and fixed, see below)

## Acceptance Criteria
- ✅ AC-1: `ofe manifest-format` writes the schema bytes exactly (no added newline); `--ref` and `--json` print the `ArtifactRef` as JCS; `OffEngine.manifestFormat()` returns the same bytes. The digest `e06fd8ab…8434` is pinned in `ManifestFormatTest`; the resource is excluded from line-ending conversion.
- ✅ AC-2: the schema's `description` texts state JCS (RFC 8785), the SHA-256 over exactly these bytes, the UTF-8 byte sort order, unique paths and all path rules (checked by test).
- ✅ AC-3: manifests have exactly `format` and `files` with `path`, `size`, `digest`; the bytes equal off-core's `Jcs.write` of the whole document (test) and validate against the schema (networknt, draft 2020-12).
- ✅ AC-4: paths relative, `/`-separated, stored as reported; an NFD name stays NFD in the manifest (test).
- ✅ AC-5: the committed fixture (nested folders, hidden file, empty file, CRLF file, non-ASCII names, U+FB00 vs U+1F600 where UTF-8 and UTF-16 order differ) gives exactly the committed manifest bytes and digest `17674087…f8c2`, computed independently with Python; reverse creation order gives the same digest; shuffled entries give the same bytes.
- ✅ AC-6: `bind <file>` writes a `content` binding (JCS) with the SHA-256 of the file, exit 0.
- ✅ AC-7: `bind <dir> --manifest-out` writes the manifest and a `manifest` binding whose digest is the SHA-256 of the written manifest file.
- ✅ AC-8: directory without `--manifest-out` → exit 2, message, no file written, empty stdout.
- ✅ AC-9: missing id → `--representation-id: MISSING_MEMBER`, invalid id → `--asset-id: INVALID_URI`, exit 2; ids are used unchanged.
- ✅ AC-10: symbolic link (file and directory), socket, FIFO, name with byte 0xFF, case-only duplicates → exit 2, every entry named with its code, nothing written (unit test and manual run).
- ✅ AC-11: empty directory and a directory with only empty folders → `EMPTY_SNAPSHOT`.
- ✅ AC-12: `.DS_Store` and `.git/HEAD` are in the manifest.
- ✅ AC-13: human summary (kind, files, total size, digest) on stdout with `--out`; on stderr when the binding itself goes to stdout; `--json` gives one document with the binding and the same facts.
- ✅ AC-14: in a separate JVM with `-Xmx256m`: a sparse file of 4 GiB + 1 byte (digest matches `sha256sum`) and a directory with 100,000 files are bound; the 100,000-file directory is also verified with `--manifest` (`LargeSnapshotTest`, about 30 s).
- ✅ AC-15: `content` binding: exit 0 on match, 1 after one changed byte.
- ✅ AC-16: a manifest whose SHA-256 differs → exit 2 `MANIFEST_NOT_BOUND`, also when the directory itself cannot be read (proves it is checked first).
- ✅ AC-17: changed (size or digest), added (including symbolic links and FIFOs), removed, sorted by UTF-8 path bytes; exit 1 with differences, 0 without.
- ✅ AC-18: one changed byte (same size), one added and one removed file are each reported with exactly the right category; without `--manifest` each gives exit 1.
- ✅ AC-19: without `--manifest` the manifest is rebuilt; match → 0, mismatch → 1 with the hint to use `--manifest`.
- ✅ AC-20: `content` binding + directory, `manifest` binding + file, and `--manifest` with a `content` binding → `KIND_MISMATCH`.
- ✅ AC-21: `--from-report` with a compact JWS (signed at test time with a fresh key; a tampered signature is still read) and with the decoded payload; output says the signature was NOT verified, JSON has `"signatureVerified":false`.
- ✅ AC-22: `--from-request` uses the request's `subject`.
- ✅ AC-23: with `--decision`, a decision pinning other bytes → exit 2 `REQUEST_NOT_PINNED` even though the data was also changed (checked before the data); a pinning decision → verification continues and the decision id is shown.
- ✅ AC-24: no source, two sources, or `--decision` without `--from-request` → exit 2 with a usage message.
- ✅ AC-25: malformed binding (`INVALID_URI` at `/assetId`, `INVALID_DIGEST` at `/digest/value`), malformed JWS (`MALFORMED_JWS`), malformed request and decision (`MISSING_MEMBER`) → exit 2 with off-core's codes and pointers.
- ✅ AC-26: `--json` gives `result`, `source`, `signatureVerified`, and with `--manifest` the lists `changed`, `added`, `removed`.
- ✅ AC-27: `OffEngine.bind` / `OffEngine.verifyBinding` and `BindingSources` are what the CLI calls; they return `EngineValidation` (see assumption in the PR) with the same codes as the CLI; covered by the engine tests.

## Edge Cases
- ✅ EC-1: a file whose bytes read differ from its size (Linux `/proc` file) → `SNAPSHOT_CHANGED`; size and modification time are compared before and after hashing.
- ✅ EC-2: unreadable file or folder → exit 2 `UNREADABLE` naming it, for `bind` and `verify-binding`.
- ✅ EC-3: a file with a different size is `changed` without hashing (proved with an unreadable file of another size); the other files are still hashed.
- ✅ EC-4: the path itself a symbolic link → `SYMLINK_NOT_FOLLOWED` (bind and verify).
- ✅ EC-5: NFD copy of an NFC name → one `removed` and one `added`.
- ✅ EC-6: `--out` / `--manifest-out` inside the bound directory (also via `..` and relative paths) → exit 2 `OUTPUT_INSIDE_SNAPSHOT`, nothing written.
- ✅ EC-7: a report declaring `requiredExtensions` → off-core's reader rejects it (`UNSUPPORTED_EXTENSION`), exit 2.
- ✅ EC-8: zero-byte file → size 0 and the SHA-256 of the empty input.

## Bugs
- **B-1 (Low, fixed):** `ofe verify-binding --help` (and `bind`, `manifest-format`) printed "Missing required parameter" instead of help, and the `manifest-format` line in `ofe --help` ended mid-sentence. Fixed in `fix(PROJ-4): Help for the binding commands …`; covered by a test.

## Security
- No findings. Messages contain codes, relative paths and digests only, never file or record contents. Links are never followed (no escape from the bound directory). Report payloads are parsed with off-core's strict reader and its default limits; no signature is claimed as verified. Test keys and signed reports are generated at test time, none is committed.

## Automated Tests
- Unit: `off-engine-core` 92 tests (line coverage 96 %, branch 93 %), `off-engine-cli` 35 tests including the AC-14 runs with a 256 MB heap. `./mvnw -B verify` green on Java 21 locally; Java 25 runs in CI.
- E2E: none (no HTTP endpoint in this feature).

## Screenshots
None: CLI and engine API only, no visible UI.
