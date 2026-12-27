# Architecture: off-engine (OFF Engine, OFE)

**As of:** commit `a66ce5e` on `main`, 2026-12-10

This document describes the system as it is on the default branch, not plans. It stays at about 300 lines; a topic that needs more room gets its own file under `docs/` and a link. Decisions that bind later features are in [decisions/](decisions/); decisions of a single feature are in its `design.md`. Maintained with `/document-architecture`: running it again checks this document against the code.

## 1. Context

The OFE is the evidence producer of the Open Fitness Framework (OFF) reference implementation: it binds data snapshots, runs the fitness checks an assessment order asks for and issues signed fitness reports (VC 2.0, ES256 JWS). It never reads thresholds and never decides fitness. It is used as a CLI (`ofe`), as an embedded Java engine (`off-engine-core`), and as an HTTP job service (`ofe serve` with a separate check runner `ofe runner`). This repo delivers a runnable JAR, an OCI image and Maven modules; it deploys nothing.

```mermaid
flowchart LR
  publisher["Data publishers, assessment providers"] --> ofe["OFE (this repo)"]
  checkauthor["Check authors"] -->|"plug-ins, external checks"| ofe
  gateway["Gateway (OIDC)"] -->|"signed JWT"| ofe
  ofe -->|"HTTPS downloads"| data["Snapshot hosts"]
  ofe -->|"reports, evidence, artifacts"| ofc["OFC (off-catalogue)"]
  ofe -.->|"library"| offcore["off-core"]
  ova["OVA (off-evaluator)"] -->|"reads reports"| ofc
  conformance["off-conformance"] -->|"tests issuer adapter"| ofe
```

| Neighbour | Relation | Repo / link |
|---|---|---|
| off-specification | the OFE implements `0.3-draft`; ambiguities become issues there | open-fitness-framework/off-specification |
| off-core | shared library: model, strict JSON, JCS, digests, `Signer`, report building and verification; released versions only | open-fitness-framework/off-core |
| off-catalogue (OFC) | the OFE publishes reports, evidence and its own artifacts to it (`publish`) | open-fitness-framework/off-catalogue |
| off-evaluator (OVA) | decides fitness from OFE reports; never called by the OFE | open-fitness-framework/off-evaluator |
| off-conformance | CI runs its pinned release against `ofe conformance` (class `core-issuer`) | open-fitness-framework/off-conformance |
| Gateway | authenticates users (OIDC) and forwards a signed JWT; the OFE only verifies it | off-gateway (not published yet; will be in the wetransform organisation) |
| Combined deployment | runs OFE, OFC and OVA (open source, without the gateway and the full portal); owns environments, secrets, backups, monitoring | open-fitness-framework/off-deploy |

## 2. Building blocks

```mermaid
flowchart TD
  cli["off-engine-cli"] --> server["off-engine-server"]
  cli --> checks["off-engine-checks"]
  cli --> core["off-engine-core"]
  server --> core
  core --> spi["off-engine-spi"]
  checks --> spi
  e2e["off-engine-e2e (tests)"] -.-> cli
```

An arrow means "may depend on". A dependency that is not drawn is not allowed. All modules also use off-core.

| Building block | Path | Responsible for | Public part | May depend on |
|---|---|---|---|---|
| SPI | `off-engine-spi/` | check SPI for third-party plug-ins (`Check`, `CheckContext`, results, evidence files) and the external check protocol versions | package `…engine.spi` | off-core |
| Engine | `off-engine-core/` | the engine: binding, orders, check registry, check execution, runner protocol and check workers, evidence, keys, report signing, downloads, OFC publishing; no HTTP server, no CLI | façade `OffEngine` and every package not ending in `.internal` | SPI, off-core |
| First checks | `off-engine-checks/` | schema conformity and attribute completeness for CSV and GeoPackage, with their definitions; registered through `META-INF/services` | `…engine.checks`, `.schema`, `.completeness` | SPI, off-core |
| HTTP adapter | `off-engine-server/` | Javalin routes, gateway JWT, problem details, OpenAPI, the job service (queue, in-memory job store, report store), health and `/metrics` | `…engine.server` (`OfeServer`, `ServerConfig`, `HealthSetup`) | Engine |
| CLI | `off-engine-cli/` | picocli commands, wiring of `serve` and `runner`, JSON log encoder, the runnable JAR | `…engine.cli.Ofe` (main class) | Engine, HTTP adapter, First checks |
| E2E tests | `off-engine-e2e/` | end-to-end tests against `BASE_URL` and the Appendix A test with the runnable JAR; not published | – | CLI (build order only) |
| Reference external check | `checks/python-attribute-completeness/` | attribute completeness in Python over the external check protocol (uv project) | `check.json` | – |
| Release scripts | `scripts/release/`, `.github/workflows/`, `Dockerfile` | the project's own release steps on the factory-pipelines release component; image build | – | – |

