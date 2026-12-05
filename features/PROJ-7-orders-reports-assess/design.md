# Design: PROJ-7 Assessment Orders, Report Building and Signing (`assess`)

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- OffEngine                 façade: bind, verifyBinding, manifestFormat (as before) and new
|                             orderFormat(), method(), assess(order) / assess(order, profileBytes)
|                             An engine that can assess is built once at startup with everything it needs
|                             (registry, execution settings, issuer, signing key, check configuration,
|                             artifact directories, clock, id generator, work directory).
+-- OfeCode                   new codes: BINDING_MISMATCH, ARTIFACT_NOT_FOUND, PROFILE_ID_MISMATCH,
|                             CONFLICTING_MEMBERS, INVALID_CORRECTS, UNKNOWN_CHECK_IN_CONFIGURATION
|                             (DIGEST_MISMATCH and UNSUPPORTED_EXTENSION are off-core's and passed through)
+-- order
|   +-- OrderFormat           the order format v1 artifact (JSON Schema 2020-12, $id …/ofe/order/v1) + ArtifactRef
|   +-- Order                 the parsed order: snapshot, profile ref or statements, optional corrects;
|   |                         read(bytes, base folder) / read(JSON, base folder) with violations + JSON Pointers
|   +-- OrderSnapshot         binding or the three ids, data location, optional manifest location
|   +-- OrderStatement        id, definition ArtifactRef, parameters
+-- report
|   +-- MethodDocument        the method artifact (…/ofe/method/v1) + ArtifactRef; it pins the manifest format
|   +-- CheckConfiguration    the pinned instance check configuration: id, digest, one entry per check id
|   +-- ArtifactDirectories   the configured local profile sources (index or content-addressed), opened at startup
|   +-- internal: profile resolution, report builder (records, assessment, envelope),
|                 definition plug-in pass, final validation, signing + self-verification
+-- config                    two new settings: artifactDirectories, checkConfiguration

off-engine-cli (picocli, only translates)
+-- ofe order-format [--ref] [--out]
+-- ofe method [--ref] [--out]
+-- ofe assess  --order <file> | shortcuts (--profile <ref JSON> / --profile-file <file>, --data, --binding,
|               --manifest, --asset-id, --representation-id, --snapshot-id)
|               --out <file>, --decoded, --json  + every configuration option
+-- ofe serve   also pins the check configuration and opens the artifact directories at startup
```

## B) Data Model
**Order (format v1).** A JSON object with exactly these members:
- `format`: the order format id `https://open-fitness-framework.org/ofe/order/v1`.
- `snapshot`: either `binding` (an asset binding, §4.4) or all three of `assetId`, `representationId`, `snapshotId`; always `location` = `{"path": …}`; optionally `manifest` = `{"path": …}` (only with a `manifest` binding). Relative paths in an order file are resolved against the folder of the order file; paths from CLI shortcuts against the working directory.
- exactly one of `profile` (an `ArtifactRef`) or `statements` (non-empty array of `{id, definition, parameters}`).
- optionally `corrects` (HTTPS URI).

Problems are returned with off-core's codes where they fit (`MISSING_MEMBER`, `UNKNOWN_MEMBER`, `WRONG_JSON_TYPE`, `EMPTY_ARRAY`, `INVALID_URI`, `INVALID_VALUE` for another `format`, `ArtifactRef` / `AssetBinding` codes) and `CONFLICTING_MEMBERS` for both `profile` and `statements`, or a binding together with the ids; all with JSON Pointers into the order.

**Check configuration file** (decided by the human in #35, option A): `{"id": <absolute URI>, "checks": {"<check id>": {…JSON object…}}}`. `id` is required and an absolute URI; `checks` is required and an object of objects; no other member. Any violation → `INVALID_CONFIG`; a check id that is not registered → `UNKNOWN_CHECK_IN_CONFIGURATION`. Pinned at startup: `assessment.configuration` = `{"id": <file id>, "digest": SHA-256 of the exact file bytes}`. Each check receives only its own entry.

**Artifact directories.** Each configured directory is an index directory (`artifacts.json`, off-core's `LocalDirectoryResolver`) or a content-addressed directory (`sha-256/<hex>`, off-core's `ContentAddressedResolver`); a missing directory or one with neither layout fails startup (`INVALID_CONFIG`). They are asked in the configured order; the profile file given on the CLI is asked first.

**Method document** (`…/ofe/method/v1`, JSON, bytes fixed for v1): name, how statements are executed (one record per statement, in order, registered checks only, exact definition match), that the snapshot is verified against its binding (or bound) before any check runs, the manifest format as `ArtifactRef`, and the failure semantics of PROJ-6 (`CHECK_FAILED`, `CHECK_TIMEOUT`, `CHECK_OUTPUT_INVALID`, `NO_CHECK`).

**The issued report** (returned by the engine): off-core's `IssuedReport` — JWS bytes, the credential and the `ArtifactRef` of the JWS (`id` = report id, digest = SHA-256 of the JWS bytes).

Stored in: nothing persistent. The engine runs the checks in a fresh work directory (below the configured work directory, default the system temp folder) and deletes it at the end; the CLI writes the JWS where it is told.

## C) Technical Decisions
- **Order of the steps (everything that can reject comes first):** read order → check `corrects` and draw the report id → resolve and check the profile → verify (or create) the binding → check statements and parameters (PROJ-6 validation) → run checks → build the body → definition plug-in pass → full validation → sign → verify the JWS → return. Steps before "run checks" give violations (exit 2); after it, only an internal error (exit 3) can stop the report.
- **One reader for both entry points.** The CLI shortcuts build the same JSON order and pass it through the same reader as an order file, so both give the same report (AC-5). The HTTP service (PROJ-13) will call the same `assess`.
- **Profiles only from local sources, checked by digest** through off-core's `VerifiedResolution` (16 MiB limit): not found → `ARTIFACT_NOT_FOUND`, wrong digest → `DIGEST_MISMATCH`. `--profile-file` alone pins the file itself (`id` from the profile, digest of its bytes); together with `--profile` the file must match that digest (EC-7). A profile whose `id` differs from the reference's `id` is refused (`PROFILE_ID_MISMATCH`). The profile must parse strictly with off-core, which also refuses `requiredExtensions` (`UNSUPPORTED_EXTENSION`).
- **Records copied, condition never read.** Record id = requirement id, `definition` and `parameters` copied verbatim from the statement. A definition without a registered check has no document to take the kind from, and reading the condition is forbidden, so such a record is always a `test` record with `earl:untested` and `NO_CHECK` (for profiles and for statement lists). An evaluator treats `earl:untested` and `notExecuted` the same (not executed), so nothing changes for a decision. If such a definition is actually a measurement, evaluators exclude the record for the kind mismatch; it carries no value either way (confirmed by the human in #35).
- **Binding mismatch lists the differences** as one `BINDING_MISMATCH` violation per changed, added or removed path (with a manifest), or one violation for the whole snapshot (digest only, EC-3).
- **The check's file list** comes from the manifest (given or created); for a binding verified without a manifest, from the same directory scan the verification used.
- **Assessment:** `method` = the method `ArtifactRef`; `mode` `earl:automatic`; `id` = `<issuer>/runs/<UUIDv7>` from the injected generator; `operator` from the configuration; `startedAt` / `endedAt` = clock before the first and after the last check, cut to whole seconds (OFF timestamps have no fractions); `tools` = the OFE (`https://open-fitness-framework.org/ofe` with the engine version, taken from the build) plus every registered check that produced at least one record (also a replaced record), with the check id as the tool id (check ids are absolute URIs, enforced by the registry with `INVALID_CHECK`) and the check's version, sorted by id, and no other; `configuration` only with a check configuration.
- **Envelope from PROJ-5:** issuer, report id, `issuedAt` = `validFrom` (signing time, whole seconds), `validUntil` from `validFor`; `scope` whole, `coverage` complete, `subject` = the binding; `credentialSubject.id` = `snapshotId` (off-core enforces it).
- **`corrects`:** HTTPS, starts with this issuer's `reportIdBase`, differs from the new report id; otherwise `INVALID_CORRECTS` before any check runs. The report id is drawn before the checks run so that this check can happen early; the signing time is taken at signing.
- **Evidence until PROJ-8:** reports carry `"evidence": []`; evidence references a check returns are not written into records (they would point to missing items), and the work directory with all files is deleted.
- **Definition plug-in pass (AC-22):** once, on the body with the real context (subject, assessment, evidence items), through the registry's set with plug-ins. A rejected record is replaced exactly like PROJ-6 AC-17 (`earl:cantTell`/`EXECUTION_ERROR` or `executionStatus: error`, `CHECK_OUTPUT_INVALID` with the violation codes, none of the check's output kept); evidence only it referenced is dropped; the body is rebuilt and the report still issued. A plug-in that throws counts as a rejection (off-core reports `PLUGIN_FAILURE`).
- **Final validation (AC-16):** the body and the credential are built with off-core's validating builders; every record is checked again against its definition with plug-ins; with a profile, exactly one record per requirement with equal `definition` and `parameters`. Any failure → nothing is signed, internal error (exit 3), logged with codes only.
- **Sign and self-verify (AC-17):** off-core's `ReportIssuer` with the configured key; the JWS is verified with off-core's `ReportVerifier` against the public key of that key, and the verified credential must equal the issued one; otherwise exit 3.
- **CLI output:** JWS bytes to `--out` or stdout; `--decoded` prints the signed payload (the credential, JCS) instead; a short summary on stderr, with `--json` as one JSON document (report id, `ArtifactRef` of the JWS, record count per outcome / execution status, using the specification's names). No verdict wording. Exit 0 whenever a report was issued.
- **Configuration:** `artifactDirectories` (`OFE_ARTIFACT_DIRS`, list separated by the platform path separator; `--artifact-dir`, repeatable; in YAML a list or one string, relative paths against the file's folder) and `checkConfiguration` (`OFE_CHECK_CONFIGURATION_FILE`, `--check-configuration`), loaded like the PROJ-5/6 settings and shown by `ofe config show`. A missing signing key or issuer stops `assess` with exit 2 before anything runs (EC-5).
- **Logs:** `assess.started`, `assess.issued` (report id, record count), `assess.rejected` (codes), `report.plugin_rejected` (record id, check, codes), never record contents.

## D) Dependencies
- No new packages. The engine version for the OFE tool comes from a resource filtered by Maven at build time.

## E) Backend Needed?
No server logic in this feature beyond `serve` pinning the check configuration and opening the artifact directories at startup. The job API that calls `assess` is PROJ-13.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none written by the OFE. Two new read-only inputs are documented in `docs/operations.md` section 3: the artifact directories (profiles) and the check configuration file, both provided by the deployment.
- **New secrets (names only):** none.
- **Feature flag:** none (CLI and library feature).

## Decision Log
- **Check configuration names itself (`id` + `checks`)** | **Alternative:** separate id setting, or an id derived from the digest | **Trade-off:** one more required member in the file, but self-describing like other pinned OFF documents (human's answer in #35, 2026-12-05)
- **Unregistered definitions always give `test` / `earl:untested`** | **Alternative:** take the kind from the requirement's condition | **Trade-off:** a metric without a check shows `earl:untested` instead of `notExecuted`, but the OFE never reads `condition` and statement lists have no condition at all (2026-12-05)
- **`CONFLICTING_MEMBERS` as an own code** | **Alternative:** `INVALID_VALUE` | **Trade-off:** one more code, but "both profile and statements" is a different mistake than a wrong value (2026-12-05)
- **`PROFILE_ID_MISMATCH`** | **Alternative:** accept any profile with the right digest | **Trade-off:** one more code, but an `ArtifactRef` whose `id` does not name the document would make the report claim a profile it does not have (2026-12-05)
- **Report id drawn before the checks** | **Alternative:** draw it at signing | **Trade-off:** none for consumers (it is still unique and time-sorted); allows rejecting a bad `corrects` before any check runs (2026-12-05)
- **Evidence references dropped until PROJ-8** | **Alternative:** keep them | **Trade-off:** keeping them would make every report with evidence invalid (`UNRESOLVED_EVIDENCE_REF`) (2026-12-05)
- **Check ids must be absolute URIs; the tool id is the check id** | **Alternative:** wrap free-text ids as `urn:x-ofe-check:<id>`, or map them under the OFF namespace | **Trade-off:** third-party checks must pick a URI, but trust policies can match tools by URI and nothing unresolvable ends up in reports. The registry refuses any other id at startup with `INVALID_CHECK`, naming the check and its source (built-in, plug-in JAR or external check directory); the SPI Javadoc example becomes `https://example.org/checks/topology` (human's answer in #35, 2026-12-05)
- **`earl:untested` for definitions without a check confirmed** (human's answer in #35, 2026-12-05). If such a definition is actually a measurement, evaluators exclude the record for the kind mismatch; it carries no value either way.
- **Final validation of a replaced record uses the generic checks only** | **Alternative:** run its plug-in again | **Trade-off:** a replaced record carries no check output, so the plug-in already judged that output; running it again on `cantTell` / `error` could only turn a plug-in quirk into an internal error and cost the whole report (2026-12-05)
- **`ofe assess --corrects <uri>`** as a shortcut option next to the id options | **Alternative:** `corrects` only in order files | **Trade-off:** one more option, but every order member then has a shortcut (2026-12-05)
- **Appendix A test fixtures** (profile A.1 and its two definitions) are copied byte for byte from the specification repository into the core test resources; the profile pins the definitions by these bytes (2026-12-05)
