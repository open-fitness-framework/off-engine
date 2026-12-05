# Design: PROJ-4 Snapshot Binding (manifest format v1, `bind`, `verify-binding`)

**Spec:** [spec.md](spec.md)

## A) Components

```
off-engine-core  (engine API, no CLI, no HTTP)
+-- OffEngine                         façade: manifestFormat(), bind(...), verifyBinding(...)
+-- EngineValidation / EngineViolation the engine's result type: a value, or violations with code, input, location, message
+-- binding/
|   +-- BindingCode                   the one documented enum of our own codes (EMPTY_SNAPSHOT, MANIFEST_NOT_BOUND, …)
|   +-- ManifestFormat                the pinned schema artifact: its bytes and its ArtifactRef
|   +-- BindResult                    binding + manifest bytes (directories) + number of files + total size
|   +-- VerificationResult            match / mismatch, expected and actual digest, the difference lists
|   +-- BindingSource                 where a binding came from (binding file, report, request [+ decision])
|   +-- BindingSources                readers for the four input files (strict, through off-core)
|   +-- internal/                     snapshot scanner, streaming SHA-256, manifest writer and reader, path rules
+-- resources/artifacts/manifest-format-v1.schema.json   the schema document (bytes pinned by a test)

off-engine-cli
+-- ManifestFormatCommand             ofe manifest-format [--ref|--json] [--out]
+-- BindCommand                       ofe bind <path> --asset-id --representation-id --snapshot-id [--manifest-out] [--out] [--json]
+-- VerifyBindingCommand              ofe verify-binding <path> (--binding | --from-report | --from-request [--decision]) [--manifest] [--json]
+-- CliOutput                         shared printing of violations to stderr and JSON documents to stdout
```

## B) Data Model

Nothing is stored by the engine. Three kinds of documents are read or written, all as files chosen by the user:

**Manifest (format v1)**, a JSON object with exactly:
- `format`: the format id `https://open-fitness-framework.org/ofe/manifest-format/v1`
- `files`: one entry per regular file, sorted by the UTF-8 bytes of `path`, each with exactly
  - `path`: relative path with `/` separators, as the filesystem reports it (no Unicode normalisation)
  - `size`: number of bytes
  - `digest`: `{"algorithm": "sha-256", "value": "<64 lowercase hex>"}`

It is always written in the JCS byte form (RFC 8785). No times, modes, owners or directories: equal bytes and names always give an equal manifest.

