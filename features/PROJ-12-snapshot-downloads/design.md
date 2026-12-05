# Design: PROJ-12 Snapshot Downloads with Network Controls

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP service nor CLI)
+-- order
|   +-- OrderSnapshot          location is now one of three forms, manifest one of two:
|   +-- SnapshotLocation       Local {"path"} · Url {"url"} (content) · Files {"files":[{"path","url"}]} (manifest)
|   +-- ManifestLocation       Local {"path"} · Url {"url"}
|   +-- internal OrderReader   reads the new forms; path rules, duplicates, case collisions and
|                              file/folder clashes reject the order before anything is downloaded
+-- download                   (new)
|   +-- DownloadSettings       limits, time limits, parallelism, allowlist, extra CA, resolver
|   +-- Allowlist              host names, host:port, CIDR ranges; empty by default
|   +-- HostResolver           the name lookup (system by default, controllable in tests)
|   +-- internal
|       +-- TargetUrl          parses and normalises a URL (decimal/octal IPv4, IPv6 literals) and
|       |                      describes it as scheme + host + path only (for errors and logs)
|       +-- AddressPolicy      the blocked ranges (IPv4, IPv6, IPv4-mapped and embedded forms)
|       +-- HttpsFetcher       one GET over a TLS socket that connects to the checked address:
|       |                      redirects, retries, timeouts, gzip, chunked transfer, size limits
|       +-- SnapshotDownloader downloads the manifest and the files of one order into the job
|                              directory, in parallel, hashing while streaming
+-- report/internal Assessor   new step "fetch": creates the job directory first, downloads,
|                              verifies (or binds) the downloaded bytes, then runs the checks;
|                              deletes the job directory at the end of every job
+-- OffEngine                  assess(order) returns AssessmentResult, which also says how the binding
|                              came about (given and verified, computed, computed from download)
+-- OfeCode                    new codes DOWNLOAD_BLOCKED, DOWNLOAD_FAILED, DOWNLOAD_TOO_LARGE,
|                              DOWNLOAD_TIMEOUT (BINDING_MISMATCH exists)
+-- config                     new settings for downloads (see B)

off-engine-cli (picocli, only translates)
+-- ofe assess --order         accepts URL orders through the same engine call; the summary says
|                              when the binding was computed from the download
+-- configuration options      --download-allow (repeatable), --download-ca, size, time and
                               parallelism options; also as file and OFE_… environment settings
