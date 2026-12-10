# PROJ-17: Shared logic lives in the engine, which may be an HTTP client but never a server

**Status:** in force
**Date:** 2026-12-06
**Source:** [features/PROJ-17-ofc-publishing/design.md](../../features/PROJ-17-ofc-publishing/design.md), Decision Log

## Context

`ofe publish` and `serve` both publish to the OFC. Putting the code in `off-engine-server` would have made the CLI depend on server internals. The engine already had an HTTP client for downloads (PROJ-12). This refines the rule "the engine knows neither HTTP nor picocli" in CLAUDE.md and docs/stack.md, which the code no longer matches word for word.

## Decision

Logic that a CLI command and `serve` both need lives in `off-engine-core`. The engine may act as an HTTP client, but never serves HTTP and never imports Javalin, Jetty or picocli. The CLI does not use `server.internal`.

## Alternatives considered

- **Publishing code in `off-engine-server`, with the CLI depending on it:** `ofe publish` would need the server module's internals

## Consequences

- New shared logic goes into the engine, not into an adapter.
- An outbound client in the engine follows [PROJ-12-client-urls-only-via-pinned-download-client](PROJ-12-client-urls-only-via-pinned-download-client.md).

## Check

`git grep -lE 'io\.javalin|org\.eclipse\.jetty|picocli' -- off-engine-core/src/main off-engine-spi/src/main off-engine-checks/src/main` and `git grep -l 'engine.server.internal' -- off-engine-cli/src/main` find nothing.
