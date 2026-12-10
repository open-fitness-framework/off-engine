# PROJ-19: What the registry digest covers

**Status:** in force
**Date:** 2026-12-07
**Source:** [features/PROJ-19-plugin-isolation/design.md](../../features/PROJ-19-plugin-isolation/design.md), Decision Log

## Context

The registry digest pins which check code an OFE runs. The OFE and the runner compare it in `hello` (PROJ-14, PROJ-27), and `ofe_build_info` exposes it (PROJ-15). PROJ-6 defined it, PROJ-19 added JAR digests, PROJ-21 kept the allowlist out.

## Decision

The registry digest is the JCS hash of the registered checks (id, version, definitions), plus `jarSha256` only for plug-in checks. Additions are new members that registries without them do not get, so their digest stays the same. Anything that does not change the code that runs (such as the allowlist) stays out.

## Alternatives considered

- **A separate list of JAR digests:** every registry's digest would change, also without plug-ins

## Consequences

- PROJ-25 (external check directory digests) adds a member for external checks only.
- A change to the digest is a `hello` mismatch between OFE and runner: both update together.

## Check

`CheckRegistry.digestOf` stays the only computation of the digest, with members `id`, `version`, `definitions` and `jarSha256`; `PluginAllowlistRegistryTest` (allowlist does not change the digest) stays green.
