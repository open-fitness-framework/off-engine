# Features

> Central overview. `/init` created the feature map, `/write-spec` writes the specs, the factory maintains the status.

Next free ID: PROJ-18

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Approved | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment (Java 21/25, image, OFE + runner in compose, minimal `serve`) | Platform | Approved | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check (`signing-key`, `storage`, `runner`, `gateway-jwks`, `ofc`) | Platform | Planned | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Snapshot binding: manifest format v1, `bind`, `verify-binding` (incl. `--from-report`, `--from-request`, `--decision`) | Product | Approved | [PROJ-4-snapshot-binding](PROJ-4-snapshot-binding/) |
| PROJ-5 | Issuer configuration, software keys, JWKS export and rotation (`keys`) | Product | Approved | [PROJ-5-issuer-keys-jwks](PROJ-5-issuer-keys-jwks/) |
| PROJ-6 | Check SPI, definition registry, in-process plug-ins, result validation, crashes and unexecuted statements | Product | Approved | [PROJ-6-check-spi-registry](PROJ-6-check-spi-registry/) |
| PROJ-7 | Assessment orders (incl. profiles), report building and signing (`assess`) | Product | Approved | [PROJ-7-orders-reports-assess](PROJ-7-orders-reports-assess/) |
| PROJ-8 | Evidence: evidence items, evidence store, size limits | Product | In Progress | [PROJ-8-evidence](PROJ-8-evidence/) |
| PROJ-9 | Schema conformity and attribute completeness checks with definitions, hardened parsers, forbidden-apis | Product | Planned | [PROJ-9-first-checks](PROJ-9-first-checks/) |
| PROJ-10 | Spec example end to end (Appendix A, evaluator FIT / NOT_FIT) and off-conformance issuer adapter | Product | Planned | [PROJ-10-appendix-a-e2e-conformance](PROJ-10-appendix-a-e2e-conformance/) |
| PROJ-11 | External check protocol v1 and Python reference check | Product | Planned | [PROJ-11-external-check-protocol](PROJ-11-external-check-protocol/) |
| PROJ-12 | Snapshot downloads: HTTPS file list, SSRF controls, private-host allowlist, binding check | Product | Planned | [PROJ-12-snapshot-downloads](PROJ-12-snapshot-downloads/) |
| PROJ-13 | HTTP service: job API, OpenAPI 3.1, gateway JWT, JWKS and evidence endpoints | Product | Planned | [PROJ-13-http-service](PROJ-13-http-service/) |
| PROJ-14 | Check runner (`ofe runner`, Unix socket, job volume) | Product | Planned | [PROJ-14-check-runner](PROJ-14-check-runner/) |
| PROJ-15 | Application observability: JSON logs, `/metrics` | Product | Planned | [PROJ-15-observability](PROJ-15-observability/) |
| PROJ-16 | Release: Maven Central, runnable JAR, GHCR image | Product | Planned | [PROJ-16-release](PROJ-16-release/) |
| PROJ-17 | Publishing to the OFC (`publish`) | Product | Roadmap | |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-4 ∥ PROJ-5 ∥ PROJ-6 → PROJ-7 → PROJ-8 ∥ PROJ-9 → PROJ-10
P1: PROJ-11 ∥ PROJ-12 → PROJ-13 → PROJ-14 → PROJ-3 ∥ PROJ-15 → PROJ-16
P2: PROJ-17 (waits for the off-catalogue publisher API)
Product features start as soon as PROJ-2 is done.
```

Dependencies in detail: PROJ-2 ← 1 · PROJ-3 ← 2, 13, 14 · PROJ-7 ← 4, 5, 6 · PROJ-8 ← 7 · PROJ-9 ← 6, 8 · PROJ-10 ← 7, 9 · PROJ-11 ← 6, 7 · PROJ-12 ← 4 · PROJ-13 ← 5, 7, 8, 12 · PROJ-14 ← 11, 13 · PROJ-15 ← 13 · PROJ-16 ← 10, 14 · PROJ-17 ← 8 and the OFC publisher API

The JSON shapes of the manifest format (PROJ-4) and the external check protocol (PROJ-11) are decided in their `/write-spec` interviews.

**Status:** Roadmap (planned) → Planned (spec done) → Architected → In Progress → In Review → Approved (QA passed) → Deployed