```

## B) Data Model
**Order format v1, extended compatibly** (not released yet):
- `snapshot.location` is exactly one of `{"path": …}` (local, as before), `{"url": …}` (a `content` snapshot downloaded from one URL) or `{"files": [{"path": …, "url": …}, …]}` (a `manifest` snapshot; each file is downloaded to its relative path).
- `snapshot.manifest` is `{"path": …}` or `{"url": …}`.
- File paths follow the manifest path rules of PROJ-4 (relative, `/`, no empty, `.` or `..` segments). Duplicate paths, paths differing only in case, and a path that is also the folder of another path are refused. `files` must not be empty. URLs must be absolute URIs; whether they may be fetched is decided by the network controls (`DOWNLOAD_BLOCKED`).
- A form that does not fit the binding (a file list with a `content` binding, one URL with a `manifest` binding, a manifest with one URL) is refused with `KIND_MISMATCH` before anything is downloaded.

**Download settings** (configuration file name / environment / option; defaults):
| Setting | Default |
|---|---|
| `downloadAllowlist` / `OFE_DOWNLOAD_ALLOWLIST` (comma-separated) / `--download-allow` (repeatable) | empty |
| `downloadCaFile` / `OFE_DOWNLOAD_CA_FILE` / `--download-ca` (PEM, one or more certificates, added to the system trust store) | none |
| `downloadMaxFileBytes` / `OFE_DOWNLOAD_MAX_FILE_BYTES` / `--download-max-file-bytes` | 10 GiB |
| `downloadMaxOrderBytes` / `OFE_DOWNLOAD_MAX_ORDER_BYTES` / `--download-max-order-bytes` | 50 GiB |
| `downloadConnectTimeout` / `OFE_DOWNLOAD_CONNECT_TIMEOUT` / `--download-connect-timeout` | PT10S |
| `downloadIdleTimeout` / `OFE_DOWNLOAD_IDLE_TIMEOUT` / `--download-idle-timeout` | PT60S |
| `downloadTotalTimeout` / `OFE_DOWNLOAD_TOTAL_TIMEOUT` / `--download-total-timeout` | PT1H |
| `downloadParallelism` / `OFE_DOWNLOAD_PARALLELISM` / `--download-parallelism` | 4 |

Allowlist entries: a host name (`data.internal`), a host with port (`data.internal:8443`, `127.0.0.1:8443`, `[::1]:8443`), an IP address or a CIDR range (`10.20.0.0/16`, `fd00::/8`). A host name or address without port and a CIDR range allow any port; `host:port` allows only that port. Host names match exactly (case-insensitive), no wildcards.

**Job directory layout** (below the configured work directory, deleted at the end of the job): `manifest.json` (a downloaded manifest), `snapshot/<file name>` (a `content` snapshot; the file name is the last segment of the URL path if it is a valid name, otherwise `snapshot`) or `snapshot/<path>` (each file of a `manifest` snapshot), plus the check outputs as before.

**Result of an assessment:** the issued report plus the binding the report names and its origin: `verified` (given in the order), `computed` (bound from local data) or `computed-from-download`.

Stored in: nothing persistent. Downloads live only in the job directory.

## C) Technical Decisions
- **Order of the steps:** read order → `corrects` → profile → create job directory → **check every URL (scheme, user info, port) before any connection** → download the manifest (if it is a URL) → check manifest against binding and file list → download the files → verify (or bind) → statements → checks → report. Every download failure is a violation (exit 2 / failed job); no check runs and nothing is signed.
- **One engine path for CLI and HTTP:** downloads happen inside `assess`, configured once in the assessment setup, so the CLI and the later job API behave identically (AC-3).
- **Own small HTTPS client on the JDK's TLS sockets, no new dependency.** The JDK's `HttpClient` resolves names itself, so it cannot be held to the checked address. Our client resolves the host once, checks every address, and opens the TCP connection to exactly that address; TLS then runs with the host name for SNI and certificate checks (DNS rebinding cannot redirect the connection, AC-8). It speaks only what is needed: `GET`, HTTP/1.1, `Connection: close`, `Content-Length`, chunked transfer, `gzip`.
- **Every hop is checked again** (scheme, user info, port, all resolved addresses). At most 3 redirects (301, 302, 303, 307, 308); a 4th fails with `DOWNLOAD_FAILED`; a redirect to `http` or a blocked destination gives `DOWNLOAD_BLOCKED`.
- **Blocked ranges:** IPv4 `0.0.0.0/8`, `10.0.0.0/8`, `100.64.0.0/10`, `127.0.0.0/8`, `169.254.0.0/16`, `172.16.0.0/12`, `192.168.0.0/16`, `224.0.0.0/4` (multicast), `240.0.0.0/4` (reserved, includes broadcast `255.255.255.255`); IPv6 `::`, `::1`, `fe80::/10`, `fec0::/10`, `fc00::/7`, `ff00::/8`, and every form that carries an IPv4 address (`::ffff:0:0/96` mapped, `::/96` compatible, `64:ff9b::/96` NAT64, `2002::/16` 6to4) is checked by its embedded IPv4 address. Host names like `2130706433`, `0x7f.1` or `0177.0.0.1` are normalised to the IPv4 address they denote before any check (EC-5).
- **Allowlist decides per destination:** a matching host entry reopens that host (all its addresses) on the allowed port(s); a CIDR entry reopens addresses in its range on any port. A non-443 port is allowed only through an entry that covers the host or every resolved address.
- **TLS always verified:** system trust store plus the optional extra CA file; host name verification with the HTTPS rules; no setting turns it off. A certificate error is `DOWNLOAD_FAILED` and not retried.
- **Neutral requests:** `Host`, `User-Agent: off-engine/<version>`, `Accept-Encoding: gzip, identity`, `Connection: close`; nothing else.
- **Content encoding:** none or `identity` as is; `gzip` decoded while streaming, so digests and limits are on decoded bytes; anything else fails with `DOWNLOAD_FAILED`.
- **Streaming:** the body goes through the decoder, a SHA-256 digest and a byte counter straight into the file; no file is held in memory (a downloaded manifest is read like a local one, at most 1 GiB as in PROJ-4).
- **Limits:** before downloading, any expected manifest size above the file limit, a sum above the order limit or above the free space of the job volume → `DOWNLOAD_TOO_LARGE`. Per response, an announced `Content-Length` (without content encoding) above the file limit, or announced sizes above the order limit or the free space → `DOWNLOAD_TOO_LARGE` before reading the body. While streaming, the decoded bytes per file and the sum over the order are counted and the download stops as soon as one limit is passed.
- **Time limits:** connect timeout per connection, idle timeout as the socket read timeout, one deadline for the whole order; a blocked read never waits past the deadline (the read timeout is the smaller of both). Connect or idle timeouts are retried; after the last try, or when the deadline passes, the code is `DOWNLOAD_TIMEOUT`.
- **Retries:** connection errors, timeouts and 502/503/504 are retried twice, after 1 s and 2 s, or after `Retry-After` (seconds or HTTP date) if that is longer; a `Retry-After` above 60 s ends the retries (`DOWNLOAD_FAILED`, EC-7). Any other status fails at once with `DOWNLOAD_FAILED`. A retry starts the file again from the first byte.
- **Parallel downloads:** a fixed pool of the configured size (default 4) per order. All files are tried, so that the error names every affected path with its code in one go (AC-22).
- **Verification while downloading:** with a manifest, its digest must equal the binding and the order's file list must equal the manifest's before any file is downloaded; each file stops as soon as it exceeds its expected size; every path with a wrong size or digest gets its own `BINDING_MISMATCH`. Without a manifest, the manifest is rebuilt from the downloaded sizes and digests and compared by digest (one `BINDING_MISMATCH`). A `content` snapshot compares the SHA-256 of the decoded bytes. Without a binding, the engine binds exactly the downloaded bytes and reports the origin `computed-from-download`.
- **Errors and logs show scheme, host and path only** (no port, query, fragment, user info, response body, or resolved address). Logs: `download.started`, `download.finished` (path, bytes), `download.failed` (path, code), never IP addresses.
- **Job directory deleted at the end of every job** (success, rejection, timeout, exception); a shutdown hook also removes it if the process stops during a download (EC-6). Nothing is cached.
- **Codes** `DOWNLOAD_BLOCKED`, `DOWNLOAD_FAILED`, `DOWNLOAD_TOO_LARGE`, `DOWNLOAD_TIMEOUT` are added to the documented `OfeCode` enum. Violations name the input `snapshot` (location = the file path, `""` for a `content` snapshot) or `manifest`.

## D) Dependencies
- No new runtime packages (JDK TLS sockets, `GZIPInputStream`, `MessageDigest`).
- Tests: the JDK's built-in `com.sun.net.httpserver.HttpsServer` and raw TLS server sockets as local test servers; the test CA and server certificate are generated at test time with the JDK's `keytool`, never committed. No test reaches the internet.

## E) Backend Needed?
No. Downloads are an engine capability; the HTTP job API that uses them is PROJ-13.

## F) Operations
- **New dependencies → health check:** none (download targets are per order; already listed in `docs/operations.md` section 4 as not a health component).
- **New state → `state`:** none. Downloads live in the existing job directory (`ofe-jobs`, temporary, deleted per job).
- **New secrets (names only):** none. The extra CA file and the allowlist are configuration, not secrets; documented in `docs/operations.md`.
- **Feature flag:** none (the allowlist is empty by default, so only public HTTPS hosts are reachable).

## Decision Log
- **Own HTTP/1.1 client on `SSLSocket`** | **Alternative:** JDK `HttpClient` | **Trade-off:** more code to own and test, but only a client that connects to the address we checked defeats DNS rebinding; no new dependency (2026-12-05)
- **`KIND_MISMATCH` for a location form that does not fit the binding** | **Alternative:** `CONFLICTING_MEMBERS` | **Trade-off:** reuses the code PROJ-4 gives for the same mistake with local data (2026-12-05)
- **More than 3 redirects is `DOWNLOAD_FAILED`** | **Alternative:** `DOWNLOAD_BLOCKED` | **Trade-off:** the spec reserves `DOWNLOAD_BLOCKED` for forbidden destinations; a long redirect chain is a server problem (2026-12-05)
- **`240.0.0.0/4` blocked in addition to the listed ranges** | **Alternative:** only broadcast `255.255.255.255` | **Trade-off:** the reserved block is not routable on the internet, so nothing legitimate is lost (2026-12-05)
- **Downloaded manifest digest mismatch is `BINDING_MISMATCH` (input `manifest`)** | **Alternative:** PROJ-4's `MANIFEST_NOT_BOUND` | **Trade-off:** follows AC-20 literally; local manifests keep their PROJ-4 code (2026-12-05)
- **All files of an order are tried after a failure** | **Alternative:** cancel the rest at the first failure | **Trade-off:** may download more before rejecting, but the error names every affected path at once (2026-12-05)
- **Content snapshot file named after the last URL path segment** | **Alternative:** a fixed name | **Trade-off:** checks that look at the file extension (CSV, GeoPackage) see the real name; invalid names fall back to `snapshot` (2026-12-05)
- **`assessDetailed` next to `assess`** | **Alternative:** change the return type of `assess` | **Trade-off:** one more method, but existing callers keep working (2026-12-05)
- **Revised when rebasing onto PROJ-8 (2026-12-05):** PROJ-8 had already changed `assess` to return `AssessmentResult` (report and stored evidence files). The two results were merged into one: `AssessmentResult` now also carries the `binding` and its `bindingOrigin`; `AssessOutcome` and `assessDetailed` were removed, so callers get everything from one `assess` call (PROJ-8 AC-17, PROJ-12 AC-4). The CLI summary shows both the evidence files and the binding's origin. `AssessmentSetup` has both the evidence settings and the download settings.

## Implementation
- **Built as planned:** `order` has the new location forms (`SnapshotLocation`, `ManifestLocation`); `download` holds `DownloadSettings`, `Allowlist` and `HostResolver`; `download.internal` holds the HTTPS client (`HttpsFetcher`), URL and address rules (`TargetUrl`, `IpAddresses`, `AddressPolicy`), streams and the per-order `SnapshotDownloader`. `report.internal.SnapshotStage` replaces the snapshot step of the `Assessor` for local and remote data. `OffEngine.assessDetailed` returns `AssessOutcome` (report, binding, `BindingOrigin`); `assess` delegates to it. The CLI summary has a `binding:` line, `--json` the members `binding` and `bindingOrigin`.
- **Order schema v1** gained the `url` and `files` forms and the manifest `url` form; its pinned digest changed (the format has not been released).
- **Job directory:** it is now created before the snapshot step (downloads need it), so the work directory itself exists after a rejected order, but stays empty.
- **`Content-Length` above a limit:** the request has been sent, but no body byte is read; the response is closed at once. That is the earliest point the announced size is known.
- **Time limits:** a read or connect whose timeout was shortened by the order deadline counts as the deadline (`DOWNLOAD_TIMEOUT`, no retry); otherwise as idle or connect timeout (retried).
- **Tests:** a raw HTTPS test server on `127.0.0.1` and a test CA, both created at test time (`keytool`), allowlisted `localhost` and a controllable resolver for the rebinding and blocked-range tests. No test reaches the internet.
