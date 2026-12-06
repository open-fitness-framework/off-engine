# QA Report: PROJ-17 Publishing to the OFC (`publish`) (#66)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-06 · **Commit:** `0026712` (all tests); the commit that adds this report contains no code changes

## Result
**Production-ready:** Yes
- Acceptance criteria: 23 of 23 passed (AC-12 checked through the design and the code; no load test)
- Edge cases: 8 of 8 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one High bug found and fixed during QA, see "Bugs")

The tests talk to a stand-in OFC: an HTTPS server on loopback whose certificate comes from the test CA, generated at test time. It answers `GET /v1/publisher`, `POST /v1/artifacts` and `POST /v1/reports`. It checks every request and every answer against a pinned copy of the OFC's `openapi.yaml` (`off-engine-core/src/test/resources/ofc/`, source commit `432e4c5` recorded in `SOURCE.md`): paths, query parameters, required headers, status codes, `Content-Type` and the body schemas. Every test that uses it asserts that the stand-in found no contract violation.

## Acceptance Criteria
**Configuration**
- ✅ AC-1: These settings are refused with `INVALID_OFC_BASE_URL` and exit `2`: a missing, `http:`, relative or `/`-less base URL, or one with a query, fragment or user info. Tested for `serve` and `publish` and in `PublishSettingsTest`. The OFC host comes only from configuration; the report's evidence `href` is only compared with it (AC-5) and never contacted.
- ✅ AC-2: The token comes from the file, with whitespace stripped. A missing or empty file → `OFC_TOKEN_FILE_INVALID`. A group- or world-readable file → `KEY_FILE_PERMISSIONS`. A symbolic link is followed. The file is read before every attempt and every health check: tests replace the token file between attempts and between publisher checks.
- ✅ AC-3: `OFE_OFC_PUBLISH_TOKEN` stops `serve` and `publish` with `OFC_TOKEN_IN_ENVIRONMENT` (exit `2`). The message names `OFE_OFC_TOKEN_FILE` and does not contain the value.
- ✅ AC-4: A CA file that is missing or too large, has no certificate or contains `PRIVATE KEY` exits `2`. The test CA via `--ofc-ca-file` / `OFE_OFC_CA_FILE` is trusted in addition to the JDK's CAs. Without it the stand-in counts as unreachable, and no request reaches it. A `302` is not followed (`OfcClientTest.redirectsAreNotFollowed`).
- ✅ AC-5: `serve` logs `publish.evidence_url_mismatch` once at startup when `evidenceBaseUrl` differs from `<ofc>artifacts/sha256/`. `ofe publish` logs it once per run for a foreign evidence `href`. URLs are written as scheme, host and path only.

**Publishing one report**
- ✅ AC-6: Evidence comes first, each file once (duplicates are removed), with its exact bytes, the sidecar's `Content-Type`, `Content-Digest: sha-256=:…:`, `Authorization: Bearer` and `artifactType=evidence`. The exact JWS bytes follow as `application/vc+jwt`. A report without evidence sends only the report. The tests assert the order of the requests and the bytes the stand-in received, compared with `reports/<hex>.jws`.
- ✅ AC-7: `published` with the absolute URL from `Location`; a relative `Location` is resolved against `ofc.baseUrl`. If an evidence upload is refused (`415`), no report request is sent.
- ✅ AC-8: These are transient and retried: `503` (with `Retry-After`), `500`, `401`, an unreadable token (`OFC_TOKEN_UNREADABLE`) and an unreachable OFC (`OFC_UNREACHABLE`). `415` and `422` are permanent and carry the OFC's `code`. `OFC_HTTP_<status>` is used when the answer has no code. A `429` is classified as transient in the code, but there is no test against the stand-in for it: the pinned OFC contract documents no `429`, so the stand-in may not send one.
- ✅ AC-9: `report.equivocation: true` → `published`, plus `publish.equivocation` at WARN with `reportDigest` and `reportId`.

