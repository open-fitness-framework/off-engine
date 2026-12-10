# PROJ-12: URLs from orders are fetched only through HttpsFetcher

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-12-snapshot-downloads/design.md](../../features/PROJ-12-snapshot-downloads/design.md), Decision Log

## Context

Orders name snapshot URLs, so a client decides which hosts the OFE connects to. DNS rebinding defeats a check of the address unless the client connects to exactly the address that was checked. PROJ-17 confirmed the split when it chose the JDK `HttpClient` for the OFC, whose host comes from configuration.

## Decision

URLs supplied by an order or a client are fetched only through `download/internal/HttpsFetcher`, which connects to the checked address and re-checks every redirect under the allowlist and limits. The JDK `HttpClient` is used only for hosts from operator configuration (gateway JWKS, OFC).

## Alternatives considered

- **JDK `HttpClient` for downloads:** it resolves the host again after the check, so DNS rebinding can reach private addresses

## Consequences

- A new feature that fetches a client-supplied URL (archives, artifacts by URL) goes through `HttpsFetcher` and its SSRF controls.
- A new `HttpClient` user must take its host only from configuration.

## Check

`git grep -l 'java.net.http' -- '*/src/main/*.java'` lists exactly `publish/internal/OfcClient.java` and `server/internal/GatewayJwks.java`; `git grep -lE 'SSLSocket|new Socket\(' -- '*/src/main/*.java'` lists exactly `download/internal/HttpsFetcher.java`.
