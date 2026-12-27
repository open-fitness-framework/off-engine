# PROJ-28: CA File for the Gateway JWKS Fetch

**Status:** Planned
**Created:** 2026-12-27
**Fixes:** #114

## Dependencies
- PROJ-3 (`/health` component `gateway-jwks`, AC-8)
- PROJ-13 (gateway configuration, JWKS fetch and cache, AC-1, AC-2, EC-6)
- PROJ-17 (`ofc.caFile`, AC-4: the rules this setting follows)

## Background
The OFE fetches the gateway's JWKS (`gatewayJwksUrl`) over HTTPS and trusts only the JDK's CAs. Downloads (`downloadCaFile`) and the OFC (`ofc.caFile`) each have a setting for extra CA certificates; the JWKS fetch has none. A gateway whose certificate comes from an internal CA therefore can't be used: the fetch fails and the job API answers `503 GATEWAY_JWKS_UNAVAILABLE`. off-deploy's local mode is such a setup: its proxy serves the token server's JWKS with a certificate of its own internal CA (off-deploy PROJ-8).

## User Stories
- As an operator whose gateway has a certificate from an internal CA, I want to name that CA in the OFE's configuration, so that the OFE can verify the gateway's tokens and accept jobs.
- As a developer trying OFF on my own machine, I want the job API to work behind a local proxy with its own CA, so that I can get a first report without a public domain.
- As an operator I want a wrong CA file to stop the start with a clear message, so that I don't have to find the cause behind a `503`.

## Out of Scope
- One CA file for all outgoing connections; `downloadCaFile` and `ofc.caFile` keep their names, rules and effect
- Turning off certificate or host name verification, or pinning a certificate
- Trusting only the CAs in the file, without the JDK's
- Client certificates (mTLS) for the JWKS fetch, a proxy, or following redirects
- Reading the file again while the OFE runs
- Changes to the caching, retry and timeout rules of the JWKS fetch (PROJ-13)
- The release that contains this setting, and its use in off-deploy (off-deploy PROJ-8)

## Acceptance Criteria

**Setting**
- [ ] AC-1: Given the configuration, then the path of a PEM file can be set as `gatewayCaFile` in the YAML file, `OFE_GATEWAY_CA_FILE` in the environment and `--gateway-ca-file` on `ofe serve`, with the precedence of the other settings; a relative path in the YAML file is resolved against the file's folder. `ofe serve --help` lists the option.
- [ ] AC-2: Given no value or a blank one, then the JWKS fetch trusts the JDK's CAs only, as before.

**Trust**
- [ ] AC-3: Given a gateway whose certificate was issued by a CA that is not in the JDK's trust store, and `gatewayCaFile` with that CA's certificate, when `ofe serve` runs, then the JWKS is fetched (`gateway_jwks.fetched`), a job request with a valid gateway token is accepted, and `gateway-jwks` is `up` in `/health`.
- [ ] AC-4: Given the same gateway without `gatewayCaFile`, or with a file that holds only another CA, then `ofe serve` starts, the fetch fails (`gateway_jwks.fetch_failed`), job endpoints answer `503 GATEWAY_JWKS_UNAVAILABLE` and `/readyz` stays `200` (PROJ-13 EC-6).
- [ ] AC-5: Given `gatewayCaFile`, then its certificates are trusted in addition to the JDK's: every CA the JDK trusts is still accepted for the JWKS fetch. A file with several certificates makes all of them trusted.
- [ ] AC-6: Given a gateway certificate issued by a CA in the file but for another host name, then the fetch fails as in AC-4.
- [ ] AC-7: Given a CA that is set in only one of `gatewayCaFile`, `ofc.caFile` and `downloadCaFile`, then it is trusted only for that setting's connections. The same file may be named by more than one of them.
- [ ] AC-8: Given `gatewayCaFile` and a JWKS URL that answers with a redirect, then the redirect is not followed and the fetch fails, as before.

**Invalid files**
- [ ] AC-9: Given a configured gateway and a `gatewayCaFile` that does not exist, is not a regular file, cannot be read, is larger than 1 MiB, is not a PEM file with X.509 certificates, contains no certificate or contains private key material, when `ofe serve` starts, then it exits `2` with `INVALID_CONFIG`. The message names where the setting came from and the reason, never the file's content. It is reported together with other problems of the gateway and HTTP service settings.

**Documentation**
- [ ] AC-10: Given `docs/operations.md`, then section 6 lists `OFE_GATEWAY_CA_FILE` with the gateway settings (public CA certificates only, read at startup), and the gateway contract in section 8 says that the JWKS fetch trusts the JDK's CAs plus this file, and that whoever controls a CA in it can stand in for the gateway and have the OFE accept forged tokens. `CHANGELOG.md` names the new setting under "Unreleased".

## Edge Cases
- EC-1: `gatewayCaFile` is set but no gateway is configured → it is ignored and the file is not read, as with `ofc.caFile` without `ofc.baseUrl`.
- EC-2: `gatewayCaFile` is set and `gatewayJwksUrl` is plain HTTP on a loopback host → the file is still checked (AC-9) but has no effect on the fetch.
- EC-3: The file is replaced while the OFE runs → the OFE keeps the certificates it read at startup until it is restarted.
- EC-4: The gateway moves to a CA that is not trusted while the OFE has a cached JWKS → tokens keep working with the cached copy (PROJ-13 AC-2), `gateway_jwks.fetch_failed` is logged and `gateway-jwks` is `down` in `/health`.
- EC-5: The file holds a CA the JDK already trusts → no error, no effect.

## Load and limits
- Not relevant because the file is read once at startup and the number of fetches does not change (at most one every 5 minutes, or one per 30 s for an unknown `kid`, PROJ-13). The file may be at most 1 MiB (AC-9).

## Technical Constraints
- Test CAs, certificates and keys are generated at test time and never committed, because the secret scan blocks key material in the repository.

## Open Questions
- [ ] _none_

## Product Decisions
- **A setting of its own for the gateway** (2026-12-27): each outgoing connection has its own CA file, so trusting an internal CA for the OFC or for downloads never lets that CA vouch for the gateway, whose keys decide who may submit jobs.
  - Rejected: reusing `ofc.caFile`, because it would widen the trust of existing deployments without their operators noticing
  - Rejected: one CA file for all connections, because it mixes trust that is separate today and changes two existing settings
- **The name is `gatewayCaFile`, not `gateway.caFile`** (2026-12-27): #114 proposed `gateway.caFile`, but all gateway settings have flat names (`gatewayIssuer`, `gatewayJwksUrl`). The environment variable and the option are as proposed.
- **Same rules as `ofc.caFile`** (2026-12-27): the CAs are added to the JDK's, and a file that does not load stops the start, private key material included.
  - Rejected: starting with a warning, because the operator would only see a `503` from the job API
- **Read once at startup** (2026-12-27): like the other CA files. CAs change rarely, and the OFE is restarted with its configuration.
  - Rejected: reading the file before every fetch, because it adds failure cases while running for a rare event

## Accepted cost drivers
- None: no criterion adds a service, state, a dependency or noticeable running cost.