**`ofe serve`**
- ✅ AC-10: The job is `succeeded` at once, and `publication` moves from `pending` to `published` (with the URL) or `failed` (with the code). Without publishing there is no `publication` member (server tests and E2E). The member is set only for succeeded jobs.
- ✅ AC-11: Waits grow from 1 s and double up to 10 min. They honour `Retry-After` (seconds or HTTP date) and are capped at the deadline. The deadline is `succeededAt + ofc.retryFor` (default `PT24H`); after it the publication is `failed` with the last code. Tested in `PublishSupportTest` and `PublisherTest`.
- ✅ AC-12: A fixed pool of `ofc.parallelism` (default 2, 1–64) runs publications on its own threads. Jobs only write the record and hand over; waiting retries hold no thread (scheduler). Checked through the design and the code; there is no load test.
- ✅ AC-13: A record `publications/<hex>.json` is written before the job is shown as succeeded and deleted when the publication ends. E2E: a job stays `pending` while the OFC is down. After the restart the log shows `publish.configured` with `resumed=1` and `publish.finished` with the same `jobId`, and the record is gone. Reports from before publishing was configured get no record.
- ✅ AC-14: `ofc` is `up` and never critical. It is `down` with `not_publisher`, `unreachable`, `timeout` or `token_rejected`. Its entry carries `pending` and `failed`. Server tests and E2E; the E2E checks the `/health` answer against `openapi.yaml`.

**`ofe publish`**
- ✅ AC-15: These exit `2` before any request: invalid JWS or report (`INVALID_REPORT`), a missing evidence file (`EVIDENCE_MISSING`), a wrong digest (`EVIDENCE_DIGEST_MISMATCH`) or a sidecar without `mediaType` (`EVIDENCE_SIDECAR_INVALID`). Each names the digest, and the stand-in receives no request.
- ✅ AC-16: `GET v1/publisher` comes first. Without the publisher role: exit `1` with `OFC_NOT_PUBLISHER` and no upload (the stand-in sees only the publisher request).
- ✅ AC-17: Exit `0` for published, `1` for refused (code printed), `2` for invalid input or configuration, `4` for an OFC still unavailable after `--retry-for` (tested with an unreachable port and with persistent `503`). Exit `3` is the existing mapping for internal errors.
- ✅ AC-18: Text output lists every part as `<type> <hex> stored|unchanged|refused [code]` plus `url <url>`. `--json` gives one JCS document `{status, code?, parts[{type, digest{algorithm,value}, result, code?}], url?}`.

**Operations**
- ✅ AC-19: The events `publish.configured`, `.finished`, `.retrying`, `.failed`, `.equivocation`, `.evidence_url_mismatch` and `.record_failed` are in the code and in the catalogue in `docs/operations.md` (`EventCatalogueDocTest`). Tests assert that the token does not appear in the logs or stderr, in either `serve` or `publish`. The JWS and evidence bytes are never logged. URLs go through `LogUrls` (no query or user info).
- ✅ AC-20: The metrics are `ofe_publications_total{result="published"|"failed"}` (both series present from the start), `ofe_publications_pending` and `ofe_publication_retries_total`. The server test asserts their values and that the scrape contains no digest and no OFC host.
- ✅ AC-21: `openapi.yaml` (0.5.0) describes `Job.publication` (status-dependent `if/then`) and `pending` / `failed` in the health entry. `PublishIT` checks every job, health and submit answer against the served document.
- ✅ AC-22: The stand-in OFC is described above. Every scenario the AC lists is covered: `201` everywhere, re-run `200` / exit `0`, `415` (report not sent), `422`, `503` + `Retry-After` then success, `401` then success with the replaced token file, no publisher role (exit `1`, `ofc` down), unreachable (exit `4` after `--retry-for`), and pending → published after a `serve` restart (E2E with the runnable JAR).
- ✅ AC-23: `docs/operations.md` lists the five `OFE_OFC_*` settings, the publication records in the data directory (section 3), the `ofc` component as built (section 4, with the deviation row updated), the events and metrics (section 5) and outgoing HTTPS to the OFC (section 8). `docs/design-system.md` names exit codes `1` and `4` of `publish`.

