# PROJ-12: Snapshot Downloads with Network Controls

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- PROJ-4 (binding, manifest format, path rules), PROJ-7 (orders, per-job directory)
- Used by PROJ-13 (the HTTP job API accepts only downloadable snapshots)

## User Stories
- As a consumer or agent I want to order an assessment of data that is published at a URL so that I do not have to upload or mount it.
- As a data publisher I want the OFE to verify downloaded bytes against my binding before any check runs so that the report is about exactly my snapshot.
- As an operator I want the OFE to be unable to reach internal systems unless I allow them so that the job API cannot be used for SSRF (OFF 0.3 §13).
- As an operator I want firm size and time limits on downloads so that one order cannot fill the disk or hold a worker forever.
- As a data protection officer I want downloaded data deleted when the job ends so that no copy outlives the assessment.

## Out of Scope
- Archives (zip, tar) as snapshots
- Downloads that need credentials, cookies or authorization headers
- `http`, `file`, `ftp` or any scheme other than `https`
- A cache of downloads between jobs
- Server-side paths or uploads in the HTTP API (PROJ-13 accepts only URLs)
- Fetching profiles or definitions over the network

## Acceptance Criteria

**Order forms**
- [ ] AC-1: Given an order with `snapshot.location` `{"url": …}`, then the snapshot is a `content` snapshot downloaded from that URL; given `{"files": [{"path", "url"}, …]}`, then it is a `manifest` snapshot whose files are downloaded to the given relative paths; invalid or duplicate paths (PROJ-4 path rules) reject the order with exit 2 / a failed job before anything is downloaded.
- [ ] AC-2: Given `snapshot.manifest` as `{"url": …}`, then the manifest is downloaded under the same controls and used as if given locally.
- [ ] AC-3: Given an order with URLs, then `ofe assess --order` (CLI) and the engine API used by the HTTP service handle it identically, under the same controls.
- [ ] AC-4: Given an order with a binding, then the downloaded bytes are verified against it before any check runs; given only the three ids, then the OFE binds exactly the downloaded bytes and the job result states that the binding was computed from the download.
- [ ] AC-5: Given a finished job (successful, failed or timed out), then the job directory with all downloads is deleted; nothing is kept for later jobs.

**Network controls**
- [ ] AC-6: Given a URL with a scheme other than `https`, with user info, or with a port other than 443 for a host not in the allowlist, then the order is rejected with `DOWNLOAD_BLOCKED` without any connection.
- [ ] AC-7: Given a host name that resolves to any address in a blocked range (loopback, RFC 1918, `100.64.0.0/10`, `169.254.0.0/16`, `fe80::/10`, `fc00::/7`, `0.0.0.0/8`, multicast, broadcast, and IPv4-mapped forms of these) and not covered by the allowlist, then no connection is made and the order is rejected with `DOWNLOAD_BLOCKED`.
- [ ] AC-8: Given a host name whose resolution changes between check and connection (DNS rebinding test with a controllable resolver), then the connection goes only to the checked address.
- [ ] AC-9: Given the allowlist (configuration, empty by default) with host names (optionally `host:port`) and CIDR ranges, then exactly those destinations are reachable despite the block, and nothing else.
- [ ] AC-10: Given redirects, then at most 3 are followed, each hop is checked again by AC-6 and AC-7, and a redirect to `http` or a blocked destination rejects the order with `DOWNLOAD_BLOCKED`.
- [ ] AC-11: Given a server certificate that does not verify against the trust store (plus an optionally configured extra CA), then the download fails with `DOWNLOAD_FAILED`; there is no option to disable verification.
- [ ] AC-12: Given any request, then it carries `User-Agent: off-engine/<version>` and `Accept-Encoding: gzip, identity`, no cookies and no authorization header, and no information about the job or client.
- [ ] AC-13: Given a response with `Content-Encoding: gzip`, then it is decoded before hashing (§4.3); any other content encoding fails with `DOWNLOAD_FAILED`.

