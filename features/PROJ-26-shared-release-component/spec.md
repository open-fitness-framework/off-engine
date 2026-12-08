# PROJ-26: Release on the Shared Release Component

**Status:** Planned
**Created:** 2026-12-08

## Dependencies
- PROJ-16 (release: what is published, the image test, the Python tarball, the report version check; its spec is amended by this feature)
- PROJ-2 (CI, `Dockerfile`, `deploy/compose.test.yml`), PROJ-10 (`scripts/appendix-a-demo`), PROJ-11 (the Python reference check in the tarball)
- External: the release component `java-release` of factory-pipelines **v0.4.0**: the wrapper `.github/workflows/java-release.yml`, `schema/release.schema.json`, `templates/java-release.yml`, `templates/java-release-prepare.sh`; docs `java-release/README.md`, plan `java-release/MIGRATION-OFF.md`, section "off-engine"
- External: `delivery.yml` of factory-pipelines v0.4.0 (docs-only skip, `actions: read`)

## Prerequisites (human)
Needed before the first rehearsal after the merge, not for building this feature (the pull request's dry run needs none of them):
- [ ] Tag ruleset: target tags `refs/tags/v*`, "Restrict updates" and "Restrict deletions", **no bypass** (Settings → Rules → Rulesets). Without it the first job only warns.
- [ ] Optional, for the next-snapshot pull request: a GitHub App of the organisation with `contents: write` and `pull-requests: write`, installed for this repository, and the secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` as organisation or repository secrets (not in the environment `release`). Without them the pull request is opened with the workflow token as today.
- The environment `release` stays as it is (required reviewer, deployments limited to tags `v*`) with `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`, `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_TOKEN`.

## User Stories
- As the maintainer I want off-engine's release to run on the release component shared by the OFF projects so that a fix made there (stderr annotations, lower-case registry headers, the `username:password` secret check) reaches this repository too, and this repository keeps only what is its own: the report version check, the image test and the Python tarball.
- As the maintainer I want the Maven artifacts signed only after my approval and from exactly the files the build stage checked, so that nothing is rebuilt between the check and the upload.
- As the maintainer I want a publish rehearsal on a tag `vX.Y.Z-rc.N` so that the environment, the secrets, the signing key at the Central Portal, the GHCR rights, the attestations, the GitHub Release and the snapshot pull request are proven before the next real version, without publishing that version.
- As a developer, operator or the combined deployment I want the same Maven coordinates, image, tags, labels and GitHub Release files as before, plus an SBOM per image platform, so that nothing breaks for me.
- As the maintainer I want the next-snapshot pull request to run its checks on its own once the GitHub App exists, without closing and reopening it.

## Out of Scope
- Changes to the component itself; problems found in it become issues or pull requests in factory-pipelines
- The component's own log and summary texts, which are German (factory-pipelines convention); the texts it writes into this repository (release notes, snapshot pull request) are English
- A release note line saying that the arm64 image is not runtime-tested: the component writes the notes; `README.md` says it instead
- An SBOM of `ofe-X.Y.Z.jar` on the GitHub Release (`jar.sbom`): not published today; the CycloneDX SBOM of `off-engine-cli` on Maven Central covers its runtime dependencies
- Runtime tests of the arm64 image (unchanged: built, not started)
- Unit tests for `scripts/release/test-image`: it has none today; it runs against the built image in every dry run, rehearsal and release
- The JDK matrix in `ci.yml` (Java 21 runs twice per pull request): a separate change
- The human prerequisites above, and cutting any tag: the rehearsal (e.g. `v0.2.1-rc.1`) after the merge is the maintainer's call
- The open next-snapshot pull request of 0.2.0: merged or not, independently of this feature

## Acceptance Criteria

**Release workflow**
- [ ] AC-1: Given `.github/workflows/release.yml`, then it has one job that calls `thorsten-reitz/factory-pipelines/.github/workflows/java-release.yml@v0.4.0` (build, approval and publish in one call, no gate of its own), passes the inputs `dry-run` (only on a manual run) and `version`, and `secrets: inherit`.
- [ ] AC-2: Given the workflow, then it starts on every tag (so that a wrong tag form fails visibly), on a manual run with the inputs `dry-run` (default on) and `version`, and on pull requests that change `.github/workflows/release.yml`, `.factory/release.json`, `scripts/release/**`, `Dockerfile`, `.dockerignore`, a `pom.xml` or `.mvn/**`; a pull request that changes only `CHANGELOG.md` does not start it. A newer push to a pull request cancels its running dry run; releases and manual runs always finish.
- [ ] AC-3: Given the workflow, then the default permission is `contents: read`, and the release job gets exactly `contents: write`, `packages: write`, `attestations: write`, `id-token: write`, `pull-requests: write` and `actions: read`. `actionlint` passes.

**Configuration**
- [ ] AC-4: Given `.factory/release.json`, then it is valid against `schema/release.schema.json` of factory-pipelines v0.4.0 and configures: name `off-engine`; checks on Java 21 and 25; the own check `scripts/release/check-report-version "$VERSION"`; Maven Central under the namespace `org.open-fitness-framework` with exactly the modules `off-engine-parent` (POM), `off-engine-spi`, `off-engine-core`, `off-engine-checks`, `off-engine-server` and `off-engine-cli` (with the classifier `all`), and the test JARs (`*-tests.jar`) excluded from the bundle; the runnable JAR `off-engine-cli/target/ofe.jar`, published as `ofe-X.Y.Z.jar`, whose `version` command must print a first line starting with `ofe X.Y.Z (`; the image `ghcr.io/open-fitness-framework/off-engine` for `linux/amd64` and `linux/arm64`, tested with `scripts/release/test-image` after a Maven install; the extra release file from `scripts/release/python-tarball "$VERSION" "$ASSETS"`; the snapshot commit message `chore(PROJ-16): prepare the next development version X.Y.Z+1-SNAPSHOT`. Everything else keeps the component's defaults (environment `release`, scan, `X.Y` tag, rehearsal image `off-engine-rehearsal`, `CHANGELOG.md`, per-module SBOMs and `META-INF/LICENSE` checks).
- [ ] AC-5: Given `.factory/setup.json`, then a check `release-config` validates `.factory/release.json` against the schema of the same factory-pipelines version that `release.yml` calls, and fails for an invalid configuration (e.g. an unknown key).

**Maven build**
- [ ] AC-6: Given the root `pom.xml`, then its profile `release` builds sources and javadoc JARs (with `META-INF/LICENSE`) and the CycloneDX SBOMs as today, and contains neither `maven-gpg-plugin` nor `central-publishing-maven-plugin` (nor their version properties); `off-engine-e2e` sets `maven.deploy.skip` to `true`. The test JARs of `off-engine-core` and `off-engine-checks` are still built, because the E2E tests use them. Every build of `off-engine-cli` writes the runnable JAR also as `target/off-engine-cli-X.Y.Z-all.jar`, byte-identical to `target/ofe.jar`, because the component checks a classifier under the name `<artifactId>-<version>-<classifier>.jar` after the build and in the reproducible second build; the profile `release` attaches that file as classifier `all`.
- [ ] AC-7: Given the component's `stage` step for a version `X.Y.Z` (`./mvnw … -Prelease -DskipTests deploy` into a file repository), then it deposits exactly the six modules of AC-4: each module's POM, JAR, `-sources.jar`, `-javadoc.jar`, `-cyclonedx.json` and `-cyclonedx.xml` (only POM and SBOMs for `off-engine-parent`), plus `off-engine-cli-X.Y.Z-all.jar`; nothing of `off-engine-e2e`; the component's checks of these files pass, and the excluded test JARs are removed before the bundle.

**What a release publishes**
- [ ] AC-8: Given a release `X.Y.Z`, then it publishes what PROJ-16 describes, as amended by this feature: the six modules on Maven Central, signed with the CI signing subkey; `ghcr.io/open-fitness-framework/off-engine:X.Y.Z` (and `X.Y` only if no higher patch of that line is released), never `latest`, one index with `linux/amd64` and `linux/arm64`; the GitHub Release `vX.Y.Z` titled `off-engine X.Y.Z` with exactly the files `ofe-X.Y.Z.jar`, `python-attribute-completeness-X.Y.Z.tar.gz`, `off-engine-X.Y.Z-image-amd64.spdx.json`, `off-engine-X.Y.Z-image-arm64.spdx.json` and `SHA256SUMS` over them.
- [ ] AC-9: Given the image built in the build stage, then `scripts/release/test-image` runs against the amd64 image by digest (labels `version`, `revision`, `source`, `licenses`; `ofe version` in the image; `deploy/compose.test.yml` with OFE and runner; `/health` with the version; the E2E tests), and the component additionally checks the labels `version`, `revision` and `source`; a failing test or a critical vulnerability with a fix stops the run, and nothing is published.
- [ ] AC-10: Given a release or a rehearsal, then the checks on both JDKs include `scripts/release/check-report-version` with the run's version (the OFE entry in a report's `tools` of the Appendix A demo), and a mismatch stops the run before the approval.

**Rehearsal**
- [ ] AC-11: Given a tag `vX.Y.Z-rc.N` on a commit of `main`, then the run is a rehearsal of version `X.Y.Z-rc.N`: the same checks, image test, scan and release files as a release (the Python tarball named `python-attribute-completeness-X.Y.Z-rc.N.tar.gz`); after approval the preflight runs, the Central Portal validates the signed bundle and the component drops it (nothing published on Maven Central), the image is pushed only to `ghcr.io/open-fitness-framework/off-engine-rehearsal` with the tag `X.Y.Z-rc.N` (no `X.Y` tag, nothing under `off-engine`), the GitHub Release `vX.Y.Z-rc.N` is created as a pre-release marked as a rehearsal, and the next-snapshot change is computed and shown but no branch or pull request is pushed. The rehearsal image and pre-release stay.
- [ ] AC-12: Given any other tag form (`v1.2`, `1.2.3`, `v1.2.3-beta.1`) or a tag on a commit not on `main`, then the run fails in its first job, before anything is built.

**Scripts**
- [ ] AC-13: Given `scripts/release/`, then it contains only `prepare`, `check-report-version`, `python-tarball`, `test-image`, `release_lib.py` and `tests/`; `build-bundle`, `changelog-section`, `check-bundle`, `check-jars`, `check-reproducible`, `check-version`, `dry-run`, `import-signing-key`, `next-snapshot`, `release-notes`, `resolve-mode`, `set-version`, `throwaway-gpg`, `upload-bundle` and their tests are removed, and no file of the repository refers to a removed script (the historical design and QA records of PROJ-16 excepted).
- [ ] AC-14: Given `release_lib.py`, then it holds only what the remaining scripts use; its `fail()` writes both the plain message and the GitHub annotation (`::error::`) to **stderr**, never to stdout (no remaining script warns, so `warn()` goes; `test-image` writes its annotation to stderr too). A test runs a failing script with `GITHUB_ACTIONS=true` and checks that stdout carries no annotation. The script tests run as the `.factory/setup.json` check `release-scripts`, because the release workflow no longer has a step of its own for them.
- [ ] AC-15: Given `scripts/release/python-tarball` with a release version `X.Y.Z` or a rehearsal version `X.Y.Z-rc.N`, then it writes the reproducible tarball as today; with any other version (e.g. `X.Y.Z-SNAPSHOT`) it fails. `check-report-version` keeps its behaviour. The script tests of both pass.
- [ ] AC-16: Given `scripts/release/prepare X.Y.Z [--date YYYY-MM-DD]` on a branch, then it runs the component's preparation at exactly the factory-pipelines version that `release.yml` calls: `## [Unreleased]` with entries becomes `## [X.Y.Z] - <date>` (or an existing `## [X.Y.Z]` gets the date), every POM gets `X.Y.Z` and `project.build.outputTimestamp` the date. It fails without changing anything if the version is not `MAJOR.MINOR.PATCH` or there is nothing to release. Its comments and messages are English.

**Delivery pipeline**
- [ ] AC-17: Given `.github/workflows/delivery.yml`, then it calls `delivery.yml@v0.4.0`, grants `actions: read` in addition to today's permissions, and has no `paths-ignore`; the `delivery-config` check validates against the v0.4.0 schema.
- [ ] AC-18: Given `.factory/setup.json`, then it has `"docs": {"except": ["docs/operations.md"]}`, so that a pull request changing only documentation (`docs/**`, `features/**`, `*.md` at the root) skips the delivery checks while they still report success, and a change to `docs/operations.md` (read by `EventCatalogueDocTest`) runs them.

**Documentation**
- [ ] AC-19: Given `docs/operations.md`, then the runbook "Release" refers to `java-release/README.md` of factory-pipelines v0.4.0 for the general flow and describes only what is specific to this project: what a release publishes, the own checks (report version, image test, Python tarball), preparing with `scripts/release/prepare`, a **rehearsal** `vX.Y.Z-rc.N` before the next real release (image to `off-engine-rehearsal`; Central validates the bundle and the component drops it), **"Re-run failed jobs"** (never "Re-run all jobs" or a new tag) after a failure after the approval, the next-snapshot pull request (its checks start on their own once the GitHub App secrets exist; otherwise close and reopen it), and never moving or deleting a tag. Section 6 describes the release secrets as the component reads them (the preflight reports a `MAVEN_CENTRAL_TOKEN` in the form `name:password`); the one-time steps list the tag ruleset and the GitHub App; the deviation table names factory-pipelines v0.4.0.
- [ ] AC-20: Given `features/PROJ-16-release/spec.md`, then the criteria whose behaviour changes are amended in place with their IDs kept and a dated product decision referring to PROJ-26: AC-4 (image SBOM per platform on the GitHub Release; the notes no longer state that arm64 is not runtime-tested, `README.md` does), AC-5 (SBOM attestation per platform; `X.Y` moves only if no higher patch of that line is released), AC-8 (preparation from `## [Unreleased]`), AC-9 (every tag starts the run; `vX.Y.Z-rc.N` is a rehearsal; the first job checks the environment and that the version is not yet published), AC-12 and AC-13 (a preflight after the approval checks the secrets, the key and passphrase with a test signature, the Central login and the registry before anything goes out; Central gets the files of the build stage, signed after the approval; registry access through skopeo, and a read error is an error, not "unpublished"), AC-14 (the snapshot pull request's checks start with the GitHub App), AC-15 and AC-16 (the dry run on the component; paths), AC-17 (secrets only in the publish stage), AC-20, EC-1, EC-2 and the Technical Requirements.
- [ ] AC-21: Given `README.md`, then "Verifying a release" names the image SBOM per platform (GitHub Release file and SBOM attestation) and still says that only the amd64 image is runtime-tested; given `CHANGELOG.md`, then `## [Unreleased]` lists this change.

**Proof on the pull request**
- [ ] AC-22: Given the pull request with this feature, then its CI is green and its release dry run is green: checks on Java 21 and 25 (including the report version check), the reproducible build, the staged Central artifacts and the bundle signed with a throwaway key, the image test and the scan pass, and the run summary lists `ofe-<v>.jar`, `python-attribute-completeness-<v>.tar.gz`, `off-engine-<v>-image-amd64.spdx.json` and `off-engine-<v>-image-arm64.spdx.json` in `SHA256SUMS` (`<v>`: the POM version without `-SNAPSHOT`).

## Edge Cases
- EC-1: The run fails after the approval (e.g. the image push or the GitHub Release) → "Re-run failed jobs" in the same run within 7 days, approve again: a version already `published` on Central is skipped, an image tag with the tested digest is skipped, a draft release of the failed attempt is replaced. "Re-run all jobs" builds a new digest and stops at "already published".
- EC-2: `X.Y.Z` already exists on Maven Central, as a GitHub Release or as an image tag → the first job fails before anything is built; nothing is overwritten.
- EC-3: A secret is wrong (e.g. `MAVEN_CENTRAL_TOKEN` as `name:password`, a passphrase that does not open the key, a Central login the portal refuses) → the preflight after the approval names every problem at once, and nothing is signed, uploaded or pushed; fix the secret and "Re-run failed jobs". A `GPG_PRIVATE_KEY` that contains the secret primary key, not only the subkey, is a warning naming its fingerprint, as today.
- EC-4: The first rehearsal pushes to `off-engine-rehearsal`, which does not exist yet, and GHCR answers "denied" → the GitHub Packages API answers 404, so it counts as unpublished and the push creates the package (private, like every new package).
- EC-5: A registry read fails for another reason (network, 5xx, 401) → the run fails after retries; it never treats the version as unpublished.
- EC-6: The GitHub App secrets are missing → the next-snapshot pull request is opened with the workflow token and says to close and reopen it; this needs "Allow GitHub Actions to create and approve pull requests" (already on).
- EC-7: No tag ruleset, or one with a bypass → a warning in the first job; the run continues.
- EC-8: A dry run of a POM version without a `CHANGELOG.md` section → a warning; the notes preview uses `## [Unreleased]`.
- EC-9: The build stages a file the configuration does not name (e.g. a new module without `maven.deploy.skip`) → the component's stage check fails and names it; nothing is bundled.

## Technical Requirements (optional)
- The configuration follows the draft of `java-release/MIGRATION-OFF.md` (v0.4.0), section "off-engine". Whether `build.reproducible` keeps the component's default (all modules) is decided in the build; the published JARs and `ofe.jar` must be compared.
- `.github/workflows/release.yml` follows `templates/java-release.yml` of v0.4.0 and `scripts/release/prepare` follows `templates/java-release-prepare.sh`; only comments and messages are translated to English.
- Bumping factory-pipelines later changes `release.yml`, `delivery.yml`, and the schema URLs of the `delivery-config` and `release-config` checks together.

## Open Questions
- [ ] _none_

## Product Decisions
- off-engine's release moves onto the shared component of factory-pipelines v0.4.0 through the wrapper `java-release.yml`, last of the three OFF repositories, because it has no gate of its own (2026-12-08).
- Built in this session as one pull request instead of through the factory: it is workflow and configuration work whose proof is the release dry run on GitHub, as for off-catalogue PROJ-17 (2026-12-08).
- The release notes no longer say that the arm64 image is not runtime-tested; `README.md` says it for every release (2026-12-08).
- A `release-config` check validates `.factory/release.json` on every CI run and factory build, like `delivery-config` (2026-12-08).
- Rehearsal tags `vX.Y.Z-rc.N` are allowed; the rehearsal image and pre-release stay, marked as rehearsals (2026-12-08).
- `check-report-version`, `python-tarball` and `test-image` stay project code; the component calls them as a check, an asset command and the image test. `python-tarball` accepts rehearsal versions so that a rehearsal can run (2026-12-08).
- Pull requests that only change `CHANGELOG.md` do not run the release dry run; version-preparation pull requests still do, because they change the POMs (2026-12-08).