## Edge Cases
- ✅ EC-1: Evidence refused with `415` is permanent: the report is not sent, the publication is `failed` with `UNSUPPORTED_MEDIA_TYPE` and `ofe publish` exits `1`. `413` follows the same path (any 4xx except 401/429).
- ✅ EC-2: `422 REPORT_REJECTED` (the OFC's code for violations such as `UNKNOWN_KEY`; the stand-in sends this violation) → `failed` with `REPORT_REJECTED`, not retried.
- ✅ EC-3: A token file replaced while running is used by the next attempt and the next health check. A missing file at that moment is transient (`OFC_TOKEN_UNREADABLE`).
- ✅ EC-4: A re-run answers `200` for every part, `unchanged`, and exits `0`; nothing is stored twice.
- ✅ EC-5: On shutdown publications are interrupted (at most 2 s) and their records stay. Tested by stopping and restarting the server in the server test and in E2E.
- ✅ EC-6: A record whose report is missing → `failed` with `PUBLICATION_INPUT_MISSING`, no request, record deleted. A missing evidence file or sidecar has the same result.
- ✅ EC-7: A changed evidence file is not uploaded: `evidence.corrupt` is logged and the publication is `failed` with `EVIDENCE_CORRUPT`.
- ✅ EC-8: `serve` starts while the OFC is unreachable: `ofc` is down, `/readyz` answers 200 and the publication stays `pending` and is retried.

## Bugs
- **B-1 (High, fixed in this build):** a test-scope declaration of `json-schema-validator` in `off-engine-cli/pom.xml` overrode the compile dependency inherited from off-core, so the runnable JAR lacked the library and `ofe serve` failed at startup. `PublishIT` caught it; the declaration was removed (the library reaches the tests through off-core anyway) and the full build including all E2E tests is green.

## Security
- **Token:** read only from a file with mode `0600` (PROJ-5 rules) and refused in the environment. It is sent only as `Authorization: Bearer` to the configured OFC origin. It never appears in logs, stderr, `toString` or exceptions (asserted in tests).
- **No SSRF through reports or orders:** the OFC URL comes only from configuration; evidence `href`s are only compared.
- **Network:** HTTPS only, no proxy, no redirects, connect timeout 10 s and request timeout 2 min. OFC answer bodies are read up to 1 MiB, and only plain problem codes (`[A-Z][A-Z0-9_]{0,63}`) reach logs and the job resource.
- **CA file:** refused if it contains private key material.
- **Data directory:** record file names are checked as SHA-256 hex; invalid or oversized files are skipped and logged.
- **Metrics:** labels come only from fixed sets.
- No findings.

## Automated Tests
- **Unit (core):** `PublishSettingsTest`, `PublisherTest` (14 scenarios against the stand-in OFC), `PublishSupportTest` (retry policy, records, URL logging), `OfcClientTest`.
- **Server:** `PublishServiceTest` (job `publication`, health `ofc`, metrics, restart, missing input, without publishing).
- **CLI:** `PublishCommandTest` (exit codes 0/1/2/4, text and JSON output, environment and configuration file), `ServeCommandTest` (options, token variable, URL warning).
- **E2E:** `PublishIT` (failsafe execution `publish`) with the runnable JAR: `ofe serve` and `ofe publish` against the stand-in OFC, every OFE answer checked against `openapi.yaml`.
- `./mvnw -B clean verify` is green: Spotless, Error Prone + NullAway, all tests, JaCoCo gates and javadoc.

## Screenshots
None: the feature has no UI (CLI and HTTP API only).
