# PROJ-16: Release (Maven Central, Runnable JAR, GHCR Image)

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-2 (CI, image, test environment), PROJ-10 (end-to-end and conformance tests), PROJ-14 (runner, so the released image is complete)
- Follows off-core's release flow (off-core PROJ-14), which published off-core 0.1.0

## Prerequisites (human)
- [ ] GitHub environment `release` with you as required reviewer, restricted to tags `v*`
- [ ] Environment secrets `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_TOKEN`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` (the OFF release signing subkey, as for off-core; `docs/operations.md` section 6)
- [ ] After the first release: the GHCR package `off-engine` is public and linked to the repository (check under the organization's packages)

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
- [ ] AC-4: Given the GitHub Release of the tag, then it has the `CHANGELOG.md` section as notes, `ofe-<version>.jar` (the runnable JAR), `python-attribute-completeness-<version>.tar.gz` (PROJ-11) and `SHA256SUMS` covering all attached files; the notes state the image digests and that the arm64 image is built but not runtime-tested.
- [ ] AC-5: Given the image, then `ghcr.io/open-fitness-framework/off-engine` gets the tags `<version>` and `<major>.<minor>` for one multi-platform index with `linux/amd64` and `linux/arm64`, OCI labels for version, revision, source and license, an image SBOM and a build provenance attestation; no `latest` tag is created or moved.
- [ ] AC-6: Given a release, then `ofe version`, every JAR manifest's `Implementation-Version`, the image labels, `/health` (PROJ-3) and the OFE entry in a report's `tools` (PROJ-7) all show the release version.
- [ ] AC-7: Given every published JAR, the runnable JAR and the image, then GitHub artifact attestations (build provenance) exist, so that `gh attestation verify` succeeds for each with `--repo open-fitness-framework/off-engine`.

**Release flow**
- [ ] AC-8: Given the release preparation, then a helper script sets the version in all POMs and checks that `CHANGELOG.md` has a section for it; the change reaches `main` through a normal pull request.
- [ ] AC-9: Given a tag `vX.Y.Z` on a commit of `main`, then the release workflow starts; other tag forms or commits not reachable from `main` fail before any build.
- [ ] AC-10: Given a release run, then before anything is signed or uploaded it checks, and fails with a clear message otherwise: tag version equals every POM version without `-SNAPSHOT`; `CHANGELOG.md` has the section; `./mvnw -B verify` passes on Java 21 and 25; the reproducible-build check passes.
- [ ] AC-11: Given the same run, then it builds the image from the tagged commit for amd64 and arm64, starts the amd64 image with `deploy/compose.test.yml` (OFE and runner), runs the E2E tests and the image scan (no critical vulnerability with a fix available), and stops if any of these fails.
- [ ] AC-12: Given the checks pass, then the job that signs and publishes runs in the environment `release` and waits for the approval; without approval nothing is signed with the release key, uploaded or pushed.
- [ ] AC-13: Given approval, then exactly the tested image digest is pushed and tagged (no rebuild), the Maven artifacts are signed with the subkey and uploaded as one Central Portal bundle with publishing type "automatic", and the workflow waits for the portal's result and fails with its messages if validation fails.
- [ ] AC-14: Given a successful publication, then the GitHub Release of AC-4 is created, and a pull request sets all POMs to the next patch `-SNAPSHOT` version and adds an empty "Unreleased" section to `CHANGELOG.md`.

**Dry run**
- [ ] AC-15: Given the workflow started manually with `dry-run: true` and a version, or the same steps locally, then AC-1 to AC-3, AC-6, AC-10 and AC-11 run, signing uses a key generated for the run, no secret of `release` is accessed, and nothing is uploaded or pushed; the bundle is checked against the Central rules and kept as a workflow artifact.
- [ ] AC-16: Given a pull request that changes the release workflow, its scripts, the `Dockerfile` or POM packaging, then CI runs the dry run.
- [ ] AC-17: Given the release workflow, then actions are pinned to commit SHAs, `actionlint` passes, and secrets are referenced only in the job bound to `release`.

**Documentation**
- [ ] AC-18: Given `CHANGELOG.md`, then it exists in Keep a Changelog form with a section for `0.1.0` and an "Unreleased" section.
- [ ] AC-19: Given `README.md`, then it shows the Maven and Gradle coordinates, how to run the JAR and the image (`ofe serve` with the runner, `ofe assess`), and how to verify a release (GPG, `SHA256SUMS`, `gh attestation verify`).
- [ ] AC-20: Given `docs/operations.md`, then its release runbook describes AC-8 to AC-14 and the dry run, and section 6 lists the release secrets.

## Edge Cases
- EC-1: The Central upload succeeds but pushing the image fails → the workflow fails; the runbook says how to re-run only the image and GitHub Release steps for the same tag (the Central version cannot be republished).
- EC-2: A release tag is pushed twice or moved → the second run fails at AC-9/AC-10 if the version is already on Central; tags are never moved by the workflow.
- EC-3: The image scan finds a critical vulnerability without a fix → the release continues and the release notes list it; with a fix available, the release stops.
- EC-4: off-core is still a `-SNAPSHOT` in the POMs → AC-3/AC-10 fail (also guarded by the enforcer rule from `/init`).

## Technical Requirements (optional)
- Reuse off-core's release scripts and workflow structure where possible (version setting, bundle build and check, upload, throwaway GPG key for dry runs).
- The image is built with the repository's `Dockerfile` (PROJ-2), not with a second definition.

## Open Questions
- [ ] _none_

## Product Decisions
- The release flow is off-core's: one tag, automatic checks, one approval, GPG-signed Central bundle, GitHub Release, attestations, dry run, snapshot follow-up PR (2026-12-05).
- Published: all engine modules except `e2e`, the runnable JAR, the Python reference check as tarball, and a multi-platform image with `<version>` and `<major>.<minor>` tags but no `latest` (2026-12-05).
- factory-pipelines pushes images only for deploying projects, so the release builds the image itself, runs the same test environment and E2E tests on it, and publishes exactly that tested digest (2026-12-05).
- arm64 is built but not runtime-tested; the release notes say so (2026-12-05).
