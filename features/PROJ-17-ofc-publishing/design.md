# Design: PROJ-17 Publishing to the OFC (`publish`)

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither the OFE's HTTP API nor picocli)
+-- config ConfigKey                 five new settings: ofc.baseUrl (OFE_OFC_BASE_URL, --ofc),
|                                    ofc.tokenFile (OFE_OFC_TOKEN_FILE, --token-file), ofc.caFile
|                                    (OFE_OFC_CA_FILE, --ofc-ca-file), ofc.retryFor (OFE_OFC_RETRY_FOR,
|                                    --retry-for), ofc.parallelism (OFE_OFC_PARALLELISM,
|                                    --ofc-parallelism); in YAML also as a nested "ofc:" mapping
+-- publish
|   +-- PublishSettings              reads and checks the five settings once at startup: HTTPS base
|   |                                URL ending with "/", token file (PROJ-5 rules), CA file, retry
|   |                                period, parallelism; refuses OFE_OFC_PUBLISH_TOKEN
|   +-- OfcToken                     reads the token file again before every attempt and every
|   |                                health check (rotation without restart)
|   +-- ReportParts                  what one publication sends: the report's exact JWS and every
|   |                                distinct evidence file it lists, found in an evidence directory
|   |                                with its sidecar (checked before anything is sent)
|   +-- OfcClient                    the HTTPS client for the OFC: GET v1/publisher, POST
|   |                                v1/artifacts?artifactType=evidence, POST v1/reports; JDK trust
|   |                                store plus ofc.caFile, no redirects, no proxy, bearer token only
|   |                                in Authorization
|   +-- Publisher                    one publication attempt: evidence first, report last; turns
|   |                                every answer into stored/unchanged, transient or permanent
|   +-- RetryPolicy                  growing waits (1 s, 2 s, 4 s … at most 10 min), at least the
|   |                                OFC's Retry-After, never past the retry deadline
|   +-- PublicationRecords           the pending records in <data directory>/publications/
+-- OfeCode                          new codes (INVALID_OFC_BASE_URL, OFC_TOKEN_FILE_INVALID, …)
+-- events OfeEvent                  publish.configured, publish.finished, publish.retrying,
                                     publish.failed, publish.equivocation,
                                     publish.evidence_url_mismatch, publish.record_failed

off-engine-server (Javalin adapter)
+-- ServiceSetup                     carries the optional PublishSettings
+-- internal
|   +-- Publications                 the background publisher of serve: records a succeeded job's
|   |                                report as pending, runs at most ofc.parallelism attempts at a
|   |                                time, schedules retries without holding a slot, resumes the
|   |                                records at startup, counts pending and failed
|   +-- JobService / Job / JobView   a succeeded job gets its publication state (pending,
|   |                                published with URL, failed with code)
|   +-- ServiceRoutes                the job resource shows "publication"
|   +-- HealthComponents             new component "ofc" (never critical) with "pending" and
|   |                                "failed" counts
|   +-- OfeMetrics                   ofe_publications_total, ofe_publications_pending,
|                                    ofe_publication_retries_total
+-- openapi.yaml                     Publication schema, ofc health entry members (version 0.5.0)

off-engine-cli
+-- ofe publish                      --report, --evidence-dir, --ofc, --token-file, --ofc-ca-file,
|                                    --retry-for, --json, --config: checks the inputs, checks the
|                                    token, publishes with retries, prints every part
+-- ofe serve                        reads the publish settings, warns about an evidenceBaseUrl
                                     that is not the OFC's artifact location, starts publishing

tests
+-- core test-jar: StandInOfc        a stand-in OFC over HTTPS (test CA generated at test time)
|                                    that checks every request and answer against the pinned copy
|                                    of the OFC's openapi.yaml (src/test/resources/ofc/, source
|                                    commit recorded next to it); scriptable answers per call
+-- off-engine-e2e: PublishIT        the runnable JAR against the stand-in OFC: ofe publish and
                                     ofe serve as processes, the cases of AC-22
