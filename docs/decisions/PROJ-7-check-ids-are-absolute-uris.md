# PROJ-7: Check ids are absolute URIs and become the tool id

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-7-orders-reports-assess/design.md](../../features/PROJ-7-orders-reports-assess/design.md), Decision Log

## Context

Reports name the tool that produced each record, and trust policies match tools by id. Free-text ids from plug-ins or external checks would end up unresolvable in signed reports. Decided with the human in #35; PROJ-11 (`check.json`) and PROJ-19 (plug-in manifest) require it too.

## Decision

Every check id from every source (built-in, plug-in JAR, external check directory) is an absolute URI and is the tool id in reports. `CheckRegistry` refuses any other id at startup with `INVALID_CHECK`, naming the check and its source.

## Alternatives considered

- **Wrap free-text ids as `urn:x-ofe-check:<id>`:** ids no one can resolve or match in a trust policy
- **Map them under the OFF namespace:** the OFE would mint ids for checks it does not own

## Consequences

- A new check source (e.g. PROJ-25) registers through `CheckRegistry` and its id check.
- Third-party check authors must pick a URI.

## Check

`CheckRegistry` stays the only place where checks are registered, and its `INVALID_CHECK` cases in `CheckRegistryTest` stay green.
