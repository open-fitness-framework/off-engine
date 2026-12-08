# PROJ-16: Release (Maven Central, Runnable JAR, GHCR Image)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-2 (CI, image, test environment), PROJ-10 (end-to-end and conformance tests), PROJ-14 (runner, so the released image is complete)
- Follows off-core's release flow (off-core PROJ-14), which published off-core 0.1.0
- Since PROJ-26 (2026-12-08): runs on the release component `java-release` of factory-pipelines v0.4.0; criteria marked "(PROJ-26)" were amended in place

## Prerequisites (human)
- [x] GitHub environment `release` with you as required reviewer, restricted to tags `v*`
- [x] Environment secrets `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_TOKEN`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` (the OFF release signing subkey, as for off-core; `docs/operations.md` section 6)
- [x] After the first release: the GHCR package `off-engine` is public and linked to the repository (check under the organization's packages)
- [ ] (PROJ-26) Tag ruleset for `refs/tags/v*` without bypass; optional GitHub App secrets `RELEASE_APP_CLIENT_ID`, `RELEASE_APP_PRIVATE_KEY` for the next-snapshot pull request

## User Stories
- As a developer or third-party implementer I want the OFE modules on Maven Central with sources, javadoc and signatures so that I can embed the engine or write plug-ins like with any library.
- As an operator or the combined deployment I want a versioned, signed-provenance image on GHCR and a runnable JAR so that I can deploy or run the OFE without building it.
- As the maintainer I want a release to be one tag plus one approval, with every check automatic and nothing published without my approval, so that releases are safe and repeatable.
- As a security-conscious integrator I want checksums, SBOMs and build provenance for every artifact, and to know which image platforms were tested, so that I can verify what I deploy.

## Out of Scope
- Creating the Central account, namespace, GPG key, environment and secrets (human, see Prerequisites)
- A moving `latest` image tag; snapshot publishing; automatic releases on merge
- Runtime tests of the arm64 image (built, not started)
- cosign/Sigstore signatures in addition to GPG and GitHub attestations
- Deploying anything (combined deployment project)

## Acceptance Criteria

**Published artifacts**
- [ ] AC-1: Given a release, then Maven Central receives `org.open-fitness-framework:off-engine-parent` (POM), `off-engine-spi`, `off-engine-core`, `off-engine-checks`, `off-engine-server` and `off-engine-cli` (each JAR, `-sources.jar`, `-javadoc.jar`), `off-engine-cli` additionally with the runnable JAR (classifier `all`), each file with a GPG signature (`.asc`) and `.md5`/`.sha1` checksums; `off-engine-e2e` is not published.
- [ ] AC-2: Given each published module, then a CycloneDX SBOM (JSON and XML, classifier `cyclonedx`) is published with it, listing exactly its runtime dependencies with versions.
- [ ] AC-3: Given every published POM, then it has name, description, URL, license (Apache-2.0), developers, SCM and issue management, and no `-SNAPSHOT` version or dependency (off-core included).
- [ ] AC-4: Given the GitHub Release of the tag, then it has the `CHANGELOG.md` section as notes, `ofe-<version>.jar` (the runnable JAR), `python-attribute-completeness-<version>.tar.gz` (PROJ-11), one image SBOM per platform (`off-engine-<version>-image-amd64.spdx.json`, `off-engine-<version>-image-arm64.spdx.json`) and `SHA256SUMS` covering all attached files; the notes state the image digest per platform. That the arm64 image is built but not runtime-tested is stated in `README.md`, not in the notes (PROJ-26).
- [ ] AC-5: Given the image, then `ghcr.io/open-fitness-framework/off-engine` gets the tag `<version>` and, if no higher patch of that line is released, `<major>.<minor>`, for one multi-platform index with `linux/amd64` and `linux/arm64`, OCI labels for version, revision, source and license, an image SBOM, a build provenance attestation and an SBOM attestation per platform; no `latest` tag is created or moved (PROJ-26: `<major>.<minor>` used to move always; SBOM attestations).
- [ ] AC-6: Given a release, then `ofe version`, every JAR manifest's `Implementation-Version`, the image labels, `/health` (PROJ-3) and the OFE entry in a report's `tools` (PROJ-7) all show the release version.
- [ ] AC-7: Given every published JAR, the runnable JAR and the image, then GitHub artifact attestations (build provenance) exist, so that `gh attestation verify` succeeds for each with `--repo open-fitness-framework/off-engine`.

**Release flow**
- [ ] AC-8: Given the release preparation, then `scripts/release/prepare X.Y.Z` turns `## [Unreleased]` with its entries into `## [X.Y.Z] - <date>` (or dates an existing `## [X.Y.Z]`), sets the version in all POMs and `project.build.outputTimestamp`, and fails without changing anything if there is nothing to release; the change reaches `main` through a normal pull request (PROJ-26: the script runs the release component's preparation).
- [ ] AC-9: Given a tag `vX.Y.Z` on a commit of `main`, then the release workflow starts. Every tag starts it: `vX.Y.Z-rc.N` is a rehearsal (PROJ-26), other tag forms or commits not reachable from `main` fail before any build, and so does a version already published (GitHub Release, image tag or Maven Central) or an environment `release` without a required reviewer (PROJ-26).
- [ ] AC-10: Given a release run, then before anything is signed or uploaded it checks, and fails with a clear message otherwise: tag version equals every POM version without `-SNAPSHOT`; `CHANGELOG.md` has the section; `./mvnw -B verify` passes on Java 21 and 25; the reproducible-build check passes (PROJ-26: every JAR both builds produce, the published ones required).
- [ ] AC-11: Given the same run, then it builds the image from the tagged commit for amd64 and arm64, starts the amd64 image with `deploy/compose.test.yml` (OFE and runner), runs the E2E tests and the image scan (no critical vulnerability with a fix available), and stops if any of these fails.
- [ ] AC-12: Given the checks pass, then the job that signs and publishes runs in the environment `release` and waits for the approval; without approval nothing is signed with the release key, uploaded or pushed. After the approval a preflight checks the secrets (a `MAVEN_CENTRAL_TOKEN` in the form `name:password` is an error), imports the key and makes a test signature with the passphrase, logs in to the Central Portal and reads the registry, and names every problem at once before anything goes out (PROJ-26).
- [ ] AC-13: Given approval, then exactly the tested image digest is pushed and tagged (no rebuild), exactly the Maven artifacts staged and checked before the approval are signed with the subkey (no rebuild) and uploaded as one Central Portal bundle with publishing type "automatic", and the workflow waits for the portal's result and fails with its messages if validation fails. Registry access goes through skopeo; a read error is an error, never "not published"; GHCR "denied" counts as not published only after a 404 from the GitHub Packages API (PROJ-26).
- [ ] AC-14: Given a successful publication, then the GitHub Release of AC-4 is created, and a pull request sets all POMs to the next patch `-SNAPSHOT` version and adds an empty "Unreleased" section to `CHANGELOG.md`; with the GitHub App secrets it is opened with the App's token, so that its checks start on their own, otherwise it says to close and reopen it (PROJ-26).