```

## B) Data Model
**Publication record** (one file per pending report, `<data directory>/publications/<sha256-hex>.json`,
written atomically, deleted when the publication ends as published or failed):
- `reportDigest`: SHA-256 hex of the report's JWS (the report itself is `reports/<hex>.jws`)
- `jobId`: the job that issued it
- `succeededAt`: when the job succeeded (the retry period counts from here, also after a restart)

The record has no token, no URL and no report content. Evidence files are found through the report's
own evidence list in `evidence/` (PROJ-8). A record exists only for reports issued while publishing
was configured, so older reports are never published by `serve` (AC-13).

**Publication state in memory** (per job, shown in the job resource):
- `status`: `pending`, `published` or `failed`
- `url`: the absolute URL of the report's `Location` at the OFC (when `published`)
- `code`: the OFC's problem `code`, `OFC_HTTP_<status>` or the OFE's own code (when `failed`)

**Job resource** (`GET /v1/jobs/{id}`): new optional member `publication` with the state above, only
for succeeded jobs with publishing configured.

**`ofc` health entry**: `status`, `critical: false`, `latencyMs` or `error` (`unreachable`, `timeout`,
`token_rejected`, `not_publisher`) plus `pending` (publications waiting or running now) and `failed`
(publications failed since startup).

**`ofe publish` output**: one line per part (`evidence <sha256-hex> stored|unchanged|refused <code>`,
then `report …`), then `url <report URL>`; with `--json` one JSON document with `status`
(`published`, `failed`, `unavailable`), `code` when not published, `parts` (`type`, `digest`,
`result`) and `url`.

## C) Technical Decisions
- **One publisher for both entry points.** `ofe publish` and `serve` call the same core `Publisher`
  for one attempt and the same `RetryPolicy`; only the retry period (default 2 min vs. 24 h) and the
  surroundings differ. So the order "evidence first, report last" and the transient/permanent rule
  (AC-8) exist exactly once.
- **The client lives in core, not in the server module.** Both the CLI and `serve` need it, and the
  core rule is "no HTTP *API*, no picocli" (downloads already use an HTTPS client there). It uses the
  JDK `HttpClient` (as the gateway JWKS fetch does): HTTP/1.1, no redirects (a `3xx` counts as a
  permanent `OFC_HTTP_3xx`), no proxy, connect timeout 10 s, request timeout 2 min (health check
  2.5 s, below PROJ-3's 3 s).
- **Trust:** the JDK's trust store plus the certificates of `ofc.caFile`; a CA file that cannot be
  read, has no certificate or contains a private key block stops the start (exit 2).
- **Token read for every attempt.** The token file is checked with the PROJ-5 rules at startup
  (exit 2 for missing, empty or too open), and read again before every attempt and every health
  check; a file that is missing or empty at that moment is the transient `OFC_TOKEN_UNREADABLE`.
  The token never appears in a log line, a record, an exception message or `toString`.
- **Evidence integrity before upload.** Every evidence file is read and hashed before it is sent; a
  mismatch is `EVIDENCE_CORRUPT` (permanent, `evidence.corrupt` logged), a missing report, evidence
  file or sidecar is `PUBLICATION_INPUT_MISSING` (permanent). `Content-Digest` (RFC 9530) lets the
  OFC check the bytes as well.
- **Location → URL.** The OFC answers with the metadata URL `/v1/artifacts/sha256/<hex>`, absolute
  or relative; a relative one is resolved against `ofc.baseUrl` (assumption confirmed in the check).
- **Background publishing never touches jobs.** The job becomes `succeeded` first; the record is
  written right before that (a file write, no network). Attempts run on their own pool of at most
  `ofc.parallelism` threads; waiting for a retry holds no slot (a scheduler re-queues the attempt).
- **Restart.** At startup `serve` reads every record and queues it; the deadline is `succeededAt +
  ofc.retryFor`. A record whose deadline has already passed gets exactly one more attempt (a
  transient failure then ends it as `failed`), so a long outage does not silently drop reports.
- **Shutdown (EC-5).** After the job shutdown, running attempts are interrupted and the pool gets at
  most 2 s; records stay, so the publications resume on the next start.
- **Re-runs are safe (EC-4).** The OFC answers `200` for parts it holds; `200` counts as success
  (`unchanged`).
- **Equivocation (AC-9).** Read from the `report.equivocation` member of the OFC's answer to `POST
  v1/reports`; still `published`, plus a `WARN` line.
- **Evidence URL mismatch (AC-5)** is only a warning: once at `serve` startup (comparing
  `evidenceBaseUrl`), once per `ofe publish` run (first evidence `href` that does not start with the
  OFC's artifact location); both URLs as scheme, host and path.
- **Metrics follow the events** as in PROJ-15: `publish.finished` and `publish.failed` count
  `ofe_publications_total{result}`, `publish.retrying` counts `ofe_publication_retries_total`;
  `ofe_publications_pending` is read when scraped.
- **Exit codes of `ofe publish`:** `0` published, `1` refused (permanent answer, including
  `OFC_NOT_PUBLISHER`), `2` invalid input or configuration, `3` internal error, `4` still unavailable
  after `--retry-for`.
- **Stand-in OFC in core's test JAR.** It is used by core, CLI, server and E2E tests alike; the
  pinned `openapi.yaml` of the OFC (commit `432e4c5`) lies next to it with its source recorded, and
  every request and answer is checked against it (status, headers, body schema).

## D) Dependencies
- No new packages. The JDK's `HttpClient` and `javax.net.ssl` at runtime; the stand-in OFC uses the
  JDK's `HttpsServer` and the existing test dependency `json-schema-validator`.

## E) Backend Needed?
Yes: background publishing in the HTTP service, a CLI command and outgoing HTTPS to the OFC; no
database (records are files in the data directory).

## F) Operations
- **New dependency → health check:** the OFC, as the component `ofc` that `health.components` already
  lists; **not critical** (jobs still finish, publishing is retried). Only shown with publishing
  configured.
- **New state → `state`:** the publication records in the data directory (`publications/`), part of
  the existing `ofe-data` volume; `state` in `.factory/delivery.json` stays `[]` (nothing runs here),
  `docs/operations.md` section 3 names them for the combined deployment.
- **New secrets (names only):** `OFE_OFC_TOKEN_FILE` (already listed); the token itself is a mounted
  file. `OFE_OFC_PUBLISH_TOKEN` is refused.
- **Network:** the OFE needs outgoing HTTPS to the OFC (documented in section 8).
- **Feature flag:** none; publishing is configuration (`ofc.baseUrl`).

## Decision Log
- **Decision:** publishing code in `off-engine-core` (`publish` package) | **Alternative:** in
  `off-engine-server`, with the CLI depending on it | **Trade-off:** core gains an HTTP client (it
  already has one for downloads), but `ofe publish` does not need the server module's internals
  (2026-12-06)
- **Decision:** JDK `HttpClient` | **Alternative:** the raw-socket client of the downloads |
  **Trade-off:** the download client exists for SSRF controls the OFC does not need (its host comes
  from configuration); `HttpClient` is simpler and already used for the gateway JWKS (2026-12-06)
- **Decision:** a record file per pending report | **Alternative:** one journal file |
  **Trade-off:** many small files, but each is written and deleted atomically and independently, no
  locking or compaction (2026-12-06)
- **Decision:** an expired record gets one last attempt after a restart | **Alternative:** fail it at
  once | **Trade-off:** at most one extra request per record; a report is not lost just because the
  OFE was down longer than the retry period (2026-12-06)
- **Decision:** `ofc.retryFor` is one setting for both commands, `--retry-for` its option; when it is
  not set, `serve` uses 24 h and `ofe publish` 2 min | **Alternative:** two settings |
  **Trade-off:** one name to learn; a deployment that sets it for `serve` also changes `ofe publish`
  in the same environment, which is rarely shared (2026-12-06)
- **Decision:** an unreadable token file shows the `ofc` component as `token_rejected` |
  **Alternative:** a fifth error text | **Trade-off:** keeps the spec's fixed list; both mean "no
  token the OFC accepts" (2026-12-06)
- **Decision:** `ofe publish` strips trailing whitespace of the report file and sends the JWS without
  it | **Alternative:** refuse the file | **Trade-off:** like `verify-binding --from-report`; a JWS
  never contains whitespace, so nothing signed is changed (2026-12-06)
