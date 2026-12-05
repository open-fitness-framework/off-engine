# QA Report: PROJ-12 Snapshot Downloads with Network Controls (#40)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `baa8b5e` plus the QA fixes in this branch

## Result
**Production-ready:** Yes
- Acceptance criteria: 23 of 23 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (two findings fixed during QA, see Security)

## Acceptance Criteria
- ✅ AC-1: `{"url"}` gives a `content` snapshot, `{"files":[{"path","url"}]}` a `manifest` snapshot downloaded to the relative paths; invalid paths (`INVALID_PATH`), duplicates (`DUPLICATE_ENTRY`), case-only duplicates (`CASE_COLLISION`) and a path inside another file's path are refused while reading the order (exit 2), before any download (`OrderTest`, `AssessDownloadTest`).
- ✅ AC-2: `snapshot.manifest` `{"url"}` is downloaded under the same controls and used like a local manifest; its failures name the input `manifest` (`AssessDownloadTest.fileListWithDownloadedManifestIsVerified`, `manifestDownloadFailuresNameTheManifest`).
- ✅ AC-3: the CLI only reads the order and calls `OffEngine.assess` (after the rebase onto PROJ-8 the only entry point; `assess(order)` and `assess(order, null)` give the same report); `ofe assess --order` with URLs tested in-process (`AssessCommandTest`) and manually with the built `ofe.jar` against a local HTTPS server.
- ✅ AC-4: with a binding the downloaded bytes are verified before any check runs (no check ran on mismatch); without one the binding is computed from the decoded downloaded bytes and the result says so (`bindingOrigin: computed-from-download`, CLI line "binding: computed from the downloaded data").
- ✅ AC-5: the job directory is deleted after success, rejection and failures (work directory empty after every test; manual run left no `ofe-assess-*` folder); a shutdown hook removes it if the process stops; no cache.
- ✅ AC-6: `http`, `ftp`, user info and non-443 ports without allowlist entry → `DOWNLOAD_BLOCKED`, the test server saw no connection (`HttpsFetcherTest.blocksOtherSchemesUserInfoAndPortsWithoutConnecting`, `SnapshotDownloaderTest.preflightChecksEveryUrlWithoutConnecting`).
- ✅ AC-7: names resolving to loopback, RFC 1918, CGNAT, link-local/metadata, ULA, `0.0.0.0/8`, multicast, broadcast and IPv4-mapped forms are blocked without connecting (`AddressRulesTest` table of 29 blocked and 18 public addresses, `HttpsFetcherTest.blocksHostsResolvingToBlockedAddressesWithoutConnecting`).
- ✅ AC-8: with a resolver that answers 127.0.0.1 first and 192.0.2.10 afterwards, the name is resolved once and the connection goes to 127.0.0.1 only (`connectsOnlyToTheCheckedAddress`).
- ✅ AC-9: `host`, `host:port`, IP, `IP:port`, `[v6]:port` and CIDR entries reopen exactly their destinations; other ports, hosts and ranges stay blocked (`allowlistReopensExactlyTheListedDestinations`, `AllowlistAndSettingsTest`).
- ✅ AC-10: up to 3 redirects (301/302/307/308) followed, a 4th fails; redirects to `http`, to the metadata address and to a name resolving to a private address → `DOWNLOAD_BLOCKED` without connecting there.
- ✅ AC-11: a self-signed server certificate, a server without the configured CA and a certificate for another name → `DOWNLOAD_FAILED`, not retried; the extra CA file (`downloadCaFile`) is trusted in addition to the system store; there is no switch to turn verification off.
- ✅ AC-12: requests carry exactly `Host`, `User-Agent: off-engine/<version>`, `Accept-Encoding: gzip, identity`, `Connection: close` (checked on the test server and in the manual run).
- ✅ AC-13: `gzip` / `x-gzip` decoded before hashing (also chunked); `br` and broken gzip → `DOWNLOAD_FAILED`.
- ✅ AC-14: expected manifest sizes and announced `Content-Length` above the per-file or per-order limit → `DOWNLOAD_TOO_LARGE` before reading the body (no request at all for manifest sizes); streaming without `Content-Length` and a small gzip that inflates beyond the limit stop as soon as the decoded bytes pass the limit.
- ✅ AC-15: expected sizes larger than the free space of the job volume → `DOWNLOAD_TOO_LARGE`, no request made.
- ✅ AC-16: idle timeout (stalled body) retried and then `DOWNLOAD_TIMEOUT`; connect timeouts and stalled TLS handshakes → `DOWNLOAD_TIMEOUT`; the order deadline stops a trickling download and is not retried. Defaults 10 s / 60 s / 1 h, configurable.
- ✅ AC-17: 8 files with parallelism 3: at most 3 requests at the same time on the server; default 4.
- ✅ AC-18: 503 twice then 200 succeeds after delays 1× and 2× the base; 502/504 tried 3 times; `Retry-After` in seconds and as HTTP date honoured; above 60 s no retry (`DOWNLOAD_FAILED`); 204/400/403/404/410/500/501 fail at once.
- ✅ AC-19: content SHA-256 of the decoded bytes compared with the binding; an HTML error page gives `BINDING_MISMATCH`.
- ✅ AC-20: manifest digest checked first (`BINDING_MISMATCH`, input `manifest`), file list compared before any file download (every extra and missing path named), oversized files stopped early, wrong size or digest named per path.
- ✅ AC-21: without a manifest the manifest is rebuilt from the downloaded sizes and digests and compared (one `BINDING_MISMATCH`).
- ✅ AC-22: any download failure rejects the order before checks run, no report; each affected path with its code (manual run: `x.txt` `DOWNLOAD_FAILED`, `y.txt` `DOWNLOAD_BLOCKED`).
- ✅ AC-23: messages and log lines show `scheme://host/path` only: no query (`?token=…`, `?sig=…` absent), no user info, no port, no response body ("secret body" of the 404 absent), no resolved address of a blocked name.

