# QA Report: PROJ-16 Release (Maven Central, Runnable JAR, GHCR Image) (#70)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07 · **Commit:** `3ab00e6` (CI run of PR #71; local dry run on `00ab82b`, the same code without the documentation commit)

## Result
**Production-ready:** Yes, for everything a dry run can show. The steps after the approval (signing with the release subkey, Central upload, GHCR push, attestations, GitHub Release, snapshot PR) can only run with the first real tag; they are listed under "Verified with the first release".
- Acceptance criteria: 15 of 20 passed in the dry run; 5 can only be verified with the first release (no failure)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (two problems found and fixed during the build, see below)

## How it was tested
- **Local dry run** `scripts/release/dry-run` (version 0.1.0, throwaway GPG key): set the version, version + changelog check, `./mvnw -B verify`, JAR checks, report `tools` version, reproducibility check, signed bundle, bundle check with signature verification. Passed.
- **Release dry run in CI** (workflow `release` on PR #71, a pull request that changes the release workflow, AC-16): jobs "Mode and tag", "Release checks (Java 21)", "Release checks (Java 25)", "Image (amd64 + arm64; amd64 tested)" and "Dry run (throwaway key, no upload)" all green. The publish jobs were skipped (dry run).
- **Script tests** (`python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests`): 49 tests, all green (also run in the job "Mode and tag").
- `factory-verify` on `3ab00e6`: format, build, delivery-config, actionlint, hadolint, compose config, secret scan all green.

## Acceptance Criteria
- ✅ AC-1: the bundle has exactly 34 files: `off-engine-parent` (POM) and `off-engine-spi`, `-core`, `-checks`, `-server`, `-cli` (POM, JAR, `-sources.jar`, `-javadoc.jar`), `off-engine-cli-0.1.0-all.jar`, each with `.asc`, `.md5`, `.sha1` (checksums and signatures verified); no `off-engine-e2e`, no test JARs (`check-bundle`, local and CI).
- ✅ AC-2: every module has `-cyclonedx.json` and `-cyclonedx.xml`; the JSON lists exactly the module's runtime dependencies with versions, compared with Maven's runtime dependency list (`check-bundle --runtime-deps`).
- ✅ AC-3: every POM in the bundle has name, description, URL, Apache-2.0, developers, SCM and issue management (own or from the parent) and no `SNAPSHOT` (`check-bundle`; `check-version` checks the POMs of the tree; the enforcer rule keeps off-core released).
- ✅ AC-4 (dry run): `ofe-0.1.0.jar`, `python-attribute-completeness-0.1.0.tar.gz` (the check without its tests, plus LICENSE; reproducible) and `SHA256SUMS` built; the notes preview has the CHANGELOG section, the image digests and the arm64 note (job summary of the dry run). The real GitHub Release: with the first release.
- ⏳ AC-5: the image job built one multi-platform index with `linux/amd64` and `linux/arm64` (digests in the job log), with SBOM and provenance attestations, OCI labels version, revision, source and license checked. Pushing `0.1.0` and `0.1` to GHCR (no `latest`) happens only after approval: with the first release.
- ✅ AC-6: `ofe version` of the runnable JAR (`check-jars`) and in the image, `Implementation-Version` of every JAR, the image labels, `/health` of the started image and the OFE entry in a report's `tools` (Appendix A demo) all showed `0.1.0` (local and CI).
- ⏳ AC-7: attestation steps are in the workflow (every published JAR, `ofe-<version>.jar`, the tarball, the image). `gh attestation verify` can only be run after the first release.
- ✅ AC-8: `scripts/release/prepare` and `set-version` set the version in all 7 POMs and check the CHANGELOG section (script tests; used by the dry runs).
- ✅ AC-9: `resolve-mode` accepts only `v<major>.<minor>.<patch>` on a commit of `main`; other tags, branch pushes and commits off `main` fail before any build (script tests).
- ✅ AC-10: version check, CHANGELOG check, `./mvnw -B verify` on Java 21 and 25 and the reproducible-build check (all 6 published JARs built twice, byte-identical) ran before any signing in CI.
- ✅ AC-11: the image was built from the commit for amd64 and arm64; the amd64 image ran with `deploy/compose.test.yml` (OFE and runner), the E2E tests passed against it (60+ tests incl. `ContainerRunnerE2EIT` and `HealthContainerE2EIT`, none skipped) and the Trivy scan found no critical vulnerability.
- ⏳ AC-12: the job "Publish to Maven Central" is bound to the environment `release`; jobs after it depend on it. The wait for approval can only be seen with a real tag.
- ⏳ AC-13: push of the saved image by digest with a digest comparison, signing with the subkey, one bundle with publishing type AUTOMATIC and waiting for the portal's result (script tests against a fake portal). Real run: with the first release.
- ⏳ AC-14: GitHub Release and snapshot PR jobs are in the workflow; `next-snapshot` is covered by script tests. Real run: with the first release.
- ✅ AC-15: the manual/PR dry run ran AC-1 to AC-3, AC-6, AC-10 and AC-11 with a throwaway key, without any `release` secret, uploaded and pushed nothing; the bundle is kept as the artifact `release-0.1.0-dry-run`. Locally: `scripts/release/dry-run` passed.
- ✅ AC-16: this PR (it changes the release workflow, its scripts, the Dockerfile and POMs) ran the dry run in CI.
- ✅ AC-17: every action is pinned to a commit SHA, `actionlint` passes, `secrets.` appears only in the job `publish` (environment `release`).
- ✅ AC-18: `CHANGELOG.md` in Keep a Changelog form with `[Unreleased]` and `[0.1.0]`.
- ✅ AC-19: README: Maven and Gradle coordinates, the runnable JAR, the image with the runner (`ofe serve`) and `ofe assess`, verifying (GPG, `SHA256SUMS`, `gh attestation verify`).
- ✅ AC-20: `docs/operations.md` section 10 has the release runbook (AC-8 to AC-14, EC-1, dry run in CI and locally); section 6 lists the release secrets and that only the job `publish` references them.

## Edge Cases
- ✅ EC-1: the image push, GitHub Release and snapshot PR are separate jobs after the Central upload; the runbook explains "Re-run failed jobs" for the same tag (the tested image is kept 7 days).
- ✅ EC-2: `resolve-mode` fails for a tag whose version is already on Maven Central (and if Central cannot be asked); the workflow never moves tags (script tests with a fake Central).
- ✅ EC-3: the release notes list critical findings without a fix; a critical finding with a fix fails the scan step (`release-notes` tests; scan step with `ignore-unfixed` and `exit-code 1`).
- ✅ EC-4: a `-SNAPSHOT` anywhere in the POMs fails `check-version` and `check-bundle`; the enforcer rule `requireReleaseDeps` keeps off-core released.

## Problems found and fixed during the build
- `off-engine-core`'s JAR had no `META-INF/LICENSE` (its own resource list replaced the parent's). Added; `check-jars` now checks it for every JAR.
- The SBOMs of `off-engine-core` and `off-engine-server` listed dependencies that Maven's own runtime list did not, because test-scope declarations of `json-schema-validator` and `off-engine-spi` hid dependencies that consumers get anyway (through off-core and core). The redundant test-scope declarations are removed; the SBOM is unchanged and now matches.
- The test JARs of core and checks (needed by `off-engine-e2e` in the reactor) would have been published; `build-bundle` removes them from the bundle and `check-bundle` rejects any unexpected file.

## Security
- No secret is referenced outside the job `publish`; dry runs generate a throwaway GPG key per run, never commit it and delete it at the end. The passphrase is passed only through `MAVEN_GPG_PASSPHRASE`.
- Nothing reaches GHCR before the approval: the image is built into a registry that exists only inside the test job and is copied to GHCR only by the job after `publish`, with a digest comparison.
- `persist-credentials: false` everywhere except the snapshot PR job, which has to push its branch.

## Automated Tests
- Script tests: 49 (set-version, check-version, prepare, changelog, next-snapshot, resolve-mode with fake Central, upload with fake portal, signing keys, check-bundle against the real POMs, check-jars with a fake runnable JAR, Python tarball, release notes, report version).
- Maven build and E2E: unchanged tests, all green in CI (verify on 21/25, E2E against the release image and in the delivery pipeline).

## Verified with the first release
AC-5 (push and tags on GHCR), AC-7 (`gh attestation verify`), AC-12 (wait for approval), AC-13 (signing with the subkey, Central upload, portal result, image push by digest) and AC-14 (GitHub Release, snapshot PR) need the prerequisites of the spec (environment `release`, secrets) and a real tag.
