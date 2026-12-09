# Stack

> Decided with `/init` on 2026-12-05. The Software Factory reads this file before every architecture, build and QA phase and follows it.

- **Language / runtime:** Java, minimum version 21 (`maven.compiler.release=21`); CI tests on Java 21 and 25. The reference external check is Python ≥ 3.12.
- **Framework:** multi-module Maven build (parent `off-engine-parent`); HTTP adapter on **Javalin 7** (Jetty 12, virtual threads) with Jackson 3 as its JSON mapper; CLI on **picocli**.
- **UI:** none. CLI (`ofe`), Java engine API and HTTP job API. The HTTP API is described by a hand-written **OpenAPI 3.1** document (`off-engine-server/src/main/resources/openapi/openapi.yaml`), served at `/openapi.json`. No generated code, no annotations: the implementation is tested against the document.
- **Data storage:** no database. Jobs in memory (bounded queue, fixed worker pool, retention 24 h by default) behind a `JobStore` interface. Reports and evidence in a configured data directory (content-addressed evidence); keys in a separate key directory; downloads and check inputs/outputs in a per-job directory on the job volume, deleted at the end of the job.
- **Migration tool:** none (no database).
- **Login:** none in the OFE. A gateway in front of OFE, OFC and OVA (combined deployment) handles OIDC and roles and forwards a signed JWT; the OFE verifies it (issuer, audience, JWKS URL; ES256 and RS256) and checks job ownership by subject. Without a configured gateway the job API binds to loopback only. `/health` uses a token read from `HEALTH_TOKEN_FILE` (never an environment variable).
- **Libraries (runtime):**
  - `org.open-fitness-framework:off-core` (released versions from Maven Central only; 0.1.0 at `/init`): model, strict JSON, JCS, digests, `ArtifactRef`, resolvers, `Signer`, report building and verification, definition checks;
  - Jackson 3 (`tools.jackson`), the generation off-core uses; no Jackson 2 on the classpath;
  - Javalin 7 (brings Jetty 12 and the Kotlin standard library);
  - picocli;
  - FastCSV (`de.siegmar:fastcsv`) for CSV: RFC 4180, streaming;
  - `org.xerial:sqlite-jdbc` for GeoPackage, opened read-only, extension loading and `ATTACH` disabled; no geometry parsing in v1;
  - JSON Schema validation through off-core (networknt 3.x, remote `$ref` off). Exception (decided in #44, PROJ-9): off-core 0.1.0 has no public validator for arbitrary schemas, so `off-engine-checks` uses networknt `json-schema-validator` directly, at the same version as off-core (`json-schema-validator.version`), with the 2020-12 dialect, remote fetching off and every external load blocked, `format` annotation-only, and without the YAML module;
  - SLF4J 2.0 with Logback, JSON lines through the project's own Logback encoder (PROJ-15): Logback's `JsonEncoder` has fixed field names, and `logstash-logback-encoder` needs Jackson 2;
  - Prometheus Java client 1.10.0 (`io.prometheus:prometheus-metrics-core`, `prometheus-metrics-exposition-textformats`, `prometheus-metrics-instrumentation-jvm`) for `/metrics` on the management port (PROJ-15, decided in #63);
  - JSpecify (`@Nullable`).
- **JWT / JWS:** the JDK's crypto plus strict parsers, as in off-core (report signing through off-core's `Signer`, gateway JWT verification in `off-engine-server`). No JOSE library at runtime; Nimbus JOSE+JWT in test scope only.
- **Tests:**
  - JUnit 5 + AssertJ for unit tests in every module;
  - `off-engine-e2e`: end-to-end tests against `BASE_URL` (the built image in the CI test environment); every response is validated against `openapi.yaml`. It also holds the Appendix A end-to-end test (PROJ-10, `AppendixA*IT`): it starts the runnable JAR `off-engine-cli/target/ofe.jar` as separate processes and evaluates with off-core; it runs in every `./mvnw -B verify` (failsafe), without `BASE_URL`;
  - off-conformance: the CI job `conformance` runs the pinned release (`OFF_CONFORMANCE_VERSION` and its SHA-256 in `.github/workflows/ci.yml`) against `ofe conformance`; the version changes only through an explicit PR;
  - Testcontainers only where a test needs the OFE and runner pair locally;
  - the reference external check: pytest via uv.
- **Quality:**
  - Spotless with google-java-format (pinned as in off-core);
  - Error Prone + NullAway (JSpecify mode);
  - `-Xlint:all -Werror`;
  - JaCoCo gates per module (set by the feature that adds code; target ≥ 90 % line and ≥ 85 % branch for `off-engine-spi`, `off-engine-core` and `off-engine-checks`);
  - javadoc with doclint for the published modules;
  - forbidden-apis: no `java.net`, sockets, `HttpClient`, `ProcessBuilder` or `Runtime.exec` in `off-engine-checks` and the check SPI (ArchUnit where forbidden-apis cannot express a rule); the rules of `off-engine-checks` are in `off-engine-checks/src/build/forbidden-apis.txt` (PROJ-9);
  - actionlint for workflows; hadolint for the `Dockerfile` (from PROJ-2);
  - reproducible JARs (`project.build.outputTimestamp`).
- **Package manager / build:** Maven via the Maven Wrapper (`./mvnw`), versions of all libraries and plugins as properties in the parent POM. uv for the Python reference check. `.java-version` (`21`) tells the factory-pipelines checks and E2E steps which JDK to set up (from v0.3.1); keep it equal to `maven.compiler.release` (the enforcer fails the build if they differ).
- **Image:** `Dockerfile` in the repo root: Eclipse Temurin 21 JRE + Python 3, two fixed non-root users (`ofe` 10001 for `ofe serve`, `ofe-runner` 10002 for `ofe runner`, both in group `ofe`, PROJ-14), build arguments `GIT_COMMIT` and `APP_VERSION`. Default command `ofe serve`; `ofe runner` and every CLI command run from the same image. The build stage runs on the build machine's platform (`--platform=$BUILDPLATFORM`), so every platform gets the same JAR. Published by the release (PROJ-16) as `ghcr.io/open-fitness-framework/off-engine` for `linux/amd64` and `linux/arm64` (one multi-platform index, tags `<version>` and `<major>.<minor>`, no `latest`); only amd64 is runtime-tested (CI and the release). The delivery pipeline builds and tests amd64 on every PR.
- **Dependency updates:** Dependabot (Maven, GitHub Actions, Docker, uv).
- **Hosting:** none in this project (see `docs/operations.md`). Delivered as the runnable JAR (GitHub Releases), the OCI image (GHCR) and the Maven modules (Maven Central), released with PROJ-16 on the release component of factory-pipelines (PROJ-26: `.github/workflows/release.yml` calls its two stages `java-release-build.yml` and `java-release-publish.yml` with the secrets passed by name, configuration `.factory/release.json`; the project's own steps in `scripts/release/`; runbook in `docs/operations.md` section 10).
- **License:** Apache License 2.0.
- **Stack packs:** none (no Java pack exists in the factory). The key conventions are below.

## Conventions

**Coordinates and packages**
- groupId `org.open-fitness-framework`; artifactIds `off-engine-parent`, `off-engine-spi`, `off-engine-core`, `off-engine-checks`, `off-engine-server`, `off-engine-cli`, `off-engine-e2e` (not published). Version `0.1.0-SNAPSHOT` until the first release.
- Base package `org.openfitnessframework.off.engine`, one JPMS module per published Maven module:
  - `…engine.spi` (`off-engine-spi`): check SPI (`Check`, `CheckContext`, `CheckResult`, test and measurement results, evidence files, limitations) and the external check protocol version;
  - `…engine` (`off-engine-core`): the façade `OffEngine` (`bind`, `verifyBinding`, `assess`, key management) with subpackages `binding`, `order`, `registry`, `report`, `evidence`, `keys`, `download`, `runner` (launcher and runner protocol), `job`;
  - `…engine.checks` (`off-engine-checks`): `schema`, `completeness`, `input` (CSV and GeoPackage readers);
  - `…engine.server` (`off-engine-server`): routes, gateway JWT, problem details, OpenAPI serving;
  - `…engine.cli` (`off-engine-cli`): picocli commands.
- Implementation packages end in `.internal` and are not exported.

**Layout**
```
pom.xml                                  parent: versions, plugins, quality gates
off-engine-spi/                          check SPI (small, stable, for third-party plug-ins)
off-engine-core/                         engine API, no HTTP, no CLI; the manifest-format artifact (src/main/resources/artifacts/, PROJ-4)
off-engine-checks/                       first checks + their AssertionDefinition documents (src/main/resources/artifacts/)
off-engine-server/                       Javalin adapter, openapi.yaml
off-engine-cli/                          picocli, builds the runnable JAR (shaded, main class …engine.cli.Ofe)
off-engine-e2e/                          end-to-end tests against BASE_URL and the Appendix A test with the runnable JAR (not published)
scripts/                                 appendix-a-demo, generate-appendix-a-fixtures (PROJ-10)
checks/python-attribute-completeness/    reference external check (uv project)
deploy/compose.test.yml                  OFE + runner for CI (PROJ-2)
Dockerfile                               image (PROJ-2)
```

**Rules**
- The engine (`off-engine-core`) knows neither HTTP nor picocli. Adapters only translate between their protocol and the engine API.
- Every check result passes off-core's definition validation before the OFE builds a record; invalid check output is never signed. A crash or timeout becomes `earl:cantTell` / EXECUTION_ERROR or `executionStatus: error`, never `earl:failed`.
- Check execution runs only in the runner when the OFE serves HTTP (`checks.runner=remote`): `execute` of Java plug-ins and every external check program. Until PROJ-19, the OFE process still loads plug-in JARs to build its registry and runs their `DefinitionPlugin`s on every report, so plug-in JARs are trusted code; PROJ-19 removes all plug-in code from the OFE process. `checks.runner=local` is an explicit opt-in that logs a warning. The CLI runs checks locally.
- In the runner, Java check code (`execute`, `DefinitionPlugin`s, plug-in static initialisers and constructors) runs only in fresh worker processes per job, one per source (built-in checks, each plug-in JAR), started from the same image and class path with `checkWorkerMaxHeap`; the long-lived runner process loads no check class and checks plug-in JARs against their manifests in verification workers at startup (PROJ-20). The internal runner–worker protocol (JSON lines over a per-job Unix socket with one-time tokens) is not versioned publicly; runner protocol v4 adds the SHA-256 of each evidence file to `result`, v5 (PROJ-27) the runner's `checkParallelism` and `checkTimeout` to its `hello` (the OFE computes the job deadline from them); the protocol is updated together with the OFE. Workers run with fixed JVM options (Serial GC, full tiered compilation with C2); operators cannot add any. Sizing rule and limitations in `docs/operations.md`.
- Versioned artifacts (manifest format, external check protocol, OpenAPI document, the definitions) carry a version; an incompatible change is a new version. Their JSON shapes are decided in the specs of PROJ-4 and PROJ-11.
- No record contents, tokens, key material or URL query strings in logs, errors or exception messages.
- Clock and randomness are injected (`Clock`, id generator) so that tests are deterministic.
- Spec ambiguities become issues on the specification repository, not silent decisions in code.

## Commands

Defined in `.factory/setup.json`: `install`, `checks` (including the platform checks `delivery-config`, `workflows`, `dockerfile`, `compose-test`), `dev` (`ofe serve` from the runnable JAR, data and job directories under `target/dev/`) and `e2e` (`./mvnw -B -pl off-engine-e2e verify`; the E2E tests against a running OFE run only when `BASE_URL` is set; the Appendix A test runs always and needs a previous `install`). `preview` stays empty (no preview environment).
