# PROJ-4: Snapshot Binding (manifest format v1, `bind`, `verify-binding`)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- None (uses off-core 0.1.0: `AssetBinding`, `Digest`, `Digests.sha256`, JCS writer, strict readers for reports and evaluation requests)

## User Stories
- As a data publisher I want to bind a file or a directory snapshot to an asset binding so that reports can refer to exactly these bytes.
- As a data publisher I want the manifest of a directory snapshot as a file so that I can publish it next to the data and consumers can see which file differs.
- As a consumer I want to check a downloaded copy against the binding of a report, an evaluation request or a decision so that I only rely on data that is identical to what was evaluated (OFF 0.3 §4.4).
- As an implementer of another tool I want the manifest format published as a pinned artifact with a JSON Schema so that I can produce and check compatible manifests without the OFE.
- As the OFE itself (PROJ-7, PROJ-12) I want binding and verification as an engine API so that `assess` and downloads use the same rules as the CLI.

## Out of Scope
- Archives (zip, tar) as snapshots; server-side paths and downloads (PROJ-12)
- Exclude patterns or implicit excludes of any kind
- Unicode normalisation of paths, modification times, file modes and empty directories in the manifest
- Verifying report signatures or trust (the evaluator's job); `verify-binding` only compares bytes
- Referencing the manifest format from the assessment method and putting manifests into reports or evidence (PROJ-7, PROJ-8)
- An HTTP endpoint for binding or verification (PROJ-13)
- Digest algorithms other than SHA-256

## Acceptance Criteria

**Manifest format v1**
- [ ] AC-1: Given the engine, when the manifest-format artifact is requested (CLI `ofe manifest-format`, engine API), then it returns one JSON Schema 2020-12 document with `$id` `https://open-fitness-framework.org/ofe/manifest-format/v1`, and with `--ref` / `--json` its `ArtifactRef` (`id` as above, `digest` = SHA-256 of exactly the returned bytes); the bytes are identical on every platform and in every build of v1.
- [ ] AC-2: Given the schema, then its `description` texts state every rule the schema cannot express: sort order of `files` by the UTF-8 bytes of `path`, unique paths, RFC 8785 JCS byte form, the binding digest being the SHA-256 of exactly those bytes, and the path rules of AC-4.
- [ ] AC-3: Given a directory, when it is bound, then the manifest is a JSON object with exactly the members `format` (= the format id) and `files`; every entry has exactly `path`, `size` (bytes, integer) and `digest` (`{"algorithm": "sha-256", "value": <64 lowercase hex>}`); `files` is sorted by the UTF-8 bytes of `path`; the bytes are JCS (UTF-8, sorted keys, no whitespace, no trailing newline); and the manifest validates against the schema of AC-1.
- [ ] AC-4: Given file paths in a directory, then each manifest `path` is relative to the bound directory, uses `/` as separator on every OS, has no leading `/`, no `.`, `..` or empty segments and no trailing `/`, and is stored exactly as the filesystem reports it, without Unicode normalisation.
- [ ] AC-5: Given the same directory content (names and bytes) bound on Linux and on Windows, or with files read in a different order, then the manifest bytes and the binding digest are identical (tested against a committed fixture with a known expected digest).

**`bind`**
- [ ] AC-6: Given a file and three absolute URIs, when `ofe bind <file> --asset-id … --representation-id … --snapshot-id …` runs, then it writes the binding as JCS JSON (to `--out` or stdout) with `digestKind` `content` and `digest` = SHA-256 of the file bytes, and exits 0.
- [ ] AC-7: Given a directory, when `ofe bind <dir> … --manifest-out <file>` runs, then it writes the manifest bytes to `--manifest-out` and the binding with `digestKind` `manifest` and `digest` = SHA-256 of exactly those manifest bytes, and exits 0.
- [ ] AC-8: Given a directory and no `--manifest-out`, when `bind` runs, then it exits 2 with a message that `--manifest-out` is required for directories, and writes nothing.
- [ ] AC-9: Given a missing id, or an id that is not an absolute URI, when `bind` runs, then it exits 2 with off-core's violation code (e.g. `MISSING_MEMBER`, `INVALID_URI`) and the option name; the engine never fills in or alters an id.
- [ ] AC-10: Given a directory that contains a symbolic link, a device, socket or pipe, a file name that is not valid UTF-8, or two paths differing only in case, when `bind` runs, then it exits 2, names every offending entry (path, reason code) and writes nothing.
- [ ] AC-11: Given a directory with no files at all (empty, or only empty subdirectories), when `bind` runs, then it exits 2 with code `EMPTY_SNAPSHOT`.
- [ ] AC-12: Given hidden files or directories (e.g. `.DS_Store`, `.git/`), when `bind` runs, then they are included in the manifest like any other file.
- [ ] AC-13: Given `bind` succeeds, then stdout shows a human summary (kind, number of files, total size, digest), or with `--json` one JSON document with the same facts; diagnostics go to stderr.
- [ ] AC-14: Given a single file of more than 4 GB, or a directory with 100,000 files, when `bind` runs with a 256 MB maximum heap, then it completes and the digest is correct (files are streamed, never read fully into memory).

**`verify-binding`**
- [ ] AC-15: Given a `content` binding and a file, when `ofe verify-binding <file> --binding <binding.json>` runs, then it exits 0 if the SHA-256 of the file equals the binding digest, otherwise 1.
- [ ] AC-16: Given a `manifest` binding, a directory and `--manifest <file>`, when the SHA-256 of the manifest file does not equal the binding digest, then it exits 2 with code `MANIFEST_NOT_BOUND` before looking at the directory.
- [ ] AC-17: Given a `manifest` binding, a directory and the bound manifest, when `verify-binding` runs, then it reports every difference sorted by path as `changed` (size or digest differs), `added` (present locally, not in the manifest, including entries the path rules forbid such as symbolic links) or `removed` (in the manifest, missing locally), exits 1 if there is at least one difference and 0 if there is none.
- [ ] AC-18: Given a manifest snapshot, when any single file is changed (one byte), added or removed, then `verify-binding` with `--manifest` reports exactly that file with the right category, and without `--manifest` exits 1.
- [ ] AC-19: Given a `manifest` binding without `--manifest`, when `verify-binding` runs, then it rebuilds the manifest from the directory, exits 0 on equal digests and 1 otherwise, and on a mismatch says that `--manifest` shows which files differ.
- [ ] AC-20: Given a `content` binding and a directory, or a `manifest` binding and a file, when `verify-binding` runs, then it exits 2 with code `KIND_MISMATCH`.
- [ ] AC-21: Given `--from-report <file>` with a fitness report as compact JWS or as its decoded JSON payload, when `verify-binding` runs, then it takes the report's `subject` as the binding, verifies as in AC-15 to AC-19, and the output states the source and that the report's signature was **not** verified.
- [ ] AC-22: Given `--from-request <file>` with an `EvaluationRequest`, when `verify-binding` runs, then it takes the request's `subject` as the binding and verifies as in AC-15 to AC-19.
- [ ] AC-23: Given `--from-request` together with `--decision <file>`, when the SHA-256 of the request file does not equal the decision's `request.digest`, then it exits 2 with code `REQUEST_NOT_PINNED` before looking at the data; when it matches, verification continues and the output names the decision id.
- [ ] AC-24: Given none or more than one of `--binding`, `--from-report`, `--from-request`, or `--decision` without `--from-request`, then `verify-binding` exits 2 with a usage message.
- [ ] AC-25: Given a malformed binding, report, request or decision file, then `verify-binding` exits 2 with off-core's violation codes and JSON Pointers.
- [ ] AC-26: Given `--json`, then `verify-binding` prints one JSON document with `result` (`match` | `mismatch`), the binding source (`binding` | `report` | `request`), `signatureVerified` (`false` for reports), and for manifest bindings with `--manifest` the lists `changed`, `added`, `removed`.

**Engine API**
- [ ] AC-27: Given the engine API, then `bind` (path + three ids → binding, plus manifest bytes for directories) and `verifyBinding` (path + binding [+ manifest] → result with the difference lists) behave exactly like the CLI, return violations as `Validation` instead of exit codes, and are what the CLI calls.

## Edge Cases
- EC-1: A file changes while `bind` reads it (size or modification time differs before and after hashing) → exit 2 with code `SNAPSHOT_CHANGED` naming the file; nothing is written.
- EC-2: A file cannot be read (permissions) → exit 2 naming the file; for `verify-binding` the run stops with exit 2, because nothing can be said about the data.
- EC-3: A file differs in size → `changed` without hashing it; all other files are still hashed, so the report is complete.
- EC-4: The path given to `bind` or `verify-binding` is itself a symbolic link → exit 2 with code `SYMLINK_NOT_FOLLOWED`; links are never followed.
- EC-5: A path differs only in Unicode normalisation from the manifest (e.g. NFD from a macOS copy) → reported as one `removed` and one `added` entry.
- EC-6: The output file of `--out` or `--manifest-out` lies inside the directory being bound → exit 2, because the snapshot would contain its own manifest.
- EC-7: A report given to `--from-report` declares an extension (`requiredExtensions` not empty) → its `subject` is still read; off-core's strict reader decides whether the report parses at all.
- EC-8: A zero-byte file → included with `size` 0 and the SHA-256 of the empty input.

## Technical Requirements (optional)
- SHA-256 and JCS through off-core; ids validated with off-core's `AssetBinding` builder.
- The schema document is shipped with the engine as a resource; its bytes are part of the build and covered by a test that pins its digest.
- Codes of our own (`EMPTY_SNAPSHOT`, `MANIFEST_NOT_BOUND`, `KIND_MISMATCH`, `REQUEST_NOT_PINNED`, `SNAPSHOT_CHANGED`, path rule codes) live in one documented enum.
- CLI behaviour (stdout/stderr, exit codes 0/1/2/3, `--json`) follows `docs/design-system.md`.

## Open Questions
- [ ] _none_

## Product Decisions
- Manifest members `format` and `files` only; each file with `path`, `size` and the spec's `digest` object; no ids, times, modes or directories: the same bytes always give the same manifest digest (2026-12-05).
- JCS byte form with files sorted by the UTF-8 bytes of the path; the binding digest is a byte digest of the manifest, as §4.3 requires (2026-12-05).
- The manifest format is published as one JSON Schema 2020-12 document with id `https://open-fitness-framework.org/ofe/manifest-format/v1`, pinned by digest; v1 bytes never change, an incompatible change is `…/v2` (2026-12-05).
- Paths are stored as found (no Unicode normalisation); case-only duplicates, links, special files and non-UTF-8 names are rejected; hidden files are included; no excludes: a binding must be unambiguous, users bind a clean directory (2026-12-05).
- The kind follows the path (file → `content`, directory → `manifest`), without override; `--manifest-out` is required for directories, because without the manifest nobody can see which file changed (2026-12-05).
- `verify-binding` only compares bytes, never ids or signatures; with `--from-report` it says that the signature was not verified; the verified chain for consumers is `--from-request --decision` (2026-12-05).
- `--from-report`, `--from-request` and `--decision` are part of v1, so that consumers can check downloads directly against what they received from an issuer or evaluator (2026-12-05).
