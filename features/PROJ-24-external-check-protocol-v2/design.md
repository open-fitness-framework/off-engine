# Design: PROJ-24 External Check Protocol v2 with Artifact Access

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-spi
+-- ExternalCheckProtocol      gains the v2 id (…/ofe/check-protocol/v2) next to v1

off-engine-core
+-- resources/artifacts/check-protocol-v2.schema.json   NEW pinned artifact; v1 file untouched
+-- runner
|   +-- CheckProtocol          v1() unchanged, NEW v2() and of(version); each with its own ArtifactRef
|   +-- ExternalChecks         accepts v1 and v2 declarations; any other protocol stays
|   |                          UNSUPPORTED_PROTOCOL; problems name the check directory
|   +-- ExternalCheck          also knows its protocol and its artifact pointers (empty for v1)
|   +-- internal
|       +-- Declarations       reads artifactParameters (v2 only; with v1 it is INVALID_DECLARATION),
|       |                      every entry must be a JSON Pointer ("*" segments allowed), unique
|       +-- ArtifactPointers   NEW: parses the pointers and finds the values they match in
|       |                      parameters ("*" = every element of an array, nothing otherwise)
|       +-- ArtifactCopies     NEW: resolves the matched ArtifactRefs through the statement's
|       |                      ArtifactAccess, writes read-only copies into the private directory,
|       |                      lists every ref (sorted, once) as path or "available": false
|       +-- Launcher           one launcher for both versions: for v2 it prepares the copies
|       |                      after creating the private directory and before starting the
|       |                      process; a failed copy is CHECK_FAILED and nothing starts
|       +-- Requests           writes the declared protocol id and, for v2, the artifacts list
|       +-- Responses          reads a response for the expected protocol id (v1 rules otherwise)

off-engine-cli
+-- ofe check-protocol [--version 1|2] [--ref|--json] [--out]   v1 stays the default
+-- ofe checks list [--json]   external checks show protocol v1/v2 and, for v2, the pointers