**Asset binding** (OFF 0.3 §4.4, off-core's `AssetBinding`): the three ids given by the user, `digestKind` (`content` for a file, `manifest` for a directory) and the digest. Written as JCS.

**Manifest format schema**: one JSON Schema 2020-12 document shipped inside the engine JAR. Its SHA-256 is pinned in a test; v1 bytes never change.

Limits: files are hashed in 64 KiB blocks, so file size does not matter for memory. For a directory the engine keeps one small entry per file (path, size, digest) and the manifest bytes in memory: about 30 MB for 100,000 files, well inside a 256 MB heap. A manifest given to `verify-binding` is read with off-core's strict JSON reader with limits raised to fit large manifests (up to 1 GiB, 10 million files).

## C) Technical Decisions

- **The CLI is a thin adapter.** `bind` and `verify-binding` call `OffEngine.bind` / `OffEngine.verifyBinding` and only turn results into text, JSON and exit codes (0 match/success, 1 mismatch, 2 invalid input, 3 internal error). Reading `--binding`, `--from-report`, `--from-request` and `--decision` is engine code too (`BindingSources`), so PROJ-7, PROJ-12 and PROJ-13 get exactly the same rules.
- **Our own result type `EngineValidation`.** off-core's `Validation` can only carry off-core's closed `ViolationCode` enum, but the spec requires codes of our own (`EMPTY_SNAPSHOT`, `KIND_MISMATCH`, …). So the engine returns `EngineValidation<T>`: the same idea (a value or a non-empty list of violations, never an exception for bad input), where each `EngineViolation` has a `code` (an off-core code name or a `BindingCode` name), the `input` it concerns (`assetId`, `binding`, `report`, `manifest`, `snapshot`, …), a `location` (JSON Pointer for JSON inputs, the relative path for snapshot entries) and an English message. off-core violations are carried over unchanged.
- **One enum of our own codes, `BindingCode`:** `EMPTY_SNAPSHOT`, `MANIFEST_NOT_BOUND`, `KIND_MISMATCH`, `REQUEST_NOT_PINNED`, `SNAPSHOT_CHANGED`, `SYMLINK_NOT_FOLLOWED`, `UNREADABLE`, `OUTPUT_INSIDE_SNAPSHOT`, `INVALID_MANIFEST` and the path rule codes `SYMBOLIC_LINK`, `SPECIAL_FILE`, `NON_UTF8_NAME`, `CASE_COLLISION`. Each is documented in its Javadoc.
- **Streaming SHA-256 with the JDK.** off-core 0.1.0's `Digests.sha256` only takes a byte array, so files are hashed with the JDK's SHA-256 in 64 KiB blocks and the result is turned into an off-core `Digest`. The manifest bytes themselves (small) are hashed with off-core's `Digests.sha256`.
- **JCS through off-core, entry by entry.** Each manifest entry is written with off-core's `Jcs.write`; the manifest is the fixed frame `{"files":[` … `],"format":"…"}` around the entries joined with commas. Because JCS of an array is the JCS of its elements joined with commas, and `files` sorts before `format`, these are exactly the JCS bytes of the whole document, without building one huge JSON tree. A test checks this against `Jcs.write` of the full tree.
- **Sorting by UTF-8 bytes,** compared unsigned, not by Java string order (which differs for characters above U+FFFF). Reading order of the filesystem therefore never matters (AC-5).
- **Directory scan never follows links.** The given path itself being a link → `SYMLINK_NOT_FOLLOWED`. Inside, links and special files (devices, sockets, pipes) are collected as problems; every problem is reported, not only the first. Names that cannot be represented as UTF-8 (lossy names on Linux, unpaired surrogates on Windows) → `NON_UTF8_NAME`. Paths equal after case folding → `CASE_COLLISION` for each. Hidden files are ordinary files.
- **Snapshot changes are detected (EC-1).** Size and modification time are read before and after hashing; the number of bytes read must equal the size. Any difference → `SNAPSHOT_CHANGED` naming the file.
- **Verification with a manifest:** first the kind is checked against the path (`KIND_MISMATCH`), then the SHA-256 of the manifest file against the binding (`MANIFEST_NOT_BOUND`), then the manifest is read strictly (schema rules, sort order, uniqueness, path rules → `INVALID_MANIFEST` or off-core codes). Only then the directory is scanned. Files only on disk (including links and special files) are `added`, files only in the manifest are `removed`, files with a different size are `changed` without hashing (EC-3), files with equal size are hashed and compared. Lists are sorted by the UTF-8 bytes of the path.
- **Verification without a manifest:** the manifest is rebuilt with the bind rules and its digest compared. A link, special file or unrepresentable name in the directory means the data cannot be the bound snapshot → mismatch (exit 1) with the hint to use `--manifest`. Unreadable files stop the run with exit 2 (EC-2).
- **Binding sources.** `--binding`: an `AssetBinding` JSON document read with off-core. `--from-report`: if the file starts with `{` it is the decoded credential payload, otherwise a compact JWS whose payload part is base64url-decoded without checking the signature (form errors use off-core's `MALFORMED_JWS`); the payload is read with off-core's strict `FitnessReportCredential` reader and `offReport.subject` is used; the output always says the signature was not verified. `--from-request`: off-core's `EvaluationRequest` reader, `subject`. `--decision`: off-core's `FitnessDecision` reader; the SHA-256 of the request file bytes must equal `request.digest` (`REQUEST_NOT_PINNED`), and the decision id is shown.
- **Output files are written only after success,** and never inside the bound directory (EC-6, `OUTPUT_INSIDE_SNAPSHOT`), so a failed run writes nothing.
- **`ofe manifest-format`** writes the schema bytes exactly as shipped (no added newline); `--ref` or `--json` prints the `ArtifactRef` as JCS. The schema file is excluded from line-ending conversion in `.gitattributes` so its bytes are the same on every checkout.
- **Fixture for AC-5:** a committed directory (nested folders, a hidden file, an empty file, a CRLF file, names with non-ASCII characters and characters above U+FFFF) with its expected manifest bytes and digest, computed independently. Line-ending conversion is switched off for the fixture.
- **Large inputs (AC-14):** a CLI test starts a separate JVM with `-Xmx256m` and binds a sparse file of 4 GiB + 1 byte and a directory with 100,000 files.
- **Test reports and keys are generated at test time.** The spec's Appendix A report, request and decision (unsigned JSON, no keys) serve as templates; the tests sign the report with a freshly generated P-256 key. No key, token or JWS is committed.

## D) Dependencies

- No new runtime packages (off-core, JSpecify and picocli are already used).
- Test only in `off-engine-core`: `com.networknt:json-schema-validator` (already in the parent, the version off-core uses) to validate manifests against the schema (AC-3).

## E) Backend Needed?

No. Everything runs locally on files; an HTTP endpoint is out of scope (PROJ-13).

## F) Operations

- **New dependencies → health check:** none
- **New state → `state`:** none (the engine writes only the files the user names)
- **New secrets (names only):** none
- **Feature flag:** none (CLI commands, nothing switched on for users of a service)

## Decision Log

- **Engine result type `EngineValidation` with string codes** | **Alternative:** off-core `Validation` with the nearest off-core code and our code in the message | **Trade-off:** one more small type, but our codes stay machine-readable as the spec requires (2026-12-05)
- **Schema resource in `off-engine-core`** | **Alternative:** `off-engine-checks/src/main/resources/artifacts/` as `docs/stack.md` sketches | **Trade-off:** the engine API must return the artifact and core does not depend on checks; the stack layout note is updated (2026-12-05)
- **Manifest written entry by entry** | **Alternative:** one off-core JSON tree for the whole manifest | **Trade-off:** a few lines of framing code, but memory stays small for 100,000 files; a test proves byte equality with off-core's JCS (2026-12-05)
- **Streaming SHA-256 with the JDK** | **Alternative:** read files into memory for off-core's `Digests.sha256` | **Trade-off:** none in result (same algorithm, same off-core `Digest`), required for files over 4 GB (2026-12-05)
- **Without `--manifest`, forbidden entries count as mismatch** | **Alternative:** exit 2 as in `bind` | **Trade-off:** consistent with AC-17 (such entries are "added") and AC-18 (an added file gives exit 1) (2026-12-05)

## Implementation

- Built as planned: `OffEngine` (`manifestFormat`, `bind`, `verifyBinding`), `EngineValidation` / `EngineViolation`, the `binding` package (`BindingCode`, `ManifestFormat`, `BindResult`, `VerificationResult`, `ManifestDifferences`, `BindingSource`, `BindingSources`) and its `internal` package (scanner, streaming digester, manifest writer and reader, path rules); CLI commands `manifest-format`, `bind`, `verify-binding`.
- `BindingCode` also has `NOT_FOUND` (path does not exist) besides the codes listed above.
- `bind` output: without `--out` the binding goes to stdout and the human summary to stderr, so `ofe bind … > binding.json` works; with `--out` the summary goes to stdout; `--json` prints one document with the binding and the summary facts.
- Ids are checked one by one with off-core's `Uris.checkAbsolute` (the rule `AssetBinding` applies), so each violation names its option; a missing id is `MISSING_MEMBER`. The finished binding is still built with off-core's `AssetBinding` builder.
- Names that are not valid UTF-8 are detected by resolving the decoded name again: on Linux an undecodable byte becomes U+FFFD and the re-encoded name does not exist. This needs a UTF-8 platform encoding for file names (the Temurin image sets `LANG=en_US.UTF-8`).
- A report given as JWS may end with a newline (common in `.jwt` files); only the form is checked (`MALFORMED_JWS`), the payload then goes through off-core's credential reader.
- `off-engine-core` publishes a test JAR with `BindingTestData` so the CLI tests share the generated reports, requests and decisions.
