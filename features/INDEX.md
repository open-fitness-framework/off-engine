# Features

> Central overview. `/init` created the feature map, `/write-spec` writes the specs, the factory maintains the status.

Next free ID: PROJ-29

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Done | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment (Java 21/25, image, OFE + runner in compose, minimal `serve`) | Platform | Done | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check (`signing-key`, `storage`, `runner`, `gateway-jwks`, `ofc`) | Platform | Done | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Snapshot binding: manifest format v1, `bind`, `verify-binding` (incl. `--from-report`, `--from-request`, `--decision`) | Product | Done | [PROJ-4-snapshot-binding](PROJ-4-snapshot-binding/) |
| PROJ-5 | Issuer configuration, software keys, JWKS export and rotation (`keys`) | Product | Done | [PROJ-5-issuer-keys-jwks](PROJ-5-issuer-keys-jwks/) |
| PROJ-6 | Check SPI, definition registry, in-process plug-ins, result validation, crashes and unexecuted statements | Product | Done | [PROJ-6-check-spi-registry](PROJ-6-check-spi-registry/) |
| PROJ-7 | Assessment orders (incl. profiles), report building and signing (`assess`) | Product | Done | [PROJ-7-orders-reports-assess](PROJ-7-orders-reports-assess/) |
| PROJ-8 | Evidence: evidence items, evidence store, size limits | Product | Done | [PROJ-8-evidence](PROJ-8-evidence/) |
| PROJ-9 | Schema conformity and attribute completeness checks with definitions, hardened parsers, forbidden-apis | Product | Done | [PROJ-9-first-checks](PROJ-9-first-checks/) |
| PROJ-10 | Spec example end to end (Appendix A, evaluator FIT / NOT_FIT) and off-conformance issuer adapter | Product | Done | [PROJ-10-appendix-a-e2e-conformance](PROJ-10-appendix-a-e2e-conformance/) |
| PROJ-11 | External check protocol v1 and Python reference check | Product | Done | [PROJ-11-external-check-protocol](PROJ-11-external-check-protocol/) |
| PROJ-12 | Snapshot downloads: HTTPS file list, SSRF controls, private-host allowlist, binding check | Product | Done | [PROJ-12-snapshot-downloads](PROJ-12-snapshot-downloads/) |
| PROJ-13 | HTTP service: job API, OpenAPI 3.1, gateway JWT, JWKS and evidence endpoints | Product | Done | [PROJ-13-http-service](PROJ-13-http-service/) |
| PROJ-14 | Check runner (`ofe runner`, Unix socket, job volume) | Product | Done | [PROJ-14-check-runner](PROJ-14-check-runner/) |
| PROJ-15 | Application observability: JSON logs, `/metrics` | Product | Done | [PROJ-15-observability](PROJ-15-observability/) |
| PROJ-16 | Release: Maven Central, runnable JAR, GHCR image | Product | Done | [PROJ-16-release](PROJ-16-release/) |
| PROJ-17 | Publishing to the OFC (`publish`): reports and evidence, from `ofe publish` and after every job of `serve` | Product | Done | [PROJ-17-ofc-publishing](PROJ-17-ofc-publishing/) |
| PROJ-18 | Publishing the OFE's own artifacts to the OFC (manifest format, method document, shipped definitions, check configuration) with the collision rule, at every start of `serve` and with `ofe publish --artifacts` | Product | Done | [PROJ-18-ofc-artifact-publishing](PROJ-18-ofc-artifact-publishing/) |
| PROJ-19 | Plug-in isolation: plug-in manifest v1, no plug-in code in the OFE process with the runner, plug-in `DefinitionPlugin`s in the runner (runner protocol v3), JAR digests in the registry digest, `checks list --verify` | Product | Done | [PROJ-19-plugin-isolation](PROJ-19-plugin-isolation/) |
| PROJ-20 | Fresh check workers per job in the runner: one worker JVM per source (built-ins, each plug-in JAR) and job, no check code in the long-lived runner, nothing carried into the next job, no tampering between sources, `checkWorkerMaxHeap` | Product | Done | [PROJ-20-runner-workers](PROJ-20-runner-workers/) |
| PROJ-21 | Plug-in allowlist: opt-in `pluginAllowlist` of SHA-256 digests, unlisted JARs refused before parsing (`PLUGIN_NOT_ALLOWED`), checked bytes are the used bytes, `checks list` shows the entry to approve | Product | Done | [PROJ-21-plugin-allowlist](PROJ-21-plugin-allowlist/) |
| PROJ-22 | Implementation digests in reports: `assessment.tools` names the exact build of each check (JAR or check directory digest), so that trust policies can pin implementations; needs an issue on the specification repository first | Product | Roadmap | – |
| PROJ-23 | KMS / HSM signer: a `Signer` that keeps the private key outside the OFE process, so that even code running in the OFE can never take the key away | Product | Roadmap | – |
| PROJ-24 | External check protocol v2 with artifact access: declared artifact pointers (`artifactParameters`), verified read-only copies in the process's private directory, v1 unchanged, `ofe check-protocol --version 2` | Product | Done | [PROJ-24-external-check-protocol-v2](PROJ-24-external-check-protocol-v2/) |
| PROJ-25 | Pinning external check directories: a digest of each external check directory in the registry digest and allowlist entries for it (how links and files outside the directory count is decided in the spec) | Product | Roadmap | – |
| PROJ-26 | Release on the shared release component of factory-pipelines v0.4.0 (`java-release.yml`): Central from the build stage, signed after approval, rehearsal tags `vX.Y.Z-rc.N`, image SBOM per platform; only the project's own release scripts stay | Platform | Done | [PROJ-26-shared-release-component](PROJ-26-shared-release-component/) |
| PROJ-27 | Runner layout fixes (#97, #98): job deadline from the runner's `checkParallelism` and `checkTimeout` (runner protocol v5), optimizing JIT compiler (C2) in check workers | Product | Done | [PROJ-27-runner-deadline-worker-jit](PROJ-27-runner-deadline-worker-jit/) |
| PROJ-28 | CA file for the gateway JWKS fetch (#114): `gatewayCaFile` with extra CA certificates trusted in addition to the JDK's, so that a gateway behind an internal CA works | Product | Planned | [PROJ-28-gateway-ca-file](PROJ-28-gateway-ca-file/) |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-4 ∥ PROJ-5 ∥ PROJ-6 → PROJ-7 → PROJ-8 ∥ PROJ-12 → PROJ-9 → PROJ-10
P1: PROJ-11 (after PROJ-10) ∥ PROJ-13 (after PROJ-8, PROJ-12) → PROJ-14 (after PROJ-11, PROJ-13) → PROJ-3 ∥ PROJ-15 → PROJ-16
P2: PROJ-17 (after PROJ-15 and off-catalogue PROJ-7, report ingest) → PROJ-18 (after PROJ-17 and off-catalogue PROJ-6, definition publication)
P3: PROJ-19 (after PROJ-14, PROJ-15)
P4, secure check execution: PROJ-21 → PROJ-20 → PROJ-24 (specs done; one at a time) → PROJ-25 (after PROJ-21) → PROJ-22 (after PROJ-21, PROJ-25 and a specification issue) · PROJ-23 independent
Release: PROJ-26 (after PROJ-16; the shared release component of factory-pipelines v0.4.0)
Fixes: PROJ-27 (#97, #98; after PROJ-20) · PROJ-28 (#114; after PROJ-17; needed by off-deploy PROJ-8)
Product features start as soon as PROJ-2 is done.
```

Dependencies in detail (summary of each spec's own Dependencies section, which decides; check it before every handover): PROJ-2 ← 1 · PROJ-3 ← 2, 5, 8, 13, 14 · PROJ-7 ← 4, 5, 6 · PROJ-8 ← 5, 6, 7 · PROJ-9 ← 6, 7, 8 · PROJ-10 ← 4, 5, 6, 7, 8, 9 · PROJ-11 ← 6, 7, 8, 9, 10 · PROJ-12 ← 4, 7 · PROJ-13 ← 2, 5, 7, 8, 12 · PROJ-14 ← 6, 8, 11, 13 · PROJ-15 ← 13, 14 · PROJ-16 ← 2, 10, 14 · PROJ-17 ← 3, 5, 7, 8, 13, 15 and off-catalogue PROJ-5, PROJ-7, PROJ-16 · PROJ-18 ← 3, 4, 7, 9, 11, 15, 17 and off-catalogue PROJ-4, PROJ-5, PROJ-6, PROJ-16 · PROJ-19 ← 6, 7, 10, 11, 14, 15, 18 · PROJ-20 ← 6, 8, 11, 14, 15, 19 · PROJ-21 ← 6, 14, 15, 19 · PROJ-24 ← 6, 11, 14 · PROJ-26 ← 2, 10, 11, 16 · PROJ-27 ← 6, 14, 15, 20 · PROJ-28 ← 3, 13, 17 · Roadmap (provisional until each spec is written): PROJ-22 ← 19, 21, 25 and an off-specification issue · PROJ-23 ← 5 · PROJ-25 ← 4, 11, 21

The JSON shapes of the manifest format (PROJ-4), the external check protocol (PROJ-11) and the plug-in manifest (PROJ-19) are decided in their `/write-spec` interviews.

**Status:** Roadmap (planned) → Planned (spec done) → Architected → In Progress → In Review → Approved (QA passed) → Deployed
