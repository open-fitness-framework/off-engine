# PROJ-2: CI and Test Environment

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-05

## Dependencies
- PROJ-1 (Conventions check)

## Prerequisites (human)
- [ ] GitHub Actions is allowed in the repo, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [ ] GitHub Packages (GHCR) is not blocked for the repo or organization
- [ ] Dependabot alerts and security updates are on (Settings → Code security)

## User Stories
- As the project owner I want every pull request to run all quality gates on Java 21 and 25, the image build and E2E tests against exactly the built image automatically so that I only merge tested changes.
- As the factory I want CI to run the same checks as `factory-verify` so that green locally and green in CI mean the same.
- As the combined deployment project I want a tested image that runs as `ofe serve` and `ofe runner` so that I can deploy it without building anything myself.
- As a maintainer I want dependency updates as pull requests so that vulnerable libraries are replaced quickly.

## Out of Scope
- The full health standard with `/health` and components (PROJ-3); only a minimal `/livez` and `/readyz` here, because the test environment checks them
- Engine features, the job API and the real runner protocol (PROJ-4 onwards); `ofe serve` and `ofe runner` are skeletons here
- Releasing to Maven Central, GitHub Releases or a versioned GHCR tag (PROJ-16)
- Deploying anywhere (combined deployment project)

## Acceptance Criteria
- [ ] AC-1: Given a pull request is opened or updated, or a push to `main` happens, when GitHub starts the workflows, then `.github/workflows/ci.yml` runs `./mvnw -B verify` on Java 21 and on Java 25 (Temurin), and the run on this spec's PR is green on both.
- [ ] AC-2: Given a pull request is opened or updated, when GitHub starts the workflows, then `.github/workflows/delivery.yml` runs automatically with config validation, all checks from `.factory/setup.json`, the image build and the test environment, and the run on this spec's PR is green.
- [ ] AC-3: Given a change that breaks formatting or introduces an Error Prone or NullAway finding, when CI runs, then it fails and the job summary names the failing gate; every check is shown with its result, not just the first red one.
- [ ] AC-4: Given the repo, when `hadolint --failure-threshold error Dockerfile` runs, then it reports no error; the image is based on Eclipse Temurin 21 JRE with Python 3, runs as a non-root user, accepts the build arguments `GIT_COMMIT` and `APP_VERSION`, and its default command is `ofe serve`.
- [ ] AC-5: Given the test environment from `deploy/compose.test.yml` runs with the built image as two services, `ofe` (`ofe serve`) and `runner` (`ofe runner`, `network_mode: none`, read-only root filesystem, no secrets) sharing a job volume, when `/livez` and `/readyz` of `ofe` are requested, then both answer with HTTP 200.
- [ ] AC-6: Given the `ofe` service runs but its configured data directory is not writable, when `/livez` and `/readyz` are requested, then `/livez` answers 200 and `/readyz` answers 503.
- [ ] AC-7: Given the test environment runs, when CI runs the `e2e` command from `.factory/setup.json` with `BASE_URL`, then at least one E2E test in `off-engine-e2e` passes: `/openapi.json` is served and is a valid OpenAPI 3.1 document.
- [ ] AC-8: Given `factory-verify` runs, then `.factory/setup.json` contains the checks `delivery-config`, `workflows`, `dockerfile` and `compose-test` and all of them are green.
- [ ] AC-9: Given `.github/dependabot.yml`, then Dependabot opens weekly update PRs for Maven (all modules), GitHub Actions, Docker and uv.
- [ ] AC-10: Given the project-owned workflow `ci.yml`, then every third-party action is pinned to a full commit SHA (with the version as a comment), and the workflow has `permissions: contents: read` and nothing more.
- [ ] AC-11: Given a push to `main`, when the workflows run, then they build and test the image and deploy nothing, because `.factory/delivery.json` has no `staging` or `production` environment. _(after merge)_
- [ ] AC-12: Given the repo, then neither the workflows nor `deploy/compose.test.yml` nor the `Dockerfile` nor any fixture contain secrets other than recognizable test values (e.g. `test-health-token`, generated test keys marked as such).

## Edge Cases
- EC-1: The project has no database → `deploy/compose.test.yml` starts only `ofe` and `runner`; `/readyz` checks that the data and job directories are writable.
- EC-2: The stack is not Node → `e2e` runs the Maven module `off-engine-e2e` against `BASE_URL` (failsafe), the image is built from the runnable JAR of `off-engine-cli`.
- EC-3: A check fails only on Java 25 (e.g. a deprecation turned into an error by `-Werror`) → fix it so that both versions are green; never drop Java 25 from the matrix to get green.
- EC-4: The pipeline's checks and E2E steps run on the runner itself → factory-pipelines v0.3.1 sets up Temurin from `.java-version` (`21`, in the repo since `/init`) because `pom.xml` exists; no JDK selection of our own in `.factory/setup.json`. If the version in `.java-version` and `maven.compiler.release` ever differ, the enforcer fails the build.
- EC-5: A Dependabot PR breaks the build → CI is red on that PR, and it is not merged automatically.

## Technical Requirements (optional)
- Caller workflow `.github/workflows/delivery.yml`, already pinned to factory-pipelines v0.3.1 by `/init`: enable the triggers `pull_request` and `push` (branch `main`), change nothing else.
- `deploy/compose.test.yml` from `factory-pipelines/templates/compose.test.yml`, `.dockerignore` from `templates/dockerignore`, adapted to the two services. In the test environment the OFE is reachable at `environments.test.url` (`http://localhost:8080`).
- `ofe serve` skeleton: Javalin on `0.0.0.0:$PORT` (default 8080), `/livez`, `/readyz`, `/openapi.json` (a first `openapi.yaml` with these endpoints). `ofe runner` skeleton: listens on the Unix socket on the job volume and answers a ping; the real protocol comes with PROJ-14.
- `ci.yml` (project-owned): matrix over `java: [21, 25]` with `actions/setup-java` (`distribution: temurin`, Maven cache), concurrency group per branch with `cancel-in-progress: true` for PRs, JaCoCo report as a workflow artifact.
- Test config for the services only through environment variables with test values; a generated test signing key is created at container start in the test environment, never committed as a real key.

## Open Questions
- [ ] _none_

## Product Decisions
- A minimal `/livez` and `/readyz` are built here already, because the pipeline's test environment checks them. PROJ-3 builds the full standard (2026-12-05).
- Two workflows: the factory-pipelines caller for image, test environment and E2E, and a project-owned `ci.yml` for the Java 21/25 matrix, which factory-pipelines does not offer: it sets up only the minimum JDK from `.java-version` (2026-12-05).
- Java support was added to factory-pipelines itself (v0.3.1) instead of a JDK workaround in each Java project (2026-12-05).
- Dependabot instead of Renovate, as in off-core: no GitHub App needed (2026-12-05).