docs: operations.md, design-system.md, README, CHANGELOG (Added)
```

## B) Data Model
Nothing is stored. Per statement of a v2 check, the private directory (already created and
deleted per statement by PROJ-11) additionally holds a folder `artifacts/` with one file per
available, distinct `ArtifactRef`:
- the exact verified bytes, at most 16 MiB (off-core's limit, the same as for Java checks);
- the file and the folder are read-only for the process (Linux: file mode `r--r--r--`, folder
  `r-x------`); on other systems the file is marked read-only;
- the name is a running number in the sorted order (`artifacts/1`, `artifacts/2`, …), so it says
  nothing about the artifact and never points into the artifact directories.

The request gains `artifacts`: entries `{"artifact": <ArtifactRef>, "path": "<absolute path of
the copy>"}` or `{"artifact": <ArtifactRef>, "available": false}`, sorted by `id`, then digest
value, each `ArtifactRef` once; an empty array when the pointers match no `ArtifactRef`.

## C) Technical Decisions
- **One launcher, extended:** the v2 work happens in two places only: before the process starts
  (copies) and in the request (`artifacts`). Everything else (limits, deadline, stdout limit,
  response mapping) is shared, so v2 responses are mapped exactly like v1 (AC-11).
- **The statement's own `ArtifactAccess`:** the copies come from the same access a Java check
  gets through `CheckContext.artifact` (configured directories, off-core resolvers, digest check,
  16 MiB). So Java and external checks always see the same artifacts as available (AC-13).
- **The runner needs no new wiring:** in the runner, external checks already run through the same
  launcher with the runner's own artifact directories (mounted read-only, PROJ-14 AC-20); the
  copies land in the private directory on the job volume. The OFE–runner messages carry no
  artifact contents and do not change.
- **A failed copy is `CHECK_FAILED`:** the launcher reports "failed" before starting the process;
  the execution layer already turns that into a `CHECK_FAILED` record (AC-9).
- **Pointers are checked at startup:** an entry that is not a JSON Pointer (RFC 6901: empty or
  starting with `/`, `~` only as `~0` / `~1`) fails startup with `INVALID_DECLARATION`, naming the
  check directory and the entry (AC-4). Duplicate entries are rejected the same way, like duplicate
  definitions.
- **What counts as an `ArtifactRef`:** exactly the strict shape of the protocol schema (`id` an
  absolute URI, `digest` `sha-256` with 64 lowercase hex digits, no other members). Anything else
  at a pointer is ignored (EC-2).
- **`--version` on `check-protocol`:** the subcommand drops picocli's standard `-V/--version` flag
  and uses `--version <n>` (1 or 2) instead; `ofe --version` keeps working. Any other number is a
  usage error (exit 2).
- **Response protocol id:** a v2 check answers with the v2 id; a response with another id is
  `CHECK_OUTPUT_INVALID`, as in v1.

## D) Dependencies
- No new packages. Tests use Python 3 with the standard library only (as the existing external
  check tests).

## E) Backend Needed?
No new service. The change is inside the engine (process preparation) and the CLI.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none (copies live in the per-statement private directory on the job
  volume and are deleted with it)
- **New secrets (names only):** none
- **Feature flag:** none; v2 is opt-in per declaration and v1 is unchanged
- **Sizing:** a v2 statement can add up to 16 MiB per distinct artifact to the job volume while it
  runs; documented in `docs/operations.md`.

## Decision Log
- **Decision:** copy file names are running numbers | **Alternative:** the digest or the artifact id
  as name | **Trade-off:** no extension hints for native tools, but names cannot collide or leak
  anything; the check gets the mapping from the request (2026-12-08)
- **Decision:** reject duplicate pointers in `artifactParameters` | **Alternative:** accept and
  ignore duplicates | **Trade-off:** stricter, consistent with `definitions` (`uniqueItems`) and
  catches copy-paste mistakes early (2026-12-08)
- **Decision:** a `*` segment only ever matches array elements, never an object member named `*`
  | **Alternative:** treat `*` as a member name on objects | **Trade-off:** a member literally named
  `*` cannot be addressed; the spec defines `*` for arrays only (EC-3) (2026-12-08)
- **Decision:** the artifacts folder is read-only too, not only the files | **Alternative:** read-only
  files in a writable folder | **Trade-off:** the process cannot add files next to the copies;
  deleting the private directory still works because the OFE restores write access first (2026-12-08)

## Implementation
- **Built as planned.** New: `check-protocol-v2.schema.json` (pinned, v1 file untouched),
  `CheckProtocol.v2()` / `of(n)` / `byId(id)`, `ExternalCheckProtocol.V2`, and in
  `runner.internal` the classes `ArtifactPointers` (parse and match) and `ArtifactCopies`
  (resolve, copy read-only, list). Extended: `Declarations` (v1/v2, `artifactParameters`),
  `ExternalChecks` (messages name the declared protocol), `ExternalCheck` (protocol and pointers;
  the old constructor stays and means v1), `Launcher` (copies before the start, failure =
  `CHECK_FAILED`), `Requests` (protocol id, `artifacts`), `Responses` (expected protocol id),
  `ofe check-protocol --version`, `ofe checks list`.
- **New log event** `external_check.artifact_copy_failed` (WARN, `check`, `exception`), added to
  the catalogue in `docs/operations.md`.
- **`checks list --json`** gains `protocol` (the id) and `protocolVersion` (1 or 2) for every
  external check and `artifactParameters` for v2; existing members are unchanged.
- **`check-protocol --help`** is now a plain option of the subcommand (picocli's standard
  `-V/--version` mixin was removed there); an unknown version is a usage error (exit 2).
- **Tests:** the test-only v2 check is `off-engine-core/src/test/resources/external-v2/
  artifact-reader/check.py` (Python standard library), its Java twin and the artifact fixtures
  (including the 16 MiB and 16 MiB + 1 byte artifacts, generated at test time) are in
  `testchecks/ArtifactReaderChecks`. They run through `CheckExecutor` (the CLI's engine path),
  through `ofe assess`, and through the real runner with a fresh worker JVM for the Java twin.
- **No deviation** from the plan.
