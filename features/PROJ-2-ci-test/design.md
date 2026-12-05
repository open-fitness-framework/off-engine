# Design: PROJ-2 CI and Test Environment

**Spec:** [spec.md](spec.md)

## A) Components

```
Repository
+-- .github/
|   +-- workflows/ci.yml            project-owned: quality gates on Java 21 and 25
|   +-- workflows/delivery.yml      factory-pipelines v0.3.1 caller: only the pull_request and push triggers are added
|   +-- dependabot.yml              weekly updates: Maven, GitHub Actions, Docker, uv
+-- Dockerfile                      two stages: build the runnable JAR, then a small runtime image
+-- .dockerignore                   from factory-pipelines templates/dockerignore, plus build output
+-- deploy/compose.test.yml         test environment: services "ofe" and "runner" from the same image
+-- .factory/setup.json             new checks dockerfile, compose-test; new e2e and dev commands
+-- off-engine-core
|   +-- runner                      runner skeleton: Unix socket on the job volume, answers "ping"
+-- off-engine-server
|   +-- OfeServer                   Javalin on 0.0.0.0:$PORT with /livez, /readyz, /openapi.json
|   +-- openapi/openapi.yaml        first OpenAPI 3.1 document with exactly these three endpoints
+-- off-engine-cli
|   +-- Ofe                         picocli entry point: "serve", "runner", "version"; shaded runnable JAR
+-- off-engine-e2e
    +-- HealthE2EIT, OpenApiE2EIT   run only when BASE_URL is set, against the running image
```

## B) Data Model

Nothing is stored yet. The OFE knows two directories, set through environment variables (image defaults in brackets):
- data directory `OFE_DATA_DIR` (`/var/lib/ofe/data`): later reports and evidence;
- job directory `OFE_JOB_DIR` (`/var/lib/ofe/jobs`): later per-job files; holds the runner's socket `runner.sock`.

`ofe serve` tries to create both directories at start. `/readyz` answers 200 only if it can really write a file into both (EC-1); otherwise 503 with no details. `/livez` only says that the process runs.

Other settings: `PORT` (default 8080). Nothing else is configured in this feature.

## C) Technical Decisions

- **Two workflows (as the spec decides):** `ci.yml` runs the Java matrix that factory-pipelines does not offer; `delivery.yml` calls factory-pipelines for config validation, the `setup.json` checks, the image, the image scan, the test environment and E2E.
- **Every gate visible in `ci.yml` (AC-3):** the job runs three steps that do not stop each other: formatting (Spotless), compile with Error Prone + NullAway and `-Werror`, and the full `./mvnw -B verify` (tests, coverage, javadoc). A last step always writes a table with each gate and its result into the job summary. The job is red as soon as one gate is red. The JaCoCo reports are uploaded as an artifact per Java version.
- **Pinned actions, minimal rights (AC-10):** every action in `ci.yml` is pinned to a commit SHA with the version as a comment; the workflow has only `permissions: contents: read`. Dependabot keeps the SHAs current.
- **Image built from source:** the first stage compiles the runnable JAR of `off-engine-cli` with the Maven Wrapper on Temurin 21 JDK; the second stage is Temurin 21 JRE + Python 3, a non-root user `ofe` (uid 10001), the JAR and a small `ofe` start script. This way the image is the same whether built in CI or locally, without depending on a JAR built by an earlier step. Build arguments `GIT_COMMIT` and `APP_VERSION` become image labels and environment variables. Default command `ofe serve` (AC-4).
- **Test environment (AC-5):** `ofe` publishes port 8080 (the URL in `delivery.json`); `runner` runs `ofe runner` with `network_mode: none`, read-only root filesystem, a small tmpfs for `/tmp`, all capabilities dropped and no environment secrets. Both mount the named volume `jobs`, which the image prepares with the right owner. The only value with a secret-like name is `HEALTH_TOKEN: test-health-token` (AC-12).
- **Runner skeleton:** listens on `runner.sock` in the job directory and answers a single line `ping` with `pong`. The real protocol comes with PROJ-14; the code lives in the `runner` package of `off-engine-core` as `docs/stack.md` plans, and uses only the JDK.
- **OpenAPI:** written by hand in YAML, served as JSON by converting it once at start with Jackson 3 (YAML module). The E2E test validates the served document against the official OpenAPI 3.1 JSON Schema, which is stored as a test resource in `off-engine-e2e` (no network access in the test).
- **E2E only with BASE_URL (EC-2):** the failsafe tests in `off-engine-e2e` are switched on by a Maven profile that is active only when `BASE_URL` is set. So `./mvnw -B verify` locally and in `ci.yml` does not need a running server, while the pipeline's `e2e` command (`./mvnw -B -pl off-engine-e2e verify`) runs them against the image. The run fails if no E2E test is found.
- **Java 25 (EC-3):** the build is checked on Java 25 locally before pushing; nothing is dropped from the matrix.
- **Test signing key:** nothing reads a signing key yet (PROJ-5 brings it), so the test environment does not create one. PROJ-5 adds the generation at container start; no key is ever committed.

