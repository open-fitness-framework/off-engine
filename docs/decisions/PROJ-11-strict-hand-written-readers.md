# PROJ-11: Versioned JSON is read by hand-written strict readers

**Status:** in force
**Date:** 2026-12-06
**Source:** [features/PROJ-11-external-check-protocol/design.md](../../features/PROJ-11-external-check-protocol/design.md), Decision Log

## Context

The stack allows a JSON Schema validator at runtime only in `off-engine-checks` (#44). PROJ-11 had to read check declarations and responses in the engine; PROJ-19 (plug-in manifests) and the runner messages followed the same way, like orders and manifests before.

## Decision

Every versioned JSON shape the engine reads (orders, manifests, check declarations and responses, plug-in manifests, runner messages) is read by a hand-written strict reader and tested against its published schema. No JSON Schema validator runs outside `off-engine-checks`.

## Alternatives considered

- **networknt in `off-engine-core` at runtime:** less code, but widens the stack's dependency exception and the remote `$ref` risk into the engine

## Consequences

- A new versioned format gets a strict reader plus a schema test, not a validator call.
- More code per format.

## Check

`git grep -l com.networknt -- off-engine-core/src/main off-engine-server/src/main off-engine-cli/src/main off-engine-spi/src/main` finds nothing.