**Dry run**
- [ ] AC-15: Given the workflow started manually with `dry-run: true` and a version, or the component's commands locally, then AC-1 to AC-3, AC-6, AC-10 and AC-11 run, signing uses a key generated for the run, no secret of `release` is accessed, and nothing is uploaded or pushed; the staged artifacts and the bundle are checked against the Central rules and kept as workflow artifacts (PROJ-26: the build stage of the release component).
- [ ] AC-16: Given a pull request that changes the release workflow, `.factory/release.json` (PROJ-26), its scripts, the `Dockerfile` or POM packaging, then CI runs the dry run.
- [ ] AC-17: Given the release workflow, then actions are pinned to commit SHAs (in the component), `actionlint` passes, and the secrets of `release` are read only by the publish job bound to `release`; the project's workflow passes them by name, never with `secrets: inherit`, which passes nothing to a reusable workflow of another owner (PROJ-26).

**Documentation**
- [ ] AC-18: Given `CHANGELOG.md`, then it exists in Keep a Changelog form with a section for `0.1.0` and an "Unreleased" section.
- [ ] AC-19: Given `README.md`, then it shows the Maven and Gradle coordinates, how to run the JAR and the image (`ofe serve` with the runner, `ofe assess`), and how to verify a release (GPG, `SHA256SUMS`, `gh attestation verify`).
- [ ] AC-20: Given `docs/operations.md`, then its release runbook describes what is specific to off-engine (what is published, its own checks, preparation, rehearsal, "Re-run failed jobs", the next-snapshot pull request, fix forward, the dry run) and refers to `java-release/README.md` of factory-pipelines for the rest, and section 6 lists the release secrets (PROJ-26).

## Edge Cases
- EC-1: The Central upload succeeds but pushing the image fails → the workflow fails; "Re-run failed jobs" in the same run repeats the publish job, which skips the version already `published` on Central and an image tag with the tested digest, and replaces a draft GitHub Release of the failed attempt (PROJ-26).
- EC-2: A release tag is pushed twice or moved → the second run fails in its first job if the version is already on Central, a GitHub Release or an image tag (PROJ-26); tags are never moved by the workflow, and before publishing it checks that the tag still points to the built commit.
- EC-3: The image scan finds a critical vulnerability without a fix → the release continues and the release notes list it; with a fix available, the release stops.
- EC-4: off-core is still a `-SNAPSHOT` in the POMs → AC-3/AC-10 fail (also guarded by the enforcer rule from `/init`).

## Technical Requirements (optional)
- ~~Reuse off-core's release scripts and workflow structure where possible~~ Since PROJ-26: the release component of factory-pipelines v0.4.0 (`.factory/release.json`); only `check-report-version`, `python-tarball` and `test-image` stay in `scripts/release/`.
- The image is built with the repository's `Dockerfile` (PROJ-2), not with a second definition.

## Open Questions
- [ ] _none_

## Product Decisions
- The release flow is off-core's: one tag, automatic checks, one approval, GPG-signed Central bundle, GitHub Release, attestations, dry run, snapshot follow-up PR (2026-12-05).
- Published: all engine modules except `e2e`, the runnable JAR, the Python reference check as tarball, and a multi-platform image with `<version>` and `<major>.<minor>` tags but no `latest` (2026-12-05).
- factory-pipelines pushes images only for deploying projects, so the release builds the image itself, runs the same test environment and E2E tests on it, and publishes exactly that tested digest (2026-12-05).
- arm64 is built but not runtime-tested; the release notes say so (2026-12-05). Since PROJ-26, `README.md` says so instead, because the shared component writes the notes (2026-12-08).
- The release moves onto the shared release component of factory-pipelines v0.4.0 (PROJ-26): Central gets the files staged before the approval, signed after it; a preflight after the approval; rehearsal tags `vX.Y.Z-rc.N`; an image SBOM per platform; `<major>.<minor>` moves only if no higher patch is released (2026-12-08).
