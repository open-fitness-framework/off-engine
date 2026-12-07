# QA Report: PROJ-18 Publishing the OFE's Own Artifacts to the OFC (#69)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-07

## Result
**Production-ready:** Yes
- Acceptance criteria: 15 of 15 passed
- Edge cases: 7 of 7 passed (EC-2 and EC-7 checked through the design and the code)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

The tests talk to PROJ-17's stand-in OFC. It is an HTTPS server on loopback with a test CA that is generated at test time. For this feature it gained:
- the public id lookup `GET /v1/artifacts?id=` (with paging),
- typed uploads `POST /v1/artifacts?artifactType=method|schema|configuration&id=`,
- `POST /v1/definitions`,
- id ownership, id type and version rules.

It checks every request and every answer against the pinned OFC `openapi.yaml`. The pinned copy was updated to OFC commit `f51ea90`, which includes OFC PROJ-4, -5, -6 and -16. While doing this, a gap in the contract checker was fixed: query-parameter schemas with `$ref` are now resolved. Every test asserts that the stand-in found no contract violation.

## Acceptance Criteria
- ✅ AC-1: The set is, in this order:
  - the manifest format (`schema`, `application/schema+json`),
  - the method (`method`, `application/json`),
  - the two shipped definitions,
  - the check configuration (`configuration`, `application/json`), only when it is set.

  Each has exactly the bytes and digest of `ManifestFormat.v1()`, `MethodDocument.v1()`, `OfeDefinitions` and the configuration file. A definition whose bytes don't match its pin is refused. Tested in `ArtifactPublicationTest`, `PublishArtifactsCommandTest` and `ArtifactPublishIT`.
- ✅ AC-2: The set is built only from these sources. Artifact directories, plug-ins and external checks are never consulted (`CliSupport.artifactSet`). The E2E `serve` sends exactly the 5 artifacts.
- ✅ AC-3: Every id is looked up before anything is sent, without the token, following every page. An artifact held with its own digest counts as `held`, also when another publisher stored it. An id the OFC doesn't hold is sent. An id held only with other digests is a collision.
- ✅ AC-4: On a collision nothing is sent: no `POST` reaches the stand-in. The set is `failed` with `ARTIFACT_ID_COLLISION`, and `artifacts.collision` (WARN) lists the ids. For the check configuration the message adds "a changed check configuration needs a new id".
- ✅ AC-5: Only the missing artifacts are sent, in the spec's order. Definitions go to `POST v1/definitions`, the others to `v1/artifacts?artifactType=…&id=…`. Each request carries the exact bytes, the media type, `Content-Digest` and `Authorization: Bearer`. The order of requests and their bytes are asserted.
- ✅ AC-6: These failures are transient: `503` with `Retry-After`, an unreachable OFC, an unreadable token. These are permanent: `409 VERSION_TAKEN` after the lookup, `422 INVALID_DEFINITION`, `403 PUBLISHER_ROLE_REQUIRED`. A permanent failure stops the run with the OFC's code, and what was already stored stays in the OFC.
- ✅ AC-7: `serve` starts the set on its own thread after startup. `/readyz` answers 200 and jobs succeed while the OFC is unreachable and the set is `pending` (`ArtifactSetServiceTest`).
- ✅ AC-8: After a transient failure the whole attempt (lookup and upload) is repeated with `RetryPolicy` and `Retry-After`. The test sees a wait of at least 1 s and the lookups run twice. When the deadline passes, the set ends `failed` with the last code. A collision or a permanent failure is not retried.
- ✅ AC-9: `/health` → `checks.ofc.artifacts` shows `pending`, `published` or `failed`. On `failed` it adds `code`, and for a collision also `collisions`. The component itself stays `up` during a collision.
- ✅ AC-10: `ofe publish --artifacts` first checks the token with `GET v1/publisher`. Without the publisher role it exits 1 before any lookup. Then it publishes and retries for `--retry-for`. `--artifacts` together with `--report` exits 2, and so does giving neither.
- ✅ AC-11: The exit codes are covered in the CLI tests and E2E:
  - 0: published
  - 1: collision or refusal
  - 2: invalid input or an invalid check configuration
  - 4: OFC still unavailable

  Exit 3 is the CLI's generic internal-error path. stdout has one line per artifact: kind, id, digest and `held` / `stored` / `collision` / `not sent`. `--json` writes one document.
- ✅ AC-12: The four events are in `OfeEvent` and in the catalogue in `docs/operations.md` (`EventCatalogueDocTest`). Tests assert that no event or log line contains the token or a document's content.
- ✅ AC-13: `openapi.yaml` 0.6.0 describes `HealthCheck.artifacts`. `ArtifactPublishIT` validates every `/health` answer against the served document.
- ✅ AC-14: Every listed case is covered:
  - empty OFC
  - second start (everything held, no `POST`)
  - partly filled OFC
  - identical documents from another publisher
  - colliding id
  - changed configuration
  - `503` with `Retry-After`
  - `409` after the lookup
  - `ofe publish --artifacts` with exit 0, 1, 2 and 4
- ✅ AC-15: `docs/operations.md` describes:
  - publication at every start, in the runbooks section,
  - the collision rule,
  - the new-id rule for a changed check configuration,
  - the `artifacts` member in the health table,
  - the outgoing endpoints.

## Edge Cases
- ✅ EC-1: Without `checkConfiguration` the set has 4 artifacts (CLI test and core test).
- ✅ EC-2: Ids are versioned: a new version is a new id, so the lookup finds nothing under it and it is published. Checked through the design and the code.
- ✅ EC-3: A definition given twice with the same bytes is one artifact (`ArtifactSet.of` removes the duplicate, as tested in core).
- ✅ EC-4: With the OFC unreachable, `serve` is ready, the set stays `pending` and is retried (server test).
- ✅ EC-5: A token without the publisher role leads to `403 PUBLISHER_ROLE_REQUIRED`, which is permanent (core test).
- ✅ EC-6: `422 INVALID_DEFINITION` ends the run as `failed` with that code, and `artifacts.failed` logs the codes of the OFC's `violations` in its `violations` field (only the codes, no pointers or messages). The artifacts stored before it stay. (Fixed after acceptance round 1: the violation codes were not logged before; test `aRefusedDefinitionLogsTheCodesOfTheViolationsOnlyAndKeepsWhatWasStored`.)
- ✅ EC-7: When two instances race, the loser gets `200` (same bytes), which counts as stored, or a permanent refusal. Its next start finds the artifact `held`. Checked through the code.

## Bugs
None open. Two problems were found and fixed during the build: the contract checker did not resolve parameter `$ref`s, and the restart test reused a fixture directory.

## Security
- The lookup is public: no `Authorization` header (asserted). The token is sent only with uploads and `GET v1/publisher`.
- Paging follows `next` only when the link lies below the configured base URL. Redirects are still not followed (PROJ-17).
- Logs contain only ids, digests, counts and codes, never document bytes or the token.
- No new setting, secret or state.

## Automated Tests
- `off-engine-core`: `ArtifactPublicationTest` (12 tests).
- `off-engine-server`: `ArtifactSetServiceTest` (3 tests).
- `off-engine-cli`: `PublishArtifactsCommandTest` (7 tests).
- `off-engine-e2e`: `ArtifactPublishIT` (3 ordered scenarios with the runnable JAR).
- The PROJ-17 tests still pass.

## Screenshots
None: no UI.
