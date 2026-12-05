# Product Requirements Document

> Created with `/init` on 2026-12-05 from [`docs/briefing.md`](briefing.md). Specification: [Open Fitness Framework (OFF) 0.3 draft](https://github.com/open-fitness-framework/off-specification/blob/main/spec/0.3/open-fitness-framework-spec.md). Builds on [`off-core`](https://github.com/open-fitness-framework/off-core) 0.1.0.

## Vision

The OFF Engine (OFE) is the evidence producer of the OFF reference implementation. It takes an immutable snapshot of a data asset, runs the fitness checks an order asks for and issues a signed fitness report: a VC 2.0 credential (ES256 JWS) with test and measurement records. Reusable, verifiable evidence then replaces ad-hoc quality claims. Consumers and evaluators can rely on a report without rerunning the checks, and they can verify that the data they download is the data that was assessed.

The OFE produces evidence only. It never reads thresholds and never decides fitness: that is the job of the OFF Evaluator (OVA). Reports and evidence can be published to the OFF Catalogue (OFC).

## Target group

- **Data publishers** who attach verifiable quality evidence to their releases, usually from a release pipeline.
- **Assessment providers** (validation services, QA bots, auditors) who run checks for others and sign the results.
- **Consumers and agents** who order an assessment because the evidence they need is missing.
- **Consumers** who check that downloaded data matches an evaluated snapshot binding (`verify-binding`).
- **Check authors** who add checks as Java plug-ins (against `off-engine-spi`) or as external programs in any language (external check protocol).

There is no graphical UI. Users work with the CLI, the Java engine API or the HTTP job API.

## Core functions (roadmap)

The first version implements the OFF core of specification 0.3-draft and no extensions:

- snapshot binding with a published manifest format;
- assessment orders (listed statements or a profile's statements copied verbatim);
- a check SPI with in-process Java plug-ins and external check programs, all executed in an isolated check runner when the OFE runs as a service;
- the two checks of the specification's illustrative example (schema conformity, attribute completeness) for CSV and GeoPackage;
- evidence handling, issuer keys with JWKS and rotation;
- a CLI and an optional HTTP job API with an OpenAPI 3.1 document.

The engine is one Java API; the CLI and the HTTP service are thin adapters on top, and whether the HTTP service runs is the operator's choice. Publishing to the OFC follows once the OFC offers a publisher API. The feature list is in [`features/INDEX.md`](../features/INDEX.md).

## Success criteria

- `bind` followed by `assess` with the Appendix A profile on a synthetic 1000-building dataset (987 with height) produces a report whose records match the profile exactly: schema `earl:passed`, completeness `0.987`.
- The report verifies with `off-core` and passes the `off-conformance` issuer checks.
- `off-core`'s evaluator returns FIT for that report with threshold 0.98 and NOT_FIT with 0.995 (Section 15.2).
- A crashing or timed-out check produces `earl:cantTell` with EXECUTION_ERROR (or a measurement with `executionStatus` `error` and no value), never a failure.
- The Python reference external check gives the same value as the Java plug-in.
- `verify-binding` detects every changed, added or removed file in a manifest snapshot.
- Check code never runs in the process that holds the signing key and network access when the OFE runs as a service (check runner).
- The JAR, the OCI image and the Maven modules are released (GitHub Releases, GHCR, Maven Central).

## Constraints

- **Language and build:** Java 21 minimum (tested on 21 and 25), Maven Wrapper, multi-module; same quality gates as off-core. Details in [`docs/stack.md`](stack.md).
- **Dependencies:** `org.open-fitness-framework:off-core` as a released version from Maven Central only (0.1.0 at `/init`), never a snapshot or a source build.
- **License:** Apache License 2.0.
- **Architecture:**
  - one engine API (`off-engine-core`); CLI (`off-engine-cli`) and HTTP service (`off-engine-server`, Javalin) are adapters;
  - the HTTP API is described by a hand-written OpenAPI 3.1 document; responses are tested against it;
  - when served over HTTP, all checks (Java plug-ins and external programs) run in a separate check runner (`ofe runner`) without network and without secrets, connected through a Unix socket on a shared job volume; the OFE validates the results and signs;
  - the HTTP API accepts snapshot data only as HTTPS downloads: a single URL or a file list (`path` and `url` per file); archives come later;
  - no database: jobs are held in memory with a bounded queue and a retention time; reports and evidence go to a data directory, keys to a separate key directory.
- **Security:**
  - authentication and authorisation (OIDC, providers, roles) live in a gateway in front of OFE, OFC and OVA, provided by the combined deployment; the OFE only verifies a gateway-signed JWT (issuer, audience, JWKS) and checks job ownership by subject;
  - without a configured gateway the job API listens on loopback only; JWKS, OpenAPI, evidence and the health endpoints are public;
  - downloads: HTTPS only, no URL credentials, private and loopback addresses blocked unless on a configured allowlist, size and time limits, binding checked before any check runs;
  - downloaded definitions never execute code (7.1); parsers are hardened (no XXE, no remote `$ref`, SQLite read-only without extensions or `ATTACH`); first-party checks are kept free of network APIs by build rules.
- **Data protection:** GDPR. Snapshots may contain personal data. They are processed locally, deleted at the end of the job and never logged; the OFE adds no personal data to evidence or record details on its own initiative, and each check decides what evidence it emits (Section 13).
- **Hosting:** none in this project. The OFE is delivered as a runnable JAR, an OCI image and Maven modules; it runs as part of a combined OFE + OFC + OVA deployment, which owns environments, secrets, backups and monitoring. See [`docs/operations.md`](operations.md).
- **UI language(s):** English only (CLI, API messages, OpenAPI descriptions); no i18n, as long as the specification is English only.
- **Spec tracking:** the OFE tracks `0.3-draft`. Ambiguities are raised as issues against the specification repository.
- **Factory runtime:** the job image needs a JDK (`.factory/Dockerfile`); Python with uv is already there for the reference external check.
- **Schedule:** no fixed date. v1 is done when the success criteria above pass.

## Non-goals

- Extensions E1–E5 (sampled coverage, selection scopes, credential status and revocation, …); E4 is the first priority afterwards.
- Deciding fitness, reading thresholds or comparing results with conditions.
- Domain checks beyond the two first ones (INSPIRE topology, raster coverage, SDTM conformance follow as plug-ins).
- Hosting or processing data assets beyond reading a snapshot for assessment; discovery of assets or profiles.
- Server-side paths and uploads as data sources of the HTTP API; archive downloads (later).
- OIDC flows, identity providers, roles or RBAC inside the OFE; a database job store; several OFE instances behind one load balancer.
- KMS and HSM signers (later `Signer` implementations).
- Running a hosted OFE (staging, production) from this project.