**Engine packages** (`off-engine-core`, base `…engine`):

| Package | Responsible for |
|---|---|
| (root) | façade `OffEngine` and shared types (`Checked`, `OfeCode`, `Problem`, `EngineValidation`) |
| `binding` | snapshot binding, manifest format v1, `verifyBinding` |
| `order` | the OFE's order format |
| `config` | configuration: YAML file, then `OFE_…` variables, then options (`ConfigLoader`, `ConfigKey`) |
| `registry` | `CheckRegistry`: built-ins via `ServiceLoader`, plug-in JARs and manifests, allowlist, registry digest |
| `execution` | statement → validated record (`CheckExecutor`, `LocalChecks`, `DefinitionPluginPass`) |
| `runner` | runner protocol v5 (`RunnerServer`, `RemoteChecks`, `JobVolume`) and external checks (`ExternalCheck`, `internal/Launcher`) |
| `runner.worker` | fresh worker JVMs per job and source (`WorkerProcess`, `WorkerMain`, `VerificationWorkers`) |
| `evidence` | write-once, content-addressed `EvidenceStore`, size limits |
| `keys` | signing key, key history, rotation, JWKS (`KeyStore`) |
| `report` | method document, check configuration, `ReportSigning`; `internal/Assessor` runs an assessment |
| `download` | HTTPS snapshot downloads with SSRF controls and limits |
| `publish` | publishing to the OFC (`Publisher`, `Publications`, `internal/OfcClient`) |
| `events` | event catalogue `OfeEvent`, `LogContext`, `EventListener` for metrics |

