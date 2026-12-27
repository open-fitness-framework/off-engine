# Design: PROJ-28 CA File for the Gateway JWKS Fetch

**Spec:** [spec.md](spec.md)

**Architecture impact:** Known debt: the TLS trust set-up (JDK's CAs plus extra ones) exists a third time, in the HTTP adapter. No new building block, dependency, state, interface or record.

## A) Components
```
off-engine-core
+-- config ConfigKey          one new setting: gatewayCaFile (OFE_GATEWAY_CA_FILE,
                              --gateway-ca-file), a path like the other CA files

off-engine-server
+-- ServiceSettings           reads the CA file with the other gateway settings, once at startup;
|                             the gateway settings carry the certificates
+-- internal
|   +-- GatewayCaFile         new: reads and checks the file, and builds the TLS trust
|   |                         (the JDK's CAs plus the file's)
|   +-- GatewayJwks           its HTTP client uses that trust; caching, retries, timeouts and
|                             "no redirects" stay as they are
+-- OfeServer                 hands the certificates to the JWKS client

off-engine-cli
+-- ofe serve                 new option --gateway-ca-file

docs                          operations.md sections 6 and 8, architecture.md section 9, CHANGELOG
```

## B) Data Model
Nothing is stored. The certificates are kept in memory from startup until the process ends (EC-3).

## C) Technical Decisions
- **The file is checked with the gateway settings:** its problems appear in the same list as a missing issuer or a wrong `publicBaseUrl` (AC-9). It is checked as soon as any of issuer, audience and JWKS URL is set, also when the JWKS URL is plain HTTP (EC-2); with none of them the file is not opened (EC-1).
- **Only PEM:** a binary (DER) certificate is refused, because AC-9 asks for a PEM file.
- **Messages are fixed texts:** they name the setting's source, the path and the reason, and never repeat anything read from the file or from a parser error (AC-9).
- **The trust belongs to one client:** the certificates reach only the JWKS client, not the process-wide TLS defaults, so downloads and the OFC never see them, and the reverse (AC-7).
- **Without a file nothing changes:** the JWKS client is then built exactly as today (AC-2).
- **Certificate and host name verification stay on** (AC-4, AC-6); redirects stay off (AC-8).

## D) Dependencies
- No new packages. The JDK reads certificates and builds the trust.

## E) Backend Needed?
Yes: the feature is a server setting only. No endpoint, no change to the OpenAPI document.

## F) Operations
- **New dependencies → health check:** none; `gateway-jwks` already covers the fetch
- **New state → `state`:** none
- **New secrets (names only):** none; the file holds public certificates, and a file with private key material is refused
- **Feature flag:** none, the setting is off until it is set
- **Changed limits:** none

## G) Cost drivers
- None. No criterion adds a service, state, a dependency or noticeable running cost, as the spec says.

## H) Consequences
At the load from the spec (one read at startup, unchanged number of fetches):
- **Memory:** the certificates of a file of at most 1 MiB; with a file set, one extra copy of the JDK's CA list
- **Response time:** unchanged
- **Storage growth:** none
- **Running cost:** none

## Decision Log
- **Decision:** a separate setting with its own certificates in the gateway settings | **Simpler alternative:** reuse `ofc.caFile` | **Why not enough:** rejected in the spec; it would let the OFC's CA vouch for the gateway (AC-7) (2026-12-27)
- **Decision:** reading the file and building the trust live in the HTTP adapter, although downloads and the OFC client have similar code | **Simpler alternative:** one shared helper in the Engine for all three | **Why not enough:** it would become public API of a published module and change the code behind `downloadCaFile` and `ofc.caFile`, which this spec leaves alone; their file rules also differ (both accept DER, downloads do not refuse private keys). Recorded as known debt (2026-12-27)
- **Decision:** refuse DER | **Simpler alternative:** accept whatever the JDK reads, as `ofc.caFile` does | **Why not enough:** AC-9 refuses a file that is not PEM (2026-12-27)

## Implementation
- Built as planned, with one addition: `ofe serve` did not know `--help` (unknown option, exit 2). It now has the standard help options of the other commands, because AC-1 needs `ofe serve --help`.
- `ServiceSettings.Gateway` got the certificates as a new component and keeps its previous constructor for embedding code.
- A path that is not a valid path on the platform is reported as "cannot be read" instead of ending with a stack trace.
- `JobApiIT` (runnable JAR as a process) now serves the gateway's JWKS over HTTPS with a CA of its own, so the job API is tested end to end with `OFE_GATEWAY_CA_FILE`. The unit tests cover the plain HTTP case.
- All test CAs, certificates and keys are generated when the tests run.
