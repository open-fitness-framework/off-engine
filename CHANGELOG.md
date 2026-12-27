# Changelog

All notable changes to off-engine (the OFF Engine, OFE) are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
While the OFF specification is a draft, versions stay at `0.x`.

## [Unreleased]

## [0.4.0] - 2026-12-27

### Added
- **CA file for the gateway's JWKS**: `gatewayCaFile` (`OFE_GATEWAY_CA_FILE`, `--gateway-ca-file` on
  `ofe serve`) names a PEM file with extra CA certificates that are trusted, in addition to the
  JDK's, for the gateway JWKS fetch only, so the job API works behind a gateway whose certificate
  comes from an internal CA. Whoever controls such a CA can stand in for the gateway and have the
  OFE accept forged tokens. The file is read once at startup; an invalid one stops `ofe serve` with
  `INVALID_CONFIG` (#114, PROJ-28).
- `ofe serve --help` prints the command's options; until now it was refused as an unknown option
  (PROJ-28).

### Fixed
- `ofe serve` reports a missing or invalid `publicBaseUrl` in the same run as an invalid
  `gatewayJwksUrl` or an incomplete gateway, and no longer adds a misleading `BIND_NOT_ALLOWED`
  about a missing gateway in these cases (PROJ-28).

## [0.3.0] - 2026-12-10

### Changed
- **Breaking: runner protocol v5** (`…/ofe/runner-protocol/v5`): the runner's `hello` also carries
  its `checkParallelism` and `checkTimeout`; the OFE's `hello` is unchanged apart from the protocol
  id. Only the protocol version and the two digests are compared, so different execution settings
  are never a mismatch. An OFE and a runner of different protocol versions do not match
  (`RUNNER_MISMATCH`, `/readyz` 503): **update the OFE and the runner together** (same image).
  `runner.connected` now logs the runner's `parallelism` and `timeoutSeconds` (PROJ-27).

### Fixed
- With the check runner, statements could end as `CHECK_TIMEOUT` in a signed report only because
  of how the `ofe` and runner containers were sized: the OFE computed a job's deadline from its own
  `checkParallelism` and `checkTimeout`, so later rounds in a runner with fewer parallel statements
  (or a longer timeout) got less than their `checkTimeout`. The job deadline and the OFE's waits now
  come from the runner's values; the `ofe` process's own values have no effect on remote jobs, and
  the two services need not have equal values (#97, PROJ-27).
- Check workers ran with the C1 compiler only (`-XX:TieredStopAtLevel=1`), so long CPU-bound
  plug-in checks took 2.7 to 3 times as long in the runner layout as in-process. Workers now run
  with full tiered compilation including C2; all other worker JVM options are unchanged (#98,
  PROJ-27).

## [0.2.1] - 2026-12-09

### Changed
- **Release on the shared release component of factory-pipelines v0.4.0** (PROJ-26). The Maven
  artifacts are staged and checked before the approval and signed only after it, from exactly those
  files; a preflight checks the secrets, the signing key and the Central login before anything goes
  out; a tag `vX.Y.Z-rc.N` runs a publish rehearsal (image `off-engine-rehearsal`, Central validates
  and drops the bundle, pre-release on GitHub). The GitHub Release also carries the image SBOM of each
  platform, each platform's image gets an SBOM attestation, and `X.Y` moves only if no higher patch of
  that line is released. Coordinates, image tags and the other release files are unchanged.
  The release component signs the build provenance and SBOM attestations, so verifying them needs
  `gh attestation verify … --repo open-fitness-framework/off-engine --signer-repo thorsten-reitz/factory-pipelines`
  (README, "Verifying a release").
- To prepare a release, `scripts/release/prepare X.Y.Z` now turns the entries under "Unreleased" into
  the version's section itself.

### Fixed
- A job's publication to the OFC could show `published` (or `failed`) while the `ofc` entry of
  `/health` and the metric `ofe_publications_pending` still counted it as pending. The counters and
  the publication record now change before the job shows the outcome (PROJ-17).

## [0.2.0] - 2026-12-08

### Changed
- **Breaking: every plug-in JAR needs a plug-in manifest** `META-INF/ofe/plugin-manifest.json`
  (plug-in manifest format v1, `ofe plugin-manifest` prints its schema). A JAR without one, or
  with an invalid one, stops startup with `PLUGIN_MANIFEST_INVALID`; classes that do not match
  their manifest stop it with `PLUGIN_MANIFEST_MISMATCH` (PROJ-19).
- With the check runner, the OFE registers plug-in checks from their manifests only and runs no
  plug-in code; the plug-ins' `DefinitionPlugin`s run in the runner (runner protocol v3 with the
  new messages `validate` and `validated`). An OFE and a runner of different versions do not
  match (`RUNNER_MISMATCH`): update both together.
- The registry digest covers the SHA-256 of each plug-in JAR, so it changes for every plug-in
  setup; `ofe checks list` shows each plug-in JAR's SHA-256.
- **Check runner: fresh check workers per job (PROJ-20).** `ofe runner` runs all Java check code
  in new worker processes per job (one for the built-in checks, one per plug-in JAR), never in the
  runner process itself; plug-in JARs are checked against their manifests in short-lived
  verification workers at startup. **The runner container needs more memory:** the runner process
  plus the workers of one job times `checkWorkerMaxHeap` (default 1 GiB); the test environment
  now gives it 3 GiB and 1024 processes, sets the runner's heap through `JAVA_OPTS` and no longer
  mounts a shared `/tmp`. The runner's ready file moved to `run/ofe-runner.ready` on the job volume.
- **Breaking: runner protocol v4** (`…/ofe/runner-protocol/v4`): `result` carries the SHA-256 of
  every evidence file a response references (sealed when the result arrived) and the workers'
  start times; evidence changed after its check reported makes the record `CHECK_OUTPUT_INVALID`
  (`DIGEST_MISMATCH`). An OFE and a runner of different versions do not match
  (`RUNNER_MISMATCH`): update both together.

### Added
- **External check protocol v2 with artifact access (PROJ-24).** A declaration with `protocol`
  `https://open-fitness-framework.org/ofe/check-protocol/v2` may name `artifactParameters`, JSON
  Pointers into `parameters` (`*` for every array element). The OFE resolves the `ArtifactRef`s
  they match from the configured artifact directories exactly as for Java checks (verified, at
  most 16 MiB, nothing downloaded) and hands the process read-only copies in its private
  directory, listed in the request's new `artifacts` (`path`, or `"available": false`). A copy that
  cannot be created makes the record `CHECK_FAILED` (new WARN line
  `external_check.artifact_copy_failed`). `ofe check-protocol --version 2` prints the pinned v2
  schema (`--ref` / `--json` its `ArtifactRef`); `ofe checks list` (and `--json`: `protocol`,
  `protocolVersion`, `artifactParameters`) shows each external check's protocol version and
  pointers. **Protocol v1 stays supported unchanged** and stays the default of
  `ofe check-protocol`; `artifactParameters` in a v1 declaration is `INVALID_DECLARATION`. The
  subcommand `check-protocol` no longer has `-V`; `ofe --version` is unchanged.
- Check setting `checkWorkerMaxHeap` (`OFE_CHECK_WORKER_MAX_HEAP`, `--check-worker-max-heap`,
  bytes, default 1 GiB) for the runner's check workers; log events `runner.worker_started`,
  `runner.worker_stderr`, `runner.worker_failed`, `runner.worker_not_ready`,
  `runner.plugins_verified` and `runner.isolation_degraded` (the host allows ptrace between
  processes of one user: Linux Yama `ptrace_scope` 0 or missing); metric
  `ofe_runner_worker_start_seconds` (PROJ-20).
- `ofe plugin-manifest` (schema or `--ref`) and `ofe checks list --verify` (loads the plug-in
  classes and checks them against their manifests; this runs plug-in code).
- Plug-in allowlist (PROJ-21, non-breaking, opt-in): `pluginAllowlist` / `OFE_PLUGIN_ALLOWLIST` /
  `--plugin-allow` lists the `sha-256:<hex>` digests of the accepted plug-in JARs. With it, every
  unlisted JAR stops startup with the new code `PLUGIN_NOT_ALLOWED` before it is opened, and the
  OFE and the runner use only the checked bytes; an empty allowlist is `INVALID_CONFIG`. The runner
  accepts the setting and needs the same allowlist (or one accepting the same JARs). `ofe checks
  list` shows each JAR's entry and status (`allowed`, `not allowed`, `no allowlist`); get an entry
  there or with `sha256sum`. New WARN lines `checks.allowlist_missing` (`serve` and runner with
  plug-ins but without allowlist) and `checks.allowlist_unused`; `checks.loaded` names the number
  of entries. We recommend an allowlist for `ofe serve` with third-party plug-ins.
- WARN log line `checks.plugins_in_process` when plug-in code runs next to the signing key
  (`ofe assess`, `checks.runner=local`), and the code `DEFINITION_PLUGIN_FAILED` for a
  `DefinitionPlugin` that throws: only its record is replaced, the report is issued.

### Migrating a plug-in built for 0.1.0
1. For each check in the JAR, write one entry in `META-INF/ofe/plugin-manifest.json`: its `id`,
   `version` and, per definition, the `definition` (`ArtifactRef`), the `path` of the definition
   document inside the JAR (the resource `openDefinition` returned) and `definitionPlugin`
   (`true` if `definitionPlugin` returns a plug-in for it). Set `format` to
   `https://open-fitness-framework.org/ofe/plugin-manifest/v1`. Generating the file in the build
   from the check classes keeps it in step with them.
2. Rebuild the JAR and run `ofe checks list --verify --plugin-dir <dir>`: exit 0 means the
   manifest matches the classes.
3. Deploy the same JAR to the `ofe` service and the runner, and update both to this version.

## [0.1.0] - 2026-12-07

The first release: the OFF core of specification `0.3-draft` as an engine with a CLI and an
optional HTTP job API, built on off-core 0.1.0.

### Added
- Snapshot binding with manifest format v1: `ofe bind` and `ofe verify-binding` (including
  `--from-report`, `--from-request` and `--decision`).
- Issuer configuration, software signing keys, JWKS export and key rotation (`ofe keys`).
- The check SPI (`off-engine-spi`), the definition registry, in-process plug-ins, validation of
  every check result, and crashes or timeouts reported as inconclusive, never as failures.
- Assessment orders (including fitness profiles), report building and ES256 signing as VC 2.0
  credentials (`ofe assess`).
- Evidence items in a content-addressed evidence store, with size limits.
- Schema conformity and attribute completeness checks for CSV and GeoPackage data, with their
  assertion definitions and hardened parsers.
- The specification's Appendix A example end to end (`scripts/appendix-a-demo`) and the
  off-conformance issuer adapter (`ofe conformance`).
- External check protocol v1 and the Python reference check `python-attribute-completeness`.
- Snapshot downloads over HTTPS with SSRF controls, a private-host allowlist and the binding
  check before any check runs.
- The HTTP job API (`ofe serve`): OpenAPI 3.1 document, gateway JWT verification, JWKS and
  evidence endpoints.
- The check runner (`ofe runner`): checks run in a separate, network-less container behind a
  Unix socket on the job volume.
- Health endpoints `/livez`, `/readyz` and `/health` with the components `signing-key`,
  `storage`, `runner`, `gateway-jwks` and `ofc`.
- Structured JSON logs and Prometheus metrics on a management port.
- Publishing reports and evidence to the off-catalogue (`ofe publish`, and after every job of
  `ofe serve`).
- Publishing the OFE's own artifacts to the off-catalogue (manifest format, method document,
  shipped definitions, check configuration) at every start of `ofe serve` and with
  `ofe publish --artifacts`; nothing is sent when an id already holds other content.
- Release: signed Maven modules on Maven Central, the runnable JAR and the Python reference
  check on GitHub Releases, and a multi-platform image (`linux/amd64`, `linux/arm64`) on GHCR,
  each with checksums, SBOMs and build provenance.