## D) Dependencies

- `io.javalin:javalin` (already declared in the parent): HTTP server for `ofe serve` (server module)
- `tools.jackson.core:jackson-databind` and `tools.jackson.dataformat:jackson-dataformat-yaml` (Jackson BOM in the parent): read `openapi.yaml`, write JSON
- `info.picocli:picocli` (already declared): the `ofe` commands (cli module)
- `org.slf4j:slf4j-api`, `ch.qos.logback:logback-classic` (already declared): logging; plain text to stderr for now, JSON lines come with PROJ-15
- test only: `com.networknt:json-schema-validator` (the version off-core uses) in `off-engine-e2e` to validate the OpenAPI document

## E) Backend Needed?

Yes, a minimal HTTP service: the pipeline's test environment needs `/livez`, `/readyz` and `/openapi.json`. No database, no login.

## F) Operations

- **New dependencies → health check:** none. `/readyz` checks the writability of the data and job directories (the later component `storage`, PROJ-3).
- **New state → `state`:** none in this project; the data and job directories are already documented in `docs/operations.md` for the combined deployment. The test environment's `jobs` volume is thrown away after each run.
- **New secrets (names only):** none. `HEALTH_TOKEN` is already listed; only the test value `test-health-token` is used.
- **Feature flag:** none.
- **Changed pipeline and operations files:** `.github/workflows/ci.yml` (new), `.github/workflows/delivery.yml` (triggers), `.github/dependabot.yml` (new), `deploy/compose.test.yml` (new). These need the owner's review (CODEOWNERS).

## Decision Log

- **Build the JAR inside the image build** | **Alternative:** copy the JAR the pipeline's `install` step already built | **Trade-off:** a few minutes more per CI run, but the image does not depend on what ran before it and builds the same anywhere (2026-12-05)
- **Gates as separate steps in `ci.yml` plus `./mvnw -B verify`** | **Alternative:** only `./mvnw -B verify` | **Trade-off:** compiles twice, but the summary shows formatting, compile and verify separately instead of stopping at the first red gate (2026-12-05)
- **E2E switched on by `BASE_URL`** | **Alternative:** a separate Maven profile named in the command | **Trade-off:** implicit, but the pipeline sets `BASE_URL` anyway and a local `verify` never tries to reach a server (2026-12-05)
- **No test signing key yet** | **Alternative:** generate an unused key at container start now | **Trade-off:** one more step for PROJ-5, but no dead configuration that nothing reads (2026-12-05)
- **Runner skeleton in `off-engine-core`** | **Alternative:** in the CLI module | **Trade-off:** follows the package plan in `docs/stack.md` (`runner` in core); PROJ-14 replaces the ping with the real protocol (2026-12-05)

## Implementation

- **Built as planned:** `ci.yml` (Java 21/25, three gates plus a summary table, JaCoCo artifact), the delivery triggers, `dependabot.yml`, the two-stage `Dockerfile`, `.dockerignore`, `deploy/compose.test.yml`, `ofe serve` / `ofe runner` / `ofe version`, the first `openapi.yaml`, and the E2E tests `HealthE2EIT` and `OpenApiE2EIT`.
- **Runner health in the test environment (addition):** `ofe runner --ping` asks the runner over its socket. The compose file uses it as the runner's health check, and `ofe` starts only when the runner is healthy. So a green test environment also shows that the runner listens on the shared job volume, although it has no network.
- **E2E validates bodies too:** besides validating `/openapi.json` against the official OpenAPI 3.1 schema (stored as `off-engine-e2e/src/test/resources/openapi/oas-3.1-schema-2022-10-07.json`, Apache 2.0, from the OpenAPI Initiative), the tests check the `/livez` and `/readyz` bodies against the `Status` schema of the served document.
- **Base images pinned by digest** (`eclipse-temurin:21-jdk-noble`, `eclipse-temurin:21-jre-noble`), so Dependabot proposes each new image as a PR. `python3` comes from Ubuntu and is not pinned to a package version (hadolint rule DL3008 switched off for that line, with the reason in the `Dockerfile`).
- **Dependency convergence:** Javalin's Jetty brings two versions of `jakarta.annotation-api`; the parent POM now pins 2.1.1.
- **Coverage gates:** `off-engine-core` 90 % line / 85 % branch (stack target), `off-engine-server` 85 % / 80 %, `off-engine-cli` 60 % / 50 % (the blocking `serve` loop is tested end to end, not in unit tests).
- **Checked locally on Java 25** (Temurin 25.0.5) as well as Java 21: `./mvnw -B verify` green on both.