**Rules:**
- The Engine knows neither HTTP server nor picocli; adapters only translate between their protocol and the engine API. Logic that the CLI and `serve` share lives in the Engine, which may act as an HTTP client ([PROJ-17](decisions/PROJ-17-shared-logic-in-core-core-is-http-client-only.md), [PROJ-12](decisions/PROJ-12-client-urls-only-via-pinned-download-client.md)). Enforced by the Engine's `pom.xml` (no Javalin, no picocli).
- The runner only runs checks; the OFE alone builds records, checks evidence seals and signs ([PROJ-14](decisions/PROJ-14-runner-answers-untrusted-ofe-judges.md)).
- Implementation packages end in `.internal`; no module imports another module's `.internal` package. There are no `module-info.java` files: the build runs on the class path, so the rule is a convention, not enforced. It holds between modules only: inside a module, packages may use each other's `.internal` code (the Engine's `report/internal/Assessor` does), and `.internal` marks what is not published API.
- The SPI and First checks use no network or process APIs (`java.net`, sockets, `ProcessBuilder`, `Runtime.exec`). Enforced by forbidden-apis in `off-engine-checks/pom.xml` (`src/build/forbidden-apis.txt`) only; the SPI has no forbidden-apis run.
- When the OFE serves HTTP, check code runs only in the runner process (`checks.runner=remote`, the default of `serve`); `serve` reads plug-in manifests and never loads plug-in classes. `checks.runner=local` and the CLI run checks in-process and log `checks.plugins_in_process`.
- In the runner, check `execute` runs only in fresh worker JVMs per job and source (built-ins, each plug-in JAR), started from the same image and class path; the long-lived runner process loads no check class (built-ins included: see section 9).

## 3. Key flows

### 3.1 `ofe assess` (CLI, checks in-process)

`AssessCommand` loads configuration and the registry with plug-in classes, builds `OffEngine`, and writes the signed report. Files: `cli/AssessCommand.java`, `report/internal/Assessor.java`, `execution/CheckExecutor.java`, `evidence/EvidenceStore.java`, `report/ReportSigning.java`.

```mermaid
sequenceDiagram
  participant u as Operator
  participant cli as AssessCommand
  participant eng as OffEngine / Assessor
  participant ex as CheckExecutor
  participant ev as EvidenceStore
  u->>cli: ofe assess --profile-file … --data … --binding …
  cli->>eng: assess(order, snapshot)
  eng->>eng: check binding of the snapshot
  eng->>ex: run each statement (Java check or external program)
  ex-->>eng: validated records (crash or timeout = cantTell)
  eng->>ev: store evidence (content-addressed)
  eng->>eng: build report, sign with Signer (off-core)
  eng-->>cli: report JWS
  cli-->>u: report.jws
```

### 3.2 HTTP job with the runner

A client submits an order; the job service downloads the snapshot onto the job volume and hands check execution to the runner, which runs it in fresh workers; the OFE validates, signs, stores and publishes. Files: `server/internal/ServiceRoutes.java`, `server/internal/JobService.java`, `server/internal/EngineJobRunner.java`, `runner/RemoteChecks.java`, `runner/RunnerServer.java`, `runner/worker/WorkerJob.java`, `server/internal/ReportStore.java`, `publish/Publications.java`.

```mermaid
sequenceDiagram
  participant c as Client via gateway
  participant s as ServiceRoutes / JobService
  participant e as Engine (Assessor)
  participant r as Runner
  participant w as Check workers
  participant o as OFC
  c->>s: POST /v1/jobs (JWT)
  s-->>c: 202 job id
  s->>e: run job (virtual thread)
  e->>e: download snapshot to job volume, check binding
  e->>r: run (Unix socket, runner protocol v5)
  r->>w: start one worker JVM per source
  w-->>r: raw results, evidence files
  r-->>e: result (with evidence SHA-256)
  e->>r: validate (DefinitionPlugins)
  r-->>e: validated
  e->>e: validate records, sign report
  e->>s: report, evidence
  s->>o: publish report and evidence (if configured)
  c->>s: GET /v1/jobs/{id}/report
```

### 3.3 `ofe runner` startup

`RunnerCommand` loads settings (only check settings are allowed), wipes leftovers, builds the registry from manifests, captures plug-in JAR bytes, verifies each plug-in JAR against its manifest in a short-lived verification worker, then opens `run/runner.sock` and writes the ready file. Files: `cli/RunnerCommand.java`, `runner/worker/PluginBytes.java`, `runner/worker/VerificationWorkers.java`, `runner/RunnerHello.java`, `runner/RunnerServer.java`, `runner/RunnerProbe.java`. A mismatch stops the runner (`PLUGIN_MANIFEST_MISMATCH`), and the OFE stays not ready until both `hello`s match.

## 4. Data and state

| What | Where | Owner (writes) | Read by |
|---|---|---|---|
| Issued reports | `<data>/reports/<sha256>.jws` (`OFE_DATA_DIR`, default `/var/lib/ofe/data`) | HTTP adapter (`ReportStore`) | job API |
| Evidence | `<data>/evidence/<sha256>` + `.json` sidecar, write-once | Engine (`EvidenceStore`) | evidence endpoint, OFC publishing |
| Publication records | `<data>/publications/<sha256>.json` | Engine (`PublicationRecords`) | `Publications` on start (resume) |
| Signing key, key history | `OFE_SIGNING_KEY_FILE`, `OFE_KEY_HISTORY_FILE` | Engine (`KeyStore`, CLI `keys` commands) | report signing, JWKS |
| Job directories | `<jobs>/<jobId>/` (`in/`, `out/`, `artifacts/`; `OFE_JOB_DIR`, default `/var/lib/ofe/jobs`), deleted at job end | Engine (`JobVolume`, `SnapshotDownloader`, `ArtifactCopies`) | runner, check workers |
| Runner socket and state | `<jobs>/run/runner.sock`, `run/ofe-runner.ready`, plug-in byte copies | Engine (`RunnerServer`, `RunnerProbe`, `PluginBytes`), run by the runner | OFE (`RemoteChecks`), probe |
| Jobs | memory (`InMemoryJobStore`), 24 h retention (`OFE_JOB_RETENTION`) | HTTP adapter (`JobService`) | job API |
| Gateway JWKS, health results | memory caches | HTTP adapter (`GatewayJwks`, health) | JWT verification, `/health` |
| Plug-ins, external checks, artifacts, check configuration | read-only directories and file (`OFE_PLUGIN_DIR`, `OFE_EXTERNAL_CHECKS_DIR`, `OFE_ARTIFACT_DIRS`, `OFE_CHECK_CONFIGURATION_FILE`) | the deployment | registry, runner |

No database. What the combined deployment must back up, and the permissions of the job volume: [operations.md](operations.md) section 3.

## 5. Interfaces

### Provided

| Interface | Kind | For whom | Defined in |
|---|---|---|---|
| Job API `POST/GET /v1/jobs`, `GET/DELETE /v1/jobs/{id}`, `GET /v1/jobs/{id}/report` | HTTP API (OpenAPI 3.1, document 0.6.0), problem details | clients behind the gateway | `off-engine-server/src/main/resources/openapi/openapi.yaml`, `ServiceRoutes.java` |
| `/.well-known/jwks.json` (also at the issuer path), evidence `GET <prefix>{sha256}` | HTTP, public | report verifiers, evaluators | `ServiceRoutes.java` |
| `/livez`, `/readyz`, `/health` (token from `HEALTH_TOKEN_FILE`); `/metrics` on the management port (9464) | HTTP for operators | combined deployment | `ServiceRoutes.java`, `ManagementServer.java` |
| `ofe` commands: bind, verify-binding, assess, publish, keys, checks list, serve, runner, conformance, manifest-format, plugin-manifest, check-protocol, order-format, method, config show, version | CLI | operators, release pipelines, off-conformance | `off-engine-cli/…/cli/Ofe.java` |
| `OffEngine` (`bind`, `verifyBinding`, `assess`, `validate`, `manifestFormat`, `orderFormat`, `method`) | Java API (Maven Central) | embedding applications | `off-engine-core/…/engine/OffEngine.java` |
| Check SPI and plug-in manifest v1 (`META-INF/ofe/plugin-manifest.json`) | Java API, file format | check authors | `off-engine-spi`, `ofe plugin-manifest` |
| External check protocol v1 and v2 | JSON protocol over a process's standard streams | check authors (any language) | `ExternalCheckProtocol.java`, `ofe check-protocol` |
| Manifest format v1, order format, method document, definitions | versioned artifacts | consumers, OFC | `off-engine-core/src/main/resources/artifacts/`, `off-engine-checks/src/main/resources/artifacts/` |
| Runner protocol v5 | JSON lines over a Unix socket; OFE and runner of the same image only | internal | `runner/RunnerProtocol.java`, [operations.md](operations.md) section 1 |
| JSON log lines with event names | logs | combined deployment | `events/OfeEvent.java`, [operations.md](operations.md) section 5 |

### Consumed

| Interface | Kind | Used by | What for |
|---|---|---|---|
| off-core | library (Maven Central, released versions only) | all modules | model, JSON, digests, `Signer`, report building and verification |
| Gateway JWKS | HTTPS | HTTP adapter (`GatewayJwks`) | verifying gateway JWTs |
| OFC `v1/publisher`, `v1/reports`, `v1/artifacts`, `v1/definitions` | HTTPS API | Engine (`publish/internal/OfcClient`) | publishing reports, evidence and artifacts |
| Snapshot URLs | HTTPS | Engine (`download/internal/HttpsFetcher`) | downloading snapshots |
| Javalin 7, picocli, Jackson 3, networknt json-schema-validator, FastCSV, sqlite-jdbc, Logback, Prometheus client | libraries | adapters, First checks | see [stack.md](stack.md) |
| `java` (workers), external check programs under `setsid` and `prlimit`, `ipcrm` | programs | runner | check isolation and cleanup |

## 6. Cross-cutting

- **Errors:** RFC 9457 problem details with `type` `https://open-fitness-framework.org/ofe/problems/<CODE>`, `code` and `violations` (`ServiceRoutes.java`); engine codes in `OfeCode`, results as `Checked`. A crashing or timed-out check is `earl:cantTell` / EXECUTION_ERROR, never `earl:failed`; invalid check output is never signed.
- **Logging:** JSON lines through the project's own Logback encoder (`cli/logging/JsonLineEncoder`), named events from `OfeEvent`, MDC via `LogContext`. No record contents, tokens, key material or URL query strings in logs.
- **Security:** no login in the OFE; gateway JWT (ES256, RS256) and job ownership by subject; without a gateway the job API binds to loopback. Downloads HTTPS only with private-host blocking; hardened parsers; plug-in allowlist by JAR SHA-256 (`pluginAllowlist`); the runner has no network and no secrets. Secrets come from files, never environment variables (`HEALTH_TOKEN_FILE`, `OFE_SIGNING_KEY_FILE`).
- **Configuration:** `config/ConfigLoader` (YAML file `OFE_CONFIG`, then `OFE_…` variables, then CLI options; about 50 keys in `ConfigKey`); the runner accepts only check settings (`RUNNER_CONFIG_NOT_ALLOWED`).
- **Testing:** JUnit 5 + AssertJ per module; JaCoCo gates (SPI, Engine, First checks 90 % line / 85 % branch; HTTP adapter 85/80; CLI 60/50); OpenAPI contract tests; OFC contract test; E2E against the built image; off-conformance in CI. `Clock` and ids are injected (`Ofe.java`), with known gaps (section 9).

## 7. Deployment

See [operations.md](operations.md): this repo delivers the JAR, the image (`ofe serve` and `ofe runner` from one image) and Maven modules; the combined deployment runs them. Releases: [operations.md](operations.md) section 10.

## 8. Decisions

| Record | Decision | Status |
|---|---|---|
| [PROJ-19-registry-digest-contents](decisions/PROJ-19-registry-digest-contents.md) | the registry digest covers id, version, definitions and, for plug-ins only, the JAR SHA-256; additions keep existing digests | in force |
| [PROJ-17-shared-logic-in-core-core-is-http-client-only](decisions/PROJ-17-shared-logic-in-core-core-is-http-client-only.md) | shared logic lives in the Engine, which may be an HTTP client but never a server | in force |
| [PROJ-14-runner-answers-untrusted-ofe-judges](decisions/PROJ-14-runner-answers-untrusted-ofe-judges.md) | the runner only runs checks; the OFE alone builds records, checks seals and signs | in force |
| [PROJ-11-strict-hand-written-readers](decisions/PROJ-11-strict-hand-written-readers.md) | versioned JSON is read by hand-written strict readers; no schema validator outside First checks | in force |
| [PROJ-12-client-urls-only-via-pinned-download-client](decisions/PROJ-12-client-urls-only-via-pinned-download-client.md) | URLs from orders go only through `HttpsFetcher`; `HttpClient` only for configured hosts | in force |
| [PROJ-8-report-size-assumes-fixed-length-es256](decisions/PROJ-8-report-size-assumes-fixed-length-es256.md) | report size is checked before signing; every `Signer` gives fixed-length ES256 | in force |
| [PROJ-8-config-sizes-in-bytes-durations-iso8601](decisions/PROJ-8-config-sizes-in-bytes-durations-iso8601.md) | size settings in bytes, duration settings ISO 8601 | in force |
| [PROJ-7-check-ids-are-absolute-uris](decisions/PROJ-7-check-ids-are-absolute-uris.md) | check ids are absolute URIs and the tool id in reports | in force |
| [PROJ-7-condition-never-read](decisions/PROJ-7-condition-never-read.md) | the OFE never reads a requirement's `condition` | in force |
| [PROJ-5-central-configuration-keys](decisions/PROJ-5-central-configuration-keys.md) | every setting is a `ConfigKey` read through `ConfigLoader` | in force |

_Stack choices: [stack.md](stack.md). Operations choices: [operations.md](operations.md)._

## 9. Known debt

| Debt or risk | Where | Why accepted | Since |
|---|---|---|---|
| The long-lived runner and `serve` instantiate the two built-in checks to build the registry, against the rule in section 2 (their `execute` runs only in workers) | `cli/RunnerCommand.java:158` → `registry/CheckRegistry.java:142` (`ServiceLoader`) | not decided; first-party code, so low risk, but the runner process is a sandbox boundary | PROJ-20 |
| `PORT`, `OFE_DATA_DIR` and `OFE_JOB_DIR` are read from the environment only, not as `ConfigKey`s, against [PROJ-5-central-configuration-keys](decisions/PROJ-5-central-configuration-keys.md) | `server/ServerConfig.java:20-26`, `cli/RunnerCommand.java:73` | not decided | PROJ-13 |
| `JobStore` is an interface but hard-wired to `InMemoryJobStore` | `server/internal/JobService.java:91` | one OFE instance, no database (PRD non-goal) | PROJ-13 |
| `Clock` and randomness bypass injection in a few places | `cli/PublishCommand.java:176`, `runner/ExternalCheck.java:246`, `runner/worker/WorkerJob.java:83`, `events/LogContext.java:50` | not accepted: to fix (tests of publishing timing and external-check run times depend on the wall clock; report times and ids are injected) | – |
| The SPI's "no network or process APIs" rule has no forbidden-apis run; ArchUnit is managed in the parent POM but unused | `off-engine-spi/pom.xml`, `pom.xml:214` | – | – |
| The TLS trust set-up (JDK's CAs plus extra ones) and the reading of a CA file exist three times | `download/internal/HttpsFetcher.java`, `publish/internal/OfcClient.java` with their settings, `server/internal/GatewayCaFile.java` | a shared helper would be public API of the Engine and change the downloads' and the OFC's code; the file rules differ | PROJ-28 |
| Workers of one job run as the same OS user: an evidence file changed before its statement reports is not detected | runner | accepted limitation, [operations.md](operations.md) section 1 | PROJ-20 |
