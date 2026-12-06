# PROJ-17: Publishing to the OFC (`publish`)

**Status:** Planned
**Created:** 2026-12-06

## Dependencies
- PROJ-7 (issued reports), PROJ-8 (evidence store with sidecars, `--evidence-dir`), PROJ-13 (HTTP service: job resource, `reports/` in the data directory), PROJ-3 (health component `ofc`), PROJ-5 (file rules for secrets), PROJ-15 (event catalogue, metrics)
- OFF Catalogue (`open-fitness-framework/off-catalogue`): PROJ-5 (gateway token, role `ofc:publish`, `GET /v1/publisher`), PROJ-16 (evidence upload, `POST /v1/artifacts`), PROJ-7 (report ingest, `POST /v1/reports`). PROJ-17 is handed to the factory only after OFC PROJ-7 is merged.

## User Stories
- As a data publisher running `ofe assess` in a release pipeline I want to publish the report and its evidence to the OFC with one command so that evaluators and agents can find them.
- As an operator of the HTTP service I want every succeeded job's report and evidence published to the configured OFC, with retries, so that clients need no extra step.
- As an evaluator I want a report's evidence to be in the OFC before the report itself so that every report I find there has its evidence available.
- As an operator I want to see pending and failed publications (job, `/health`, logs, metrics) so that I notice an expired token or an unreachable OFC early.

## Out of Scope
- Publishing the OFE's own artifacts (method document, manifest format, order format, definitions): separate feature PROJ-18
- A per-job choice whether to publish: with an OFC configured, `serve` publishes every succeeded job
- Getting or refreshing tokens (e.g. OIDC client credentials): the deployment keeps the token file current
- Withdrawing or deleting published reports (OFC PROJ-12)
- Publishing reports `serve` issued before publishing was configured (that is what `ofe publish` is for)
- Several reports in one `ofe publish` call
- Verifying the report's signature before publishing (the OFC verifies it against the issuer's JWKS)
- End-to-end tests against a real OFC: a follow-up once the OFC publishes a versioned image (OFC PROJ-14)

## Acceptance Criteria

**Configuration**
- [ ] AC-1: Given `ofc.baseUrl` (`OFE_OFC_BASE_URL`, `--ofc` for `ofe publish`), then publishing is configured; the value must be an HTTPS URL ending with `/`, otherwise `serve` and `publish` exit `2` with `INVALID_OFC_BASE_URL`. The OFC host comes only from configuration, never from a report or an order.
- [ ] AC-2: Given publishing is configured, then the token is read from `ofc.tokenFile` (`OFE_OFC_TOKEN_FILE`, `--token-file`), surrounding whitespace removed, before every publication attempt and every `ofc` health check; at startup a missing or empty file exits `2` with `OFC_TOKEN_FILE_INVALID`, and a file readable by group or others on POSIX exits `2` with `KEY_FILE_PERMISSIONS` (PROJ-5 rules, symbolic links allowed).
- [ ] AC-3: Given the environment variable `OFE_OFC_PUBLISH_TOKEN` is set, then `serve` and `publish` exit `2` with `OFC_TOKEN_IN_ENVIRONMENT` and a message pointing to `OFE_OFC_TOKEN_FILE`.
- [ ] AC-4: Given `ofc.caFile` (`OFE_OFC_CA_FILE`), then its PEM certificates are trusted for OFC requests in addition to the JDK's; a file that cannot be read, contains no certificate or contains private key material exits `2`. Redirects from the OFC are not followed.
- [ ] AC-5: Given publishing is configured and evidence links would not point at the OFC's copies (in `serve`: `evidenceBaseUrl` is set and is not `<ofc.baseUrl>artifacts/sha256/`; in `ofe publish`: an evidence `href` of the report does not start with it), then the warning `publish.evidence_url_mismatch` is logged (scheme, host and path of both), once at startup for `serve` and once per run for `ofe publish`, and publishing goes on.

**Publishing one report**
- [ ] AC-6: Given a report and its evidence files, when it is published, then first every evidence file the report lists is uploaded once with `POST <ofc>v1/artifacts?artifactType=evidence`: its exact bytes, `Content-Type` from its sidecar's `mediaType`, `Content-Digest` with its SHA-256 and `Authorization: Bearer <token>`; only after every evidence upload has answered `201` or `200` are the report's exact JWS bytes sent with `POST <ofc>v1/reports` and `Content-Type: application/vc+jwt`. A report without evidence sends only the report.
- [ ] AC-7: Given every part answered `201` or `200`, then the publication is `published` and the absolute URL of the report's `Location` is recorded; given an evidence upload fails, then the report is not sent.
- [ ] AC-8: Given a failure, then it is transient when no answer came (connection failure, timeout), the OFC answered `5xx`, `429` or `401`, or the token file could not be read (`OFC_TOKEN_UNREADABLE`); every other answer (`403`, `409`, `413`, `415`, `422`, other `4xx`) is permanent and ends the publication as `failed` with the OFC's problem `code`, or `OFC_HTTP_<status>` when the answer has none.
- [ ] AC-9: Given the OFC answers the report with `report.equivocation: true`, then the publication is `published`, and `publish.equivocation` is logged at `WARN` with the report's digest and id.

