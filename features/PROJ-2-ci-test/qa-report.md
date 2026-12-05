# QA Report: PROJ-2 CI and Test Environment (#11)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `de109a9` (rework after acceptance round 1; the final commit is in the PR checks)

## Result
**Production-ready:** Yes
- Acceptance criteria: 11 of 11 testable criteria passed; AC-11 is verified after the merge
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

Note: factory-pipelines is pinned to **v0.3.2** (in `delivery.yml` and in the `delivery-config` check), as decided by the project owner in #11. v0.3.1 failed in its own `actions/checks` action for projects at the repo root (`hashFiles('project/./package.json')`); v0.3.2 fixes this. The spec's mentions of v0.3.1 are read as v0.3.2, as the owner confirmed.

## Acceptance Criteria
- ✅ AC-1: `ci.yml` runs on `pull_request` and `push` to `main`; `verify (Java 21)` and `verify (Java 25)` are green on PR #15 (commit `de109a9`).
- ✅ AC-2: `delivery.yml` runs automatically on the PR; jobs `Konfiguration` and `Checks, Image, Test-Umgebung` are green on `de109a9` (config validation, all `setup.json` checks, image build, test environment, E2E).
- ✅ AC-3: `ci.yml` runs formatting, compile (Error Prone + NullAway, `-Werror`) and full `verify` as separate steps with `if: !cancelled()`, and a summary step writes every gate with its result. Checked locally: a deliberately broken formatting makes `./mvnw -B spotless:check` exit 1 (change reverted, not committed).
- ✅ AC-4: `hadolint --failure-threshold error Dockerfile` green; runtime stage `eclipse-temurin:21-jre-noble` + `python3`, `USER 10001:10001`, `ARG GIT_COMMIT` / `ARG APP_VERSION`, `CMD ["ofe", "serve"]`.
- ✅ AC-5: In the delivery run the `runner` container becomes healthy (`ofe runner --ping` over the socket on the shared `jobs` volume, `network_mode: none`, `read_only: true`, no secrets), then the pipeline's health step on `/livez` and `/readyz` passes, and `HealthE2EIT` (2 tests) confirms 200 for both.
- ✅ AC-6: `OfeServerTest.readyzAnswers503WhenTheDataDirectoryIsNotWritable` (and the job-directory variant): `/livez` 200, `/readyz` 503.
- ✅ AC-7: The `e2e` command runs `off-engine-e2e` against `BASE_URL=http://localhost:8080` in the delivery run; `OpenApiE2EIT` (4 tests) validates `/openapi.json` against the official OpenAPI 3.1 schema.
- ✅ AC-8: `factory-verify` on `de109a9`: `delivery-config`, `workflows`, `dockerfile`, `compose-test` all green.
- ✅ AC-9: `.github/dependabot.yml` has weekly entries for `maven` (`/`, parent POM), `github-actions`, `docker` and `uv` (`/checks/python-attribute-completeness`, active once PROJ-11 creates that project).
- ✅ AC-10: every action in `ci.yml` is pinned to a 40-character SHA with the version as a comment; `permissions: contents: read` only.
- ⏳ AC-11: after merge. `.factory/delivery.json` has no `staging` or `production` environment; on the PR the deploy jobs are skipped.
- ✅ AC-12: secret scan (gitleaks) green locally and in CI; the only secret-like value is `HEALTH_TOKEN: test-health-token` in `deploy/compose.test.yml`.

## Edge Cases
- ✅ EC-1: compose starts only `ofe` and `runner`; `/readyz` checks that the data and job directories are writable.
- ✅ EC-2: `e2e` is the Maven failsafe module `off-engine-e2e`; the image is built from the runnable JAR of `off-engine-cli`.
- ✅ EC-3: both Java 21 and 25 are green; nothing dropped from the matrix.
- ✅ EC-4: the pipeline sets up the JDK from `.java-version` (21); no JDK selection in `.factory/setup.json`. The enforcer rule `evaluateBeanshell` in the parent POM compares `.java-version` with `maven.compiler.release` and fails the build when they differ or the file is missing; the Dockerfile copies `.java-version` into the build stage so the rule also runs in the image build. Checked locally (rework after acceptance round 1): `echo 25 > .java-version && ./mvnw -B -DskipTests install` fails with "`.java-version` must contain the same Java version as maven.compiler.release (21)"; with `21` the build is green (change reverted, not committed).
- ✅ EC-5: Dependabot PRs run `ci.yml` and `delivery.yml`; nothing auto-merges (no auto-merge configured).

## Bugs
- Fixed in rework (acceptance round 1): EC-4 was only half implemented; a mismatch between `.java-version` and `maven.compiler.release` did not fail the build. Now enforced by the Maven enforcer.
- Fixed in rework: `OfeServerTest` logged thousands of Jetty `DEBUG` lines; `off-engine-server/src/test/resources/logback-test.xml` now logs at INFO with Jetty at WARN.

## Security
- No findings. Runner without network, read-only root, all capabilities dropped, `no-new-privileges`; image runs as non-root; workflows have minimal permissions and no `secrets:`; no keys or tokens committed.

## Automated Tests
- Unit: `RunnerEndpointTest`, `OfeServerTest`, `ServerConfigTest`, `OfeTest` (in `./mvnw -B verify`, Java 21 and 25) · E2E: `HealthE2EIT`, `OpenApiE2EIT` against the built image in the delivery run

## Screenshots
- none (no UI)