**Limits and retries**
- [ ] AC-14: Given the size limits (configurable; defaults 10 GiB per file and 50 GiB per order, on decoded bytes), when a `Content-Length` or expected manifest size already exceeds them, then the download is not started; otherwise it is stopped as soon as a limit is passed; both reject the order with `DOWNLOAD_TOO_LARGE`.
- [ ] AC-15: Given announced sizes larger than the free space of the job volume, then the order is rejected with `DOWNLOAD_TOO_LARGE` before downloading.
- [ ] AC-16: Given the time limits (configurable; defaults 10 s connect, 60 s without data, 1 h total per order), when one is exceeded, then the order is rejected with `DOWNLOAD_TIMEOUT`.
- [ ] AC-17: Given an order with several files, then at most the configured number (default 4) download at the same time.
- [ ] AC-18: Given a connection error, timeout or HTTP 502, 503 or 504, then the request is retried twice with increasing delay, honouring `Retry-After` up to 60 s; any other 4xx or 5xx fails immediately with `DOWNLOAD_FAILED`.

**Verification and errors**
- [ ] AC-19: Given a `content` binding, then the SHA-256 of the decoded bytes must equal the binding digest, otherwise `BINDING_MISMATCH`.
- [ ] AC-20: Given a `manifest` binding with a manifest, then the manifest must match the binding digest, the file list of the order must equal the manifest's exactly, each file's size and digest must match its entry (a size mismatch stops that download early), otherwise `BINDING_MISMATCH` naming every affected path.
- [ ] AC-21: Given a `manifest` binding without a manifest, then the manifest is built from the downloaded files and its digest compared with the binding (`BINDING_MISMATCH` without per-file details).
- [ ] AC-22: Given any download failure (AC-6 to AC-21), then the order is rejected before any check runs, no report is issued, and the error lists each affected path with its code.
- [ ] AC-23: Given any error message or log line about a download, then it contains scheme, host and path only: no query string, no response body, and no resolved IP address of a blocked destination.

## Edge Cases
- EC-1: The server sends no `Content-Length` → the limits apply while streaming.
- EC-2: The server returns 200 with an HTML error page → the digest does not match → `BINDING_MISMATCH` (or, without binding, the snapshot is bound as downloaded; the checks will usually report `UNSUPPORTED_FORMAT` / `UNREADABLE_DATASET`).
- EC-3: The same URL appears for two paths → both are downloaded (or one download is reused); each path is verified against its own manifest entry.
- EC-4: A host resolves to both a public and a private address → blocked, because every resolved address is checked.
- EC-5: An IPv6 literal or a decimal/octal IPv4 form in the URL (`https://2130706433/`) → normalised and checked like any address.
- EC-6: The job is cancelled or the OFE stops during a download → partial files are deleted with the job directory.
- EC-7: A `Retry-After` longer than 60 s → no further retry, `DOWNLOAD_FAILED`.

## Technical Requirements (optional)
- Tests use a local HTTPS test server with a test CA configured as extra CA and allowlisted loopback, plus a controllable resolver for the rebinding test; no test reaches the internet.
- Codes of our own (`DOWNLOAD_BLOCKED`, `DOWNLOAD_FAILED`, `DOWNLOAD_TOO_LARGE`, `DOWNLOAD_TIMEOUT`, `BINDING_MISMATCH`) in the documented enum.
- Streaming download and hashing; no file is held fully in memory.

## Open Questions
- [ ] _none_

## Product Decisions
- Remote data is named in the same `snapshot.location` member as local data; one URL for `content`, a file list for `manifest`, the manifest itself may be a URL (2026-12-05).
- Downloads are an engine capability: the CLI and the HTTP service behave identically under the same controls (2026-12-05).
- Without a binding the OFE binds exactly what it downloaded and says so; with a binding the bytes are verified before any check runs (2026-12-05).
- Every resolved address is checked and the connection goes to the checked address; private, loopback, link-local and metadata ranges are blocked unless allowlisted; https only, no credentials, verified TLS without an off switch (2026-12-05).
- gzip transfer encoding is decoded before hashing, as §4.3 requires; limits apply to decoded bytes (2026-12-05).
- Any download failure rejects the order before checks run; errors name paths and codes but never query strings, bodies or internal addresses (2026-12-05).
- No download cache between jobs, so that no copy of possibly personal data outlives a job (2026-12-05).