**`ofe serve`**
- [ ] AC-10: Given publishing is configured, when a job succeeds, then the job is `succeeded` at once and its report and evidence are published in the background; the job resource shows `publication` with `status` `pending`, `published` (with the report's OFC URL) or `failed` (with the code). Without publishing configured, and for failed or cancelled jobs, the job resource has no `publication`.
- [ ] AC-11: Given a transient failure, then the whole publication (AC-6) is repeated with growing waits, honouring `Retry-After`, until `ofc.retryFor` (`OFE_OFC_RETRY_FOR`, default `PT24H`) has passed since the job succeeded; then it is `failed` with the last code.
- [ ] AC-12: Given many succeeded jobs, then at most `ofc.parallelism` (`OFE_OFC_PARALLELISM`, default 2) publications run at the same time, and publishing never delays or blocks jobs.
- [ ] AC-13: Given a report issued while publishing is configured, then it is recorded as pending in the data directory until it is published or failed; when `serve` starts, every pending report is published again, with its retry period still counted from its job's success. Reports issued before publishing was configured are never published by `serve`.
- [ ] AC-14: Given `/health` (PROJ-3) with publishing configured, then the `ofc` component is `up` when `GET <ofc>v1/publisher` with the current token answers `200` with `publisher: true` within PROJ-3's timeout, otherwise `down` with a fixed error (`unreachable`, `timeout`, `token_rejected`, `not_publisher`); it is never critical, and its entry also carries the number of `pending` publications and of `failed` ones since startup.

**`ofe publish`**
- [ ] AC-15: Given `ofe publish --report <file> [--evidence-dir <dir>]`, then before any request it checks that the file is a compact JWS whose payload off-core reads as a report and that every evidence item of the report is in `<dir>` as `<sha256-hex>` with the pinned digest, plus `<sha256-hex>.json` with `mediaType`; any gap exits `2` naming the missing or mismatching digest, and nothing is sent.
- [ ] AC-16: Given complete inputs, then `ofe publish` first requests `GET <ofc>v1/publisher`; if the answer is not `200` with `publisher: true`, it exits `1` with `OFC_NOT_PUBLISHER` (or `4` when the OFC stays unreachable, AC-17) without uploading anything; otherwise it publishes as in AC-6.
- [ ] AC-17: Given a transient failure (AC-8), then `ofe publish` repeats the publication with growing waits, honouring `Retry-After`, for up to `--retry-for` (default `PT2M`), and exits `0` when published (every part stored or already there), `1` when the OFC refused a part (its code is printed), `2` for invalid input or configuration, `3` for an internal error, and `4` when the OFC is still unavailable after the retries.
- [ ] AC-18: Given a run, then stdout lists every part with its type, digest and `stored` (`201`) or `unchanged` (`200`), and the report's OFC URL; `--json` writes one JSON document with the same content.

**Observability, contract and tests**
- [ ] AC-19: Given publications, then the events `publish.finished` (`INFO`: report digest, `jobId` when it comes from a job, evidence files stored and unchanged, the report's OFC URL, duration), `publish.retrying` (`INFO`: report digest, attempt, code, next wait), `publish.failed` (`WARN`: report digest, code), `publish.equivocation` and `publish.evidence_url_mismatch` are logged and join the event catalogue in `docs/operations.md` (PROJ-15); no log line contains the token, the JWS, evidence bytes or a query string, and OFC URLs are logged as scheme, host and path.
- [ ] AC-20: Given metrics are on (PROJ-15), then `ofe_publications_total` (`result`: `published`, `failed`), `ofe_publications_pending` and `ofe_publication_retries_total` are served, with no report id, digest or URL in a label.
- [ ] AC-21: Given `openapi.yaml`, then it describes the job resource's `publication` object and the `pending` and `failed` members of the `ofc` health entry, and the E2E tests validate every response against it.
- [ ] AC-22: Given the tests, then a stand-in OFC (HTTPS with a test CA generated at test time) serves `GET /v1/publisher`, `POST /v1/artifacts` and `POST /v1/reports`, and checks every request and answer against a pinned copy of the OFC's `openapi.yaml` (the source commit recorded next to it); they cover: a report with evidence published (`201` everywhere), a re-run (`200` everywhere, exit `0`), evidence refused with `415` (report not sent, `failed`), the report refused with `422` (`failed` with that code), `503` with `Retry-After` and then success, `401` and then success after the token file was replaced, a token without the publisher role (`ofe publish` exits `1`, `ofc` is `down`), an unreachable OFC (exit `4` after `--retry-for`), and a pending publication that is published after `serve` restarts.
- [ ] AC-23: Given `docs/operations.md`, then it lists `OFE_OFC_BASE_URL`, `OFE_OFC_TOKEN_FILE`, `OFE_OFC_CA_FILE`, `OFE_OFC_RETRY_FOR` and `OFE_OFC_PARALLELISM`, the publication records in the data directory, the `ofc` health component as built, and that the OFE needs outgoing HTTPS to the OFC.

## Edge Cases
- EC-1: The OFC refuses an evidence file's media type (`415`, its allowlist) or size (`413`) → permanent: the report is not sent, the publication is `failed` with the OFC's code; it can be published with `ofe publish` once the OFC accepts the file.
- EC-2: The OFC answers `422 UNKNOWN_KEY` (its copy of the OFE's JWKS lacks the report's `kid`, e.g. right after a key rotation whose JWKS is not served yet) → permanent `failed`; `ofe publish` publishes it once the JWKS is served.
- EC-3: The token file is replaced while `serve` runs → the next attempt and the next health check use the new token; a file that is missing, empty or unreadable at that moment is a transient failure (`OFC_TOKEN_UNREADABLE`).
- EC-4: The same report is published again (re-run, restart) → every part answers `200`, the publication is `published`, nothing is stored twice.
- EC-5: `serve` shuts down during a publication → the publication stays pending and resumes after the next start (AC-13); shutdown does not wait for publications beyond its grace period.
- EC-6: A pending record whose report or evidence file is missing from the data directory → `failed` with `PUBLICATION_INPUT_MISSING`, not retried.
- EC-7: A stored evidence file no longer matches its digest → it is not uploaded, the publication is `failed` with `EVIDENCE_CORRUPT`, and `evidence.corrupt` is logged (PROJ-13).
- EC-8: Publishing is configured but the OFC is unreachable at startup → `serve` starts anyway (`ofc` is not critical); publications stay pending and are retried.

## Technical Requirements (optional)
- The token is sent only in `Authorization`; no OFC response body and no token is logged.
- The stand-in OFC lives in test code; the test environment runs no OFC image.
- Every option has a configuration-file and environment-variable form (`docs/design-system.md`).

## Open Questions
- [ ] _none_

## Product Decisions
- PROJ-17 publishes reports and their evidence only; the OFE's own artifacts (method document, formats, definitions) become PROJ-18, because they serve a different user (OFE maintainers, once per release), the OFC does not require a report's pins to be in the catalogue, and definition publishing in the OFC (its PROJ-6) is not built yet (2026-12-06).
- Both `ofe publish` (pipelines using `ofe assess`) and `ofe serve` (after every job) publish (2026-12-06).
- With an OFC configured, `serve` publishes every succeeded job; whether a deployment publishes is the operator's decision, so a deployment whose clients' reports and evidence may not become public must not configure an OFC (2026-12-06).
- Evidence first, report last: the report is sent only when the OFC holds all its evidence, so the catalogue never shows a report whose evidence it lacks; a repeat is always safe because the OFC answers `200` for what it holds (2026-12-06).
- `evidenceBaseUrl` stays independent of publishing; a mismatch with the OFC's artifact location is only a warning, so that a deployment can keep hosting evidence itself (2026-12-06).
- The OFC token comes only from a file that is read for every attempt, like the signing key and the health token; the documented variable `OFE_OFC_PUBLISH_TOKEN` is refused because environment variables leak. How the gateway issues machine tokens is the combined deployment's decision (2026-12-06).
- Transient failures (including `401`, since the token file may have been rotated) are retried for up to 24 h in `serve` and 2 min in `ofe publish`; everything else fails at once with the OFC's code. The job itself stays `succeeded` (2026-12-06).
- Pending publications survive a restart through records in the data directory; reports from before publishing was configured are never published automatically (2026-12-06).
- `ofe publish` checks only that the report and its evidence are complete; the signature is the OFC's check (2026-12-06).
- `ofe publish` exits `4` when the OFC is still unavailable after its retries, so pipelines can tell "try later" from "refused" (`1`) (2026-12-06).
- The `ofc` health component checks the token with `GET /v1/publisher`, so an expired token or a missing role shows up before a publication fails (2026-12-06).
- Tests use a stand-in OFC checked against a pinned copy of the OFC's OpenAPI document; a test against the real OFC follows once it has a versioned image (2026-12-06).
