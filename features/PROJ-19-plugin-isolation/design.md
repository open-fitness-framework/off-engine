# Design: PROJ-19 Plug-in Isolation: No Plug-in Code in the OFE Process

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- registry
|   +-- PluginManifestFormat      the artifact …/ofe/plugin-manifest/v1 (JSON Schema 2020-12,
|   |                             resources/artifacts/plugin-manifest-v1.schema.json) + ArtifactRef
|   +-- PluginLoading             how plug-in JARs join a registry:
|   |                               MANIFEST_ONLY  read the JAR as a zip, no class loader
|   |                               LOAD_CLASSES   additionally load the classes and compare them
|   |                                              with the manifest
|   +-- PluginJar                 one JAR of the plug-in directory: file name and SHA-256
|   +-- CheckRegistry             builds both ways from the same manifests; definition bytes
|   |                             always come from the manifest paths; the digest covers each
|   |                             plug-in check's JAR SHA-256; knows which definitions need a
|   |                             DefinitionPlugin that is not loaded here ("remote plug-ins")
|   +-- internal/PluginManifests  strict, size-limited zip reading of the manifest and the
|   |                             definition documents (never extracts, never follows nested JARs)
|   +-- internal/ManifestCheck    a registry entry built from a manifest entry; with LOAD_CLASSES
|   |                             it wraps the loaded check (execute, DefinitionPlugin)
|   +-- internal/PluginJars       class loading (unchanged), now only for LOAD_CLASSES
|   +-- internal/GuardedPlugin    wraps every DefinitionPlugin: a throwing plug-in is remembered
|                                 so that its record becomes DEFINITION_PLUGIN_FAILED
+-- execution
|   +-- CheckRunner.Job           one job from `run` to the end of the report: run the checks,
|   |                             optionally `validate` records, then close
|   +-- DefinitionPluginPass      the one place where a record is judged with the DefinitionPlugins
|   |                             (CLI, local mode and runner use it, so records are identical)
|   +-- RecordVerdict             "accepted" or a list of violation codes for one record
+-- report/internal/Assessor      plug-in pass: plug-ins loaded here run here; remote plug-ins are
|                                 sent to the job's runner in one `validate` message
+-- runner
    +-- RunnerProtocol            v3: hello, ping, run, result + validate, validated
    +-- RemoteChecks              keeps the job lock from `run` to `validate`; waits at most
    |                             checkTimeout + 30 s; checks the answer strictly
    +-- RunnerServer              answers `validate` for the job it just ran, in its own thread
    +-- internal/RunnerMessages   strict reading and writing of the six messages

off-engine-cli
+-- ofe plugin-manifest [--ref]   prints the schema or its ArtifactRef
+-- ofe checks list [--verify]    manifests only (JAR SHA-256 shown); --verify loads the classes
+-- ofe serve                     remote runner → MANIFEST_ONLY; local → LOAD_CLASSES + warning
+-- ofe runner / assess           LOAD_CLASSES (assess warns once when plug-in JARs are loaded)
+-- ofe publish / conformance     MANIFEST_ONLY

off-engine-e2e
+-- PluginIsolationIT             canary plug-in, `ofe serve` + `ofe runner` as two processes;
                                  markers carry the process id of the code that wrote them
```

## B) Data Model
A plug-in manifest (`META-INF/ofe/plugin-manifest.json`, at most 1 MiB) has:
- `format`: `https://open-fitness-framework.org/ofe/plugin-manifest/v1`
- `checks`: one entry per check with `id` (absolute URI), `version` and `definitions`; each
  definition has `definition` (id + digest), `path` (the document inside the JAR) and
  `definitionPlugin` (true/false)

The registry digest gains one member per plug-in check: the SHA-256 of its JAR file. Built-in and
external checks are described as before, so a registry without plug-in JARs keeps its digest.

Runner protocol v3, two new messages (both carry `jobId`):
- `validate` (OFE → runner): `subject`, `assessment`, `evidence` (the evidence items, metadata only)
  and `records` (the records whose definition has a remote DefinitionPlugin)
- `validated` (runner → OFE): `records`, each `{id, verdict: "accepted"}` or
  `{id, verdict: "rejected", violations: [codes]}`

Nothing is stored; the OFE keeps no new state.

## C) Technical Decisions
- **The manifest is the source of truth for plug-in JARs in every mode.** The registry is always
  built from manifest entries, so the OFE (manifest only) and the runner (classes loaded) compute
  the same registry and the same digest. Where classes are loaded they only have to agree with the
  manifest; they never add or change anything.
- **Zip reading, not class loading.** The manifest and definition documents are read with the JDK's
  zip reader, with hard size limits, exact entry names (no directory fallbacks, no multi-release
  lookups) and nothing written to disk.
- **Hand-written strict manifest reader** (as for external-check declarations), tested against the
  published schema, because off-core has no public validator for arbitrary schemas.
- **One job lock from `run` to `validate`.** The OFE keeps the runner connection reserved for the
  job until its report is built, so no other job is sent in between.
- **The runner's answer is untrusted.** It may only reject records the OFE asked about; anything
  else (unknown or missing record, malformed message) ends the connection and fails the job.
- **Throwing plug-ins are caught in one place.** A guard around every DefinitionPlugin notes the
  exception class; the record is replaced with `DEFINITION_PLUGIN_FAILED` and the log names the
  check and the exception class, never the message.
- **Built-in checks keep their DefinitionPlugins in the OFE process**, as the spec says.

## D) Dependencies
- No new packages.

## E) Backend Needed?
No new backend. The change lives in the engine, the runner protocol and the CLI.

## F) Operations
- **New dependencies → health check:** none (the runner component already exists)
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none (a library/CLI behaviour change; the CHANGELOG lists the migration)
- New codes `PLUGIN_MANIFEST_INVALID`, `PLUGIN_MANIFEST_MISMATCH`, `DEFINITION_PLUGIN_FAILED` and
  new events `checks.plugins_in_process` and `report.plugin_failed` are documented in
  `docs/operations.md`. OFE and runner must be upgraded together (protocol v3).

## Decision Log
- **Decision:** registry entries for plug-ins are built from the manifest in both modes, with the
  loaded check wrapped behind them | **Alternative:** two separate registry types for OFE and runner |
  **Trade-off:** one code path and an identical digest by construction; the wrapped check object
  is not the plug-in's own class any more (2026-12-07)
- **Decision:** the per-check JAR SHA-256 is a new member only for plug-in checks |
  **Alternative:** a separate list of JAR digests | **Trade-off:** registries without plug-ins keep
  their digest; the digest still changes when any plug-in JAR's bytes change (2026-12-07)
- **Decision:** `validate` runs in the runner on its own thread | **Alternative:** on the connection
  thread | **Trade-off:** pings keep being answered while a slow plug-in runs; the OFE's timeout
  (checkTimeout + 30 s) still bounds the wait (2026-12-07)
- **Decision:** a mismatch between manifest and classes is reported per check with
  `PLUGIN_MANIFEST_MISMATCH`; a check whose class cannot answer its identity stays `INVALID_CHECK`
  | **Alternative:** report everything as a mismatch | **Trade-off:** existing codes keep their
  meaning (2026-12-07)
