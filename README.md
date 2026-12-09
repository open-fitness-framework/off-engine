# off-engine

The OFF Engine (OFE) is the evidence producer of the [Open Fitness Framework (OFF)](https://github.com/open-fitness-framework/off-specification) reference implementation. It takes the assessor and report issuer roles of the specification. It is built on the shared library [off-core](https://github.com/open-fitness-framework/off-core).

The OFE:

- **binds data asset snapshots:** it computes content or manifest digests (`bind`), and lets consumers check downloaded data against an evaluated binding (`verify-binding`);
- **runs fitness checks** for the statements in an assessment order, usually copied verbatim from a fitness profile. Checks are in-process Java plug-ins or external programs in any language, called through a JSON protocol;
- **issues signed fitness reports:** it builds and validates the test and measurement records and signs them as VC 2.0 credentials (ES256 JWS). A crashing check is reported as inconclusive, never as a failure;
- **publishes its issuer keys** as a JWKS document, and optionally publishes reports, evidence and its own artifacts (manifest format, method document, definitions, check configuration) to the [off-catalogue](https://github.com/open-fitness-framework/off-catalogue).

The OFE produces evidence only. It never reads thresholds or decides fitness; that is the job of the [off-evaluator](https://github.com/open-fitness-framework/off-evaluator).

The first version covers the OFF core. It ships schema-conformity and attribute-completeness checks for CSV and GeoPackage data, a CLI and an optional HTTP job API.

**Status:** the OFF core of specification `0.3-draft` is implemented; the current release is `0.2.0`. [CHANGELOG.md](CHANGELOG.md) lists what each version contains.

## Installing

Every release is published three ways, from one tagged commit (replace `0.2.0` with the [latest version](https://github.com/open-fitness-framework/off-engine/releases)):

- **Maven modules** on Maven Central (Java 21 or newer), each with sources and javadoc JARs, GPG signatures and a CycloneDX SBOM (classifier `cyclonedx`);
- **the runnable JAR** `ofe-<version>.jar` and the Python reference check `python-attribute-completeness-<version>.tar.gz` on the [GitHub Release](https://github.com/open-fitness-framework/off-engine/releases), with the image SBOM of each platform (`off-engine-<version>-image-amd64.spdx.json`, `…-arm64.spdx.json`) and `SHA256SUMS`;
- **the image** `ghcr.io/open-fitness-framework/off-engine:<version>` (also `:<major>.<minor>`, which points to the highest released patch of that line; there is no `latest` tag) for `linux/amd64` and `linux/arm64`. Only the amd64 image is runtime-tested before a release; the arm64 image is built from the same sources and contains the same JAR.

### Maven and Gradle

Embed the engine (`off-engine-core`) or write a check plug-in against the SPI (`off-engine-spi`). The other modules are `off-engine-checks` (the first checks), `off-engine-server` (HTTP adapter) and `off-engine-cli` (the CLI; classifier `all` is the runnable JAR).

Maven:

```xml
<dependency>
  <groupId>org.open-fitness-framework</groupId>
  <artifactId>off-engine-core</artifactId>
  <version>0.2.0</version>
</dependency>
```

Gradle (Kotlin DSL):

```kotlin
implementation("org.open-fitness-framework:off-engine-core:0.2.0")
```

Gradle (Groovy DSL):

```groovy
implementation 'org.open-fitness-framework:off-engine-core:0.2.0'
```

For a plug-in, use `off-engine-spi` the same way. Every plug-in JAR carries a plug-in manifest `META-INF/ofe/plugin-manifest.json` (format: `ofe plugin-manifest`; how to write it: the Javadoc of the package `org.openfitnessframework.off.engine.spi`). `ofe checks list` shows each plug-in check with the SHA-256 of its JAR; `ofe checks list --verify` also loads the classes and checks them against the manifest (this runs plug-in code).

**Plug-in trust model.** With the runner (`ofe serve`, the default), plug-in code runs only in the runner: the OFE reads only the manifests. In the CLI (`ofe assess`, `ofe checks list --verify`) and with `checks.runner=local`, all plug-in code runs in the process that holds the signing key, and the OFE warns with `checks.plugins_in_process`. Installing a plug-in JAR is a trust decision.

**Plug-in allowlist.** Name the exact plug-in builds an OFE accepts with `pluginAllowlist` (configuration file), `OFE_PLUGIN_ALLOWLIST` (comma-separated) or `--plugin-allow` (repeatable), each entry `sha-256:<64 lowercase hex>` of a JAR file. With an allowlist, every unlisted JAR stops startup with `PLUGIN_NOT_ALLOWED` before it is opened, and the OFE and the runner use only the checked bytes until a restart; an empty allowlist is `INVALID_CONFIG`. Get an entry from `ofe checks list` (it shows each JAR's entry and status `allowed`, `not allowed` or `no allowlist` without running plug-in code) or from `sha256sum` of the JAR. Give the runner the same allowlist. Without an allowlist every JAR is accepted as before, and `ofe serve` and `ofe runner` warn with `checks.allowlist_missing`; entries without a JAR warn with `checks.allowlist_unused`. We recommend an allowlist for `ofe serve` with third-party plug-ins (details: `docs/operations.md`).

### The runnable JAR

```
VERSION=0.2.0
curl -fLO "https://github.com/open-fitness-framework/off-engine/releases/download/v$VERSION/ofe-$VERSION.jar"
java -jar "ofe-$VERSION.jar" version
java -jar "ofe-$VERSION.jar" keys generate --issuer https://issuer.example.org/ofe --out signing-key.jwk
java -jar "ofe-$VERSION.jar" bind buildings.gpkg --out binding.json \
  --asset-id https://data.example.org/buildings \
  --representation-id https://data.example.org/buildings/geopackage \
  --snapshot-id https://data.example.org/buildings/snapshots/2026-11-01
java -jar "ofe-$VERSION.jar" assess --issuer https://issuer.example.org/ofe --signing-key signing-key.jwk \
  --profile-file profile.json --data buildings.gpkg --binding binding.json --out report.jws
```

`ofe assess` runs the checks locally (in the CLI's own process, plug-in code included); `ofe --help` lists every command. The same JAR is on Maven Central as `off-engine-cli-<version>-all.jar`.

### The image: `ofe serve` with the runner

The image runs `ofe serve` by default and `ofe runner` (the check runner) from the same image. When the OFE serves HTTP, check execution and all plug-in code run only in the runner: a second container without network, sharing the job volume (runner protocol v5, whose `hello` tells the OFE the runner's `checkParallelism` and `checkTimeout`, so the runner's values govern the job deadline; the `ofe` container registers plug-ins from their manifests and runs none of their code). `deploy/compose.test.yml` is a complete example with test values (a generated signing key, a test health token, a gateway that cannot be reached):

```
IMAGE=ghcr.io/open-fitness-framework/off-engine:0.2.0 docker compose -f deploy/compose.test.yml up -d
curl -fsS http://localhost:8080/readyz
```

For a real deployment, take the users, limits and mounts of that file and the settings and secrets in [docs/operations.md](docs/operations.md). Every CLI command also runs from the image, for example:

```
docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/work" -w /work ghcr.io/open-fitness-framework/off-engine:0.2.0 \
  ofe assess --issuer https://issuer.example.org/ofe --signing-key signing-key.jwk \
  --profile-file profile.json --data buildings.gpkg --binding binding.json --out report.jws
```

## External checks: protocol v1 and v2

External checks are programs in any language that the OFE runs as separate processes: one JSON request on stdin, one JSON response on stdout. Each check lives in its own directory below the external-checks directory (`--external-checks-dir`, `OFE_EXTERNAL_CHECKS_DIR`) with a declaration `check.json`, its definition documents in `definitions/` and its program. The declaration chooses the protocol with `protocol`:

- **v1** (`https://open-fitness-framework.org/ofe/check-protocol/v1`) stays supported unchanged. `ofe check-protocol` prints its schema (also `--version 1`).
- **v2** (`https://open-fitness-framework.org/ofe/check-protocol/v2`) is v1 plus access to pinned artifacts named in the statement's parameters, such as a schema bundle or codelist snapshots. `ofe check-protocol --version 2` prints its schema, `--ref` its `ArtifactRef`.

A v2 declaration names, as JSON Pointers into `parameters`, where artifact references sit; a segment `*` matches every element of an array:

```json
{
  "id": "https://checks.example.org/codelist-check",
  "version": "1.0.0",
  "protocol": "https://open-fitness-framework.org/ofe/check-protocol/v2",
  "definitions": [{"id": "https://defs.example.org/codelists/1.0", "digest": {"algorithm": "sha-256", "value": "…"}}],
  "command": ["./check.py"],
  "artifactParameters": ["/schema", "/codelists/*"]
}
```

Before the process starts, the OFE resolves every `ArtifactRef` these pointers match exactly as for Java checks: only from the configured artifact directories (`--artifact-dir`, `OFE_ARTIFACT_DIRS`), verified against id and digest, at most 16 MiB, nothing downloaded. The request then lists them in `artifacts`, each once and sorted by id and digest: `{"artifact": <ArtifactRef>, "path": "<absolute path>"}` for a read-only copy of the verified bytes inside the process's private directory, or `{"artifact": <ArtifactRef>, "available": false}` (missing, other bytes, too large or unreadable; no reason). The copies are deleted with the private directory; the process never gets a path into the artifact directories, and the request never carries artifact contents. `ofe checks list` shows each external check's protocol version and, for v2, its pointers. Details in [docs/operations.md](docs/operations.md).

## Verifying a release

**GPG signature** (every file on Maven Central has a `.asc`). The Maven artifacts are signed with the CI signing subkey of the OFF release key (the same key as off-core), published on `keys.openpgp.org` and `keyserver.ubuntu.com`; `gpg` shows the primary key's fingerprint as the signer:

```
VERSION=0.2.0
BASE="https://repo.maven.apache.org/maven2/org/open-fitness-framework/off-engine-core/$VERSION"
curl -fLO "$BASE/off-engine-core-$VERSION.jar"
curl -fLO "$BASE/off-engine-core-$VERSION.jar.asc"
gpg --keyserver hkps://keys.openpgp.org --auto-key-retrieve --verify "off-engine-core-$VERSION.jar.asc" "off-engine-core-$VERSION.jar"
```

**Checksums** of the GitHub Release files:

```
curl -fLO "https://github.com/open-fitness-framework/off-engine/releases/download/v$VERSION/SHA256SUMS"
sha256sum --check --ignore-missing SHA256SUMS
```

**Build provenance:** every published JAR, the runnable JAR, the Python tarball and the image have a GitHub artifact attestation. It proves that the file was built by the release workflow of this repository from the tagged commit. Releases after 0.2.0 are built by the release component of factory-pipelines, a reusable workflow that this repository's release workflow calls; that workflow signs the attestations, so `gh attestation verify` needs `--signer-repo thorsten-reitz/factory-pipelines` besides `--repo` (the commands in those release notes lack it). For 0.1.0 and 0.2.0, leave `--signer-repo` out:

```
SIGNER="--signer-repo thorsten-reitz/factory-pipelines"   # empty for 0.1.0 and 0.2.0
gh attestation verify "ofe-$VERSION.jar" --repo open-fitness-framework/off-engine $SIGNER
gh attestation verify "off-engine-core-$VERSION.jar" --repo open-fitness-framework/off-engine $SIGNER
gh attestation verify "oci://ghcr.io/open-fitness-framework/off-engine:$VERSION" --repo open-fitness-framework/off-engine $SIGNER
```

The image digests (the index and each platform) are in the release notes; pull by digest (`docker pull ghcr.io/open-fitness-framework/off-engine@sha256:…`) to get exactly the tested image. Only the amd64 image is runtime-tested (test environment and E2E tests); the arm64 image is built and scanned, not started.

**SBOMs:** every Maven module has a CycloneDX SBOM on Maven Central (classifier `cyclonedx`). The image has an SPDX SBOM per platform, attached to the GitHub Release and attested; the image also carries the SBOM and provenance of its build (`docker buildx imagetools inspect ghcr.io/open-fitness-framework/off-engine:$VERSION --format '{{ json .SBOM }}'`):

```
gh attestation verify "oci://ghcr.io/open-fitness-framework/off-engine:$VERSION" --repo open-fitness-framework/off-engine $SIGNER \
  --predicate-type https://spdx.dev/Document/v2.3
```

## The specification's example (Appendix A)

After a build (`./mvnw -B -DskipTests install`), `scripts/appendix-a-demo` runs OFF 0.3 Appendix A by hand with the real OFE: it binds a GeoPackage of 1,000 buildings (987 with a height), issues a signed report with `ofe assess`, verifies it with off-core and prints both decisions of off-core's evaluator: `FIT` for the profile with threshold 0.98, `NOT_FIT` for the copy with 0.995. The fixtures and their generator (`scripts/generate-appendix-a-fixtures`) are in `off-engine-e2e/src/test/resources/appendix-a/`.

## Conformance

`ofe conformance info` and `ofe conformance sign` are the OFE's adapter for the [off-conformance](https://github.com/open-fitness-framework/off-conformance) suite (class `core-issuer`). CI runs the pinned suite release against the built JAR; locally:

```
uv run --locked off-conformance run --adapter "java -jar <repo>/off-engine-cli/target/ofe.jar conformance" --class core-issuer --report-dir reports
```
