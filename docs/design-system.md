# Design System: API and Output Guide

> Decided with `/init` on 2026-12-05. off-engine has no graphical UI. Its "design" is the Java engine API, the check SPI, the CLI and the HTTP API. The factory follows this guide for every public type, every command and every endpoint.

## Principles

1. **Strict and explicit.** Every rule of the specification is enforced, and every rejection is reported with a code and a location. Nothing is fixed up silently.
2. **Same input, same bytes.** Deterministic output, independent of order, locale or platform. Clock and id generator are injected.
3. **The specification is the vocabulary.** Type, field and code names are the specification's names. No synonyms, no abbreviations of our own.
4. **Small surface.** Only what users and plug-in authors need is public. Everything else is in `.internal` packages and not exported.
5. **Evidence, never verdicts.** Nothing in the API, CLI or HTTP output says "fit" or "unfit". Tests report EARL outcomes, measurements report values.

## Java API (engine and SPI)

Follows off-core's API guide:
- Java `record`s, immutable; collections copied with `List.copyOf` / `Map.copyOf`, no `null` inside collections.
- Optional fields are `@Nullable` (JSpecify); no `Optional` in record components.
- Types with more than about four fields get a builder whose `build()` returns `Validation<T>`.
- Input problems are returned as off-core `Validation<T>` / `Violation`s (`code`, JSON Pointer `pointer`, English `message`), never thrown. I/O failures are unchecked exceptions; programming errors are `NullPointerException` / `IllegalArgumentException` / `IllegalStateException`.
- Codes of our own are `UPPER_SNAKE_CASE` in one enum per module and documented.
- Entry points are verbs on a small façade: `OffEngine.bind`, `OffEngine.verifyBinding`, `OffEngine.assess`, `KeyStore.rotate`. SPIs are named after their role: `Check`, `CheckLauncher`, `JobStore`.
- Every public type and method has Javadoc with its contract and the specification section (`@see` "OFF 0.3 §4.4").

## CLI (`ofe`)