## Edge Cases
- ✅ EC-1: no `Content-Length` → limits while streaming.
- ✅ EC-2: 200 with an HTML page → `BINDING_MISMATCH`; without binding it is bound as downloaded.
- ✅ EC-3: the same URL for two paths is downloaded for each and verified against each entry.
- ✅ EC-4: a host with one public and one private address is blocked.
- ✅ EC-5: `2130706433`, `0x7f.1`, `0177.0.0.1`, `127.1`, `[::1]`, `[::ffff:7f00:1]`, `0.0.0.0`, `255.255.255.255` normalised and blocked without a lookup.
- ✅ EC-6: partial files live only in the job directory, which is deleted in `finally` and by a shutdown hook; an interrupted download stops (`cancelled`).
- ✅ EC-7: `Retry-After: 61` → no further try, `DOWNLOAD_FAILED`.

## Bugs
None open.

## Security
- Fixed during QA: a JVM-wide SOCKS proxy setting could have routed connections past the checked address; sockets are now opened with `Proxy.NO_PROXY`.
- Fixed during QA: a read or connect shortened by the order deadline was classified as an idle timeout (still `DOWNLOAD_TIMEOUT`, but retried); it now ends the download at once.
- Fixed during QA: the "port not allowed" message no longer repeats the port (errors show scheme, host and path only).
- Checked: request line and `Host` header come from the parsed URI (no CR/LF injection); response heads are limited (64 KiB, 128 fields); chunk sizes and decoded bytes are counted against the limits; paths cannot leave the job directory (path rules, file/folder clashes refused); the content file name is sanitised; IPv6 zone ids are refused; TLS host name verification is always on.

## Automated Tests
- Unit/integration (core): `AddressRulesTest` (87), `HttpsFetcherTest` (29), `SnapshotDownloaderTest` (11), `AllowlistAndSettingsTest` (26), `AssessDownloadTest` (15), new cases in `OrderTest`; CLI: 3 new cases in `AssessCommandTest`. `./mvnw -B verify` green (format, Error Prone + NullAway, tests, coverage gates, javadoc).
- Manual: the built `ofe.jar` against a local HTTPS server (openssl test CA): content and file-list orders issued, empty allowlist blocked, missing CA failed, 404 and redirect-to-http named per path.
- E2E: none for this feature (no HTTP endpoint yet; PROJ-13).

## Screenshots
None (no UI).
