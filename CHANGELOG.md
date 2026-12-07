# Changelog

All notable changes to off-engine (the OFF Engine, OFE) are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
While the OFF specification is a draft, versions stay at `0.x`.

## [Unreleased]

## [0.1.0] - 2026-12-07

The first release: the OFF core of specification `0.3-draft` as an engine with a CLI and an
optional HTTP job API, built on off-core 0.1.0.

### Added
- Snapshot binding with manifest format v1: `ofe bind` and `ofe verify-binding` (including
  `--from-report`, `--from-request` and `--decision`).
- Issuer configuration, software signing keys, JWKS export and key rotation (`ofe keys`).
- The check SPI (`off-engine-spi`), the definition registry, in-process plug-ins, validation of
  every check result, and crashes or timeouts reported as inconclusive, never as failures.
- Assessment orders (including fitness profiles), report building and ES256 signing as VC 2.0
  credentials (`ofe assess`).
- Evidence items in a content-addressed evidence store, with size limits.
- Schema conformity and attribute completeness checks for CSV and GeoPackage data, with their
  assertion definitions and hardened parsers.
- The specification's Appendix A example end to end (`scripts/appendix-a-demo`) and the
  off-conformance issuer adapter (`ofe conformance`).
- External check protocol v1 and the Python reference check `python-attribute-completeness`.
- Snapshot downloads over HTTPS with SSRF controls, a private-host allowlist and the binding
  check before any check runs.
- The HTTP job API (`ofe serve`): OpenAPI 3.1 document, gateway JWT verification, JWKS and
  evidence endpoints.
- The check runner (`ofe runner`): checks run in a separate, network-less container behind a
  Unix socket on the job volume.
- Health endpoints `/livez`, `/readyz` and `/health` with the components `signing-key`,
  `storage`, `runner`, `gateway-jwks` and `ofc`.
- Structured JSON logs and Prometheus metrics on a management port.
- Publishing reports and evidence to the off-catalogue (`ofe publish`, and after every job of
  `ofe serve`).
- Publishing the OFE's own artifacts to the off-catalogue (manifest format, method document,
  shipped definitions, check configuration) at every start of `ofe serve` and with
  `ofe publish --artifacts`; nothing is sent when an id already holds other content.
- Release: signed Maven modules on Maven Central, the runnable JAR and the Python reference
  check on GitHub Releases, and a multi-platform image (`linux/amd64`, `linux/arm64`) on GHCR,
  each with checksums, SBOMs and build provenance.