- Commands: `bind`, `verify-binding`, `assess`, `keys generate|rotate|export-jwks`, `publish`, `serve`, `runner`, `version`, `conformance info|sign` (PROJ-10).
- **`conformance`:** the adapter of the off-conformance suite (adapter protocol version 1, class `core-issuer`). It follows that protocol, not the rules below: results only in `--out` (JCS for `info`, the compact JWS without newline for `sign`), nothing on stdout, exit `2` for a malformed case (missing input, input not in the index, digest mismatch), `3` for an internal error.
- **`check-protocol`** (PROJ-11) prints the external check protocol v1 schema exactly as shipped, `--ref` / `--json` its `ArtifactRef`, like `manifest-format`. `--version 2` (PROJ-24) prints the v2 schema (artifact access) instead; without `--version` and with `--version 1` the output is v1 as before, which stays supported. The subcommand has no `-V`: there `--version` chooses the protocol version. `checks list` names external checks with the source `external: <check directory>` (JSON: `"source": "external"`, `"directory"`) and, per external check, the line `  protocol v1` or `  protocol v2  artifactParameters: <pointers>` (JSON: `"protocol"` with the protocol id, `"protocolVersion"`, and `"artifactParameters"` for v2).
- **`plugin-manifest`** (PROJ-19) prints the plug-in manifest format v1 schema, `--ref` its `ArtifactRef`, like `manifest-format`. `checks list` reads plug-in JARs from their manifests only and shows each plug-in check's JAR with its SHA-256 (`[plug-in <file> sha-256:<hex>]`, JSON `"jarDigest"`); `checks list --verify` also loads the classes (exit `2` with `PLUGIN_MANIFEST_MISMATCH`) and says in its help that it runs plug-in code.
- **Plug-in allowlist** (PROJ-21): `checks list` adds one line per plug-in JAR after the checks, `<file>  sha-256:<hex>  <status>` with status `allowed`, `not allowed` or `no allowlist` (JSON: `"pluginJars": [{"file", "entry", "status"}]`), and never fails because of the allowlist; `checks list --verify` and every other command that builds the registry exit `2` with `PLUGIN_NOT_ALLOWED` for unlisted JARs.
- **Output:** results to stdout or to `--out <file>`; diagnostics and logs to stderr, never parsed.
- **Format:** human-readable by default; `--json` gives one JSON document (JCS for artifacts such as bindings). `assess` writes the compact JWS by default; `--decoded` prints the readable payload.
- **Exit codes:**
  - `0` success, also when a report contains failed tests or errors in measurements;
  - `1` `verify-binding` found a mismatch (the output lists every changed, added or removed file);
  - `1` `publish`: the OFC refused a part or the token lacks the publisher role (the OFC's code is printed, PROJ-17);
  - `2` usage error or invalid input (order, configuration, data);
  - `3` internal error.
  - `4` `publish`: the OFC is still unavailable after `--retry-for` (PROJ-17).
- No interactive prompts. Every option also has a configuration-file and environment-variable form for container use (`OFE_…`).

## HTTP API

- Described by the hand-written OpenAPI 3.1 document; served at `/openapi.json`. The document is the contract: an endpoint that is not in it does not exist.
- Resource paths under `/v1/`. JSON bodies, `application/json` unless stated.
- **Jobs are asynchronous:**
  - `POST /v1/jobs` (an order) → `202 Accepted` with `Location: <publicBaseUrl>v1/jobs/{id}` and the job resource;
  - `GET /v1/jobs` → the caller's jobs, newest first, paged with `limit` and an opaque `cursor`;
  - `GET /v1/jobs/{id}` → status `queued | running | succeeded | failed | cancelled`, timestamps, and on success the report id and links;
  - `DELETE /v1/jobs/{id}` → cancels a queued or running job;
  - `GET /v1/jobs/{id}/report` → the compact JWS as `application/vc+jwt`.
  - A job belongs to the subject that created it; other subjects get `404`, never `403`, so that job ids leak nothing.
- **Errors:** RFC 9457 `application/problem+json` with `type`, `title`, `status`, a stable `code` and, for invalid input, `violations` (`code`, `pointer`, `message`). Error text never contains file paths, internal host names, record contents or tokens.
- **Public endpoints:** the issuer JWKS (path from the issuer configuration, default `/.well-known/jwks.json`), `/openapi.json`, `/evidence/{digest}` (only when the OFE hosts evidence), `/livez`, `/readyz`; `/health` with the health token (from `HEALTH_TOKEN_FILE`); `/metrics` when switched on, on its own management port (default `9464`), never on the API port (PROJ-15).
- Limits (request size, number of files, download size) are part of the OpenAPI document and answered with `413` / `422` and a problem code.

## Logs

- `serve` and `runner`: JSON lines on stdout: `ts` (UTC, RFC 3339), `level`, `event` (stable dotted name, e.g. `job.started`, `check.timeout`), the context fields `requestId` and `jobId`, plus the event's fields (e.g. `client`, the subject only), all top-level members. Other commands: readable text lines on stderr, JSON lines with `--log-format json`.
- Every line is an event of the catalogue in `docs/operations.md` (`OfeEvent` in the code); new log lines add an event there first. Levels `ERROR`, `WARN`, `INFO` (default), `DEBUG` (`--log-level`, `OFE_LOG_LEVEL`, `log.level`).
- Exceptions are logged as class names only, never with their messages; library lines (`library.log`) keep only the logger name.
- Never record contents, tokens, key material, URL query strings or credentials. URLs are logged as scheme, host and path.
- Exception (PROJ-11 AC-6): up to 64 KiB of an external check's stderr is logged (`external_check.stderr`) so that check authors can diagnose failures; it never goes into a report. Check authors must not write record contents or secrets to stderr.

## Versioned artifacts

**External check protocol v2 (PROJ-24).** A declaration chooses `…/check-protocol/v1` or `…/check-protocol/v2`; one launcher serves both. v2 equals v1 except: the v2 id in declaration, request and response; the declaration's optional `artifactParameters` (a non-empty list of unique JSON Pointers into `parameters`, `*` matching every array element); the request's `artifacts`, present exactly when the declaration has `artifactParameters`, with entries `{"artifact", "path"}` (absolute path of a read-only copy of the verified bytes in the private directory) or `{"artifact", "available": false}` without a reason, each `ArtifactRef` once, sorted by `id`, then digest value, an empty array when nothing matches. Values at a pointer that are not an `ArtifactRef` are ignored. Artifacts are resolved exactly as `CheckContext.artifact` resolves them for Java checks, so both see the same artifacts as available. Responses are validated and mapped exactly as in v1.

The manifest format (PROJ-4), the external check protocol (PROJ-11; v2 with artifact access, PROJ-24, next to the unchanged v1), the runner protocol (PROJ-14), the OpenAPI document and the published `AssertionDefinition` documents each carry a version. An incompatible change is a new version, never a silent change to an existing one. Pinned artifacts are referenced by digest (`ArtifactRef`).
