# Design: PROJ-16 Release (Maven Central, Runnable JAR, GHCR Image)

**Spec:** [spec.md](spec.md)

> **Superseded in part by PROJ-26 (2026-12-08):** the release now runs on the release component of factory-pipelines v0.4.0 (`.factory/release.json`). The workflow jobs and the scripts below, except `check-report-version`, `python-tarball` and `test-image`, no longer exist; this document records the original design.

The release follows off-core's release flow (off-core PROJ-14): the same scripts, adapted to six Maven modules, plus an image part that off-core does not have. No application code changes: the versions shown by `ofe version`, the manifests, `/health` and the report already come from the build (PROJ-2, PROJ-3, PROJ-7); the release only sets the version and checks that every place shows it.

## A) Components
```
.github/workflows/release.yml            the release workflow (tag v*, manual dry run, PR dry run)
+-- prepare                              release or dry run? tag form, tag on main, version not on
|                                        Central yet (EC-2); nothing is built before this passes
+-- checks (Java 21 and 25)              version + CHANGELOG.md, ./mvnw -B verify, JAR checks
|                                        (manifests, LICENSE, `ofe version`), report `tools` version;
|                                        on Java 21 also the reproducible-build check
+-- image                                builds the multi-platform image (amd64 + arm64) once from the
|                                        Dockerfile into a registry inside the job, starts the amd64
|                                        image with deploy/compose.test.yml, checks /health, labels and
|                                        `ofe version`, runs the E2E tests and the image scan; keeps the
|                                        tested image (with its SBOM and provenance) as an OCI archive
+-- dry-run (dry runs only)              signs with a throwaway key, builds and checks the Central
|                                        bundle, keeps it as a workflow artifact; no secret, no upload
+-- publish (environment `release`)      waits for approval; signs with the subkey, checks and uploads
|                                        the bundle (automatic), waits for the portal's result
+-- push-image                           pushes exactly the tested OCI archive (no rebuild), checks the
|                                        digest, adds the <major>.<minor> tag, attests the image
+-- github-release                       notes (CHANGELOG section, image digests, arm64 note, unfixed
|                                        critical findings), ofe-<version>.jar, Python tarball,
|                                        SHA256SUMS, provenance attestations for every published JAR
+-- next-snapshot                        PR: next patch -SNAPSHOT + empty "Unreleased"

scripts/release/                         adapted from off-core, Python standard library + bash
+-- prepare, set-version, check-version  release preparation (AC-8), version and changelog checks
+-- resolve-mode                         first step of the workflow (AC-9, EC-2)
+-- check-jars                           manifests, LICENSE, `ofe version` of the runnable JAR
+-- check-report-version                 runs the Appendix A demo and reads the OFE's `tools` entry
+-- check-reproducible                   builds the committed sources twice, compares every JAR
+-- throwaway-gpg, import-signing-key    signing keys (dry run / release)
+-- build-bundle, check-bundle           Central bundle (six artifacts, e2e excluded) and its check
+-- upload-bundle                        Central Portal upload, waits for the result
+-- python-tarball                       python-attribute-completeness-<version>.tar.gz
+-- release-notes                        the GitHub Release notes
+-- next-snapshot, changelog-section     after the release
+-- dry-run                              the same steps locally, in a copy of HEAD
+-- tests/                               unit tests of the scripts (no network)

pom.xml                                  profile `release`: sources, javadoc, CycloneDX SBOM, GPG,
                                         Central bundle; off-engine-cli attaches ofe.jar as `all`;
                                         off-engine-e2e excluded from the bundle
Dockerfile                               build stage runs on the build machine's platform, so the
                                         arm64 image gets the very same JAR and builds without
                                         emulating Maven
CHANGELOG.md, README.md, docs/operations.md (runbook), docs/stack.md (amd64 + arm64)
```

## B) Data Model
Nothing is stored by the application. The workflow hands files between jobs as workflow artifacts:
- the tested image as an OCI archive (index with amd64, arm64, SBOM and provenance), kept 7 days so that a failed image push can be re-run (EC-1);
- the Central bundle (dry runs: kept 14 days as the checked result);
- the JARs and the Python tarball for the GitHub Release.

## C) Technical Decisions
- **Reuse off-core's scripts:** the same flow, messages and tests; the maintainer knows them already. Changed: module list, the runnable JAR's classifier `all`, e2e not published, the image part.
- **One image build, tested and pushed by digest:** the image is built once into a registry that lives only inside the test job, tested by its digest and saved as an OCI archive. After approval the archive is copied to GHCR with unchanged digests, and the workflow compares the pushed digest with the tested one. Nothing is rebuilt after the tests.
- **Image push after the Central upload, in its own job:** if the push fails (EC-1), "Re-run failed jobs" repeats only the image push, the GitHub Release and the snapshot PR; the Central part is not repeated.
- **The Dockerfile's build stage runs on the native platform:** the JAR does not depend on the CPU, so both platforms get the same JAR, and the arm64 build does not run Maven under emulation (which would take a long time).
- **Image scan:** Trivy (the pinned action of factory-pipelines) on the tested amd64 image: critical findings with a fix stop the release; critical findings without a fix are listed in the release notes (EC-3).
- **Dry run = same jobs:** a manual run with `dry-run: true` and PRs that touch the release setup run prepare, checks, image and dry-run; the publish jobs do not run and no secret is referenced.

## D) Dependencies
- Maven plugins in the `release` profile only (build time, not in the published runtime dependencies): `maven-source-plugin`, `cyclonedx-maven-plugin`, `maven-gpg-plugin`, `central-publishing-maven-plugin` (same versions as off-core), `build-helper-maven-plugin` (attaches the runnable JAR).
- Pinned GitHub Actions: `docker/setup-qemu-action`, `docker/setup-buildx-action`, `docker/build-push-action`, `aquasecurity/trivy-action`, `actions/attest-build-provenance`; `skopeo` from the runner image copies the OCI archive.

## E) Backend Needed?
No. This feature is build and release automation.

## F) Operations
- **New dependencies → health check:** none (Central Portal and GHCR are release targets, not runtime dependencies).
- **New state → `state`:** none.
- **New secrets (names only):** `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_TOKEN`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`, already listed in `docs/operations.md` section 6; GitHub environment secrets of `release`, referenced only in the job `publish`.
- **Feature flag:** none.
- `.factory/delivery.json` is unchanged: the delivery pipeline keeps building and testing the amd64 image on every PR; the release builds its own multi-platform image (product decision in the spec).

## Decision Log
- **Decision:** carry the tested image between jobs as an OCI archive copied with `skopeo --preserve-digests` | **Alternative:** push to GHCR under a temporary tag before the approval, retag after | **Trade-off:** a large workflow artifact, but nothing reaches GHCR without approval (AC-12) (2026-12-07)
- **Decision:** the runnable JAR is attached with classifier `all` in the release profile; `target/ofe.jar` stays as it is | **Alternative:** let the shade plugin attach it | **Trade-off:** one more build plugin, but the image, the E2E tests and the dev command keep using `ofe.jar` unchanged (2026-12-07)
- **Decision:** check the report's `tools` version with the Appendix A demo | **Alternative:** a new Java test | **Trade-off:** reuses the existing end-to-end path with the released JAR instead of a test that sees only the classpath (2026-12-07)
- **Decision:** scan only the amd64 image | **Alternative:** scan both platforms | **Trade-off:** both images have the same base and packages; amd64 is the tested platform, the notes say arm64 is built but not runtime-tested (2026-12-07)
