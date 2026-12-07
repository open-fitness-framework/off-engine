# PROJ-18: Publishing the OFE's Own Artifacts to the OFC

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-17 (OFC settings, token file, CA file, retry rules, `ofe publish`), PROJ-7 (method document, pinned check configuration), PROJ-4 (manifest format), PROJ-9 and PROJ-11 (the definitions the OFE ships), PROJ-3 (health component `ofc`), PROJ-15 (event catalogue)
- OFF Catalogue (`open-fitness-framework/off-catalogue`): PROJ-4 (public lookup of the digests held under an id), PROJ-5 (id ownership), PROJ-6 (`POST /v1/definitions`), PROJ-16 (`POST /v1/artifacts` for `method`, `schema` and `configuration`)

## User Stories
- As an evaluator I want the method, manifest format, definitions and check configuration a report pins to be in the same OFC as the report so that I can resolve every OFE-made pin there.
- As an operator I want the OFE to publish its own artifacts to the configured OFC by itself so that I don't have to remember it after every upgrade or configuration change.
- As an operator I want the OFE never to add its documents under an id that already holds something else in the OFC so that a collision with another publisher's document is reported, not mixed.
- As a data publisher using the CLI I want to publish the OFE's artifacts with one command so that my reports published with `ofe publish --report` can be resolved too.

## Out of Scope
- Profiles, schemas and codelists from the artifact directories, and definitions of third-party plug-ins and external checks: they belong to their authors, who publish them
- The order format and the external check protocol schema: reports don't pin them (they stay available through `ofe order-format`, `ofe check-protocol` and the release)
- Resolving a collision (e.g. reassigning an id in the OFC): that is the OFC operator's job (`ofc ownership reassign`)
- Keeping records of what this OFE published: an id held with other digests is always a collision
- Making report publishing (PROJ-17) wait for the artifact set
- Metrics for artifact publication (it runs once per start; health and logs show it)

## Acceptance Criteria

**The artifact set**
- [ ] AC-1: Given an OFE, then its artifact set is: the manifest format `https://open-fitness-framework.org/ofe/manifest-format/v1` (OFC type `schema`, media type `application/schema+json`), the method document `https://open-fitness-framework.org/ofe/method/v1` (type `method`, `application/json`), every definition the OFE ships (`https://open-fitness-framework.org/defs/schema-conformity/1.0` and `https://open-fitness-framework.org/defs/attribute-completeness/1.0`, published as definitions), and, when `checkConfiguration` is set, the pinned check configuration (type `configuration`, `application/json`); each with exactly the bytes and digest the OFE pins in its reports (`ofe manifest-format`, `ofe method`, the check configuration file).
- [ ] AC-2: Given the set, then nothing else is published: no profile, schema or codelist from the artifact directories, and no definition of a plug-in or external check that the OFE does not ship.

**The collision rule**
- [ ] AC-3: Given a publication of the set, then before anything is sent the OFE looks up, for every artifact, which digests the OFC holds under its id (public read endpoints, OFC PROJ-4); an artifact held with its own digest counts as done, whoever published it; an id the OFC does not hold is to be published; an id held only with other digests is a collision.
- [ ] AC-4: Given at least one collision, then nothing of the set is sent, the set is `failed` with code `ARTIFACT_ID_COLLISION`, and `artifacts.collision` is logged at `WARN` with every colliding id; the message for the check configuration says that a changed configuration needs a new id.
- [ ] AC-5: Given no collision, then only the artifacts still to be published are sent, in the order manifest format, method, definitions, configuration: the definitions with `POST <ofc>v1/definitions` (`Content-Type: application/json`), the others with `POST <ofc>v1/artifacts?artifactType=<type>&id=<id>` and the media type of AC-1, each with its exact bytes, `Content-Digest` and the token; when every one has answered `201` or `200`, the set is `published`.
- [ ] AC-6: Given a failure while looking up or sending, then it is transient or permanent as in PROJ-17 AC-8; a permanent one (e.g. `403` or `409` because another publisher took the id between the lookup and the upload, or `422`) stops the publication, leaves what was already stored, and marks the set `failed` with the OFC's code.

**`ofe serve`**
- [ ] AC-7: Given publishing is configured (PROJ-17 AC-1), when `serve` starts, then it publishes the set in the background; startup, `/readyz`, jobs and report publishing (PROJ-17) neither wait for it nor depend on its outcome.
- [ ] AC-8: Given a transient failure, then the whole publication (AC-3 to AC-5) is repeated with growing waits, honouring `Retry-After`, until `ofc.retryFor` has passed since startup; then the set is `failed` with the last code. A collision or a permanent failure is not retried; the next start tries again.
- [ ] AC-9: Given `/health` with publishing configured, then the `ofc` entry also has `artifacts` with `status` `pending`, `published` or `failed`, and on `failed` the `code` and, for a collision, the colliding ids; the component's own status (PROJ-17 AC-14) is unchanged by it.

**`ofe publish --artifacts`**
- [ ] AC-10: Given `ofe publish --artifacts` with the OFC settings of PROJ-17 (and the configuration that names `checkConfiguration`, if any), then it checks the token with `GET <ofc>v1/publisher` as in PROJ-17 AC-16 and publishes the set as in AC-3 to AC-6, retrying transient failures for `--retry-for`; `--artifacts` together with `--report`, or neither, exits `2`.
- [ ] AC-11: Given a run, then it exits `0` when the set is published (everything held or stored), `1` for a collision or a refusal by the OFC (the colliding ids or the code are printed), `2` for invalid input or configuration, `3` for an internal error and `4` when the OFC is still unavailable after the retries; stdout lists every artifact with its id, digest, kind and `held`, `stored`, `collision` or `not sent`, and `--json` writes one JSON document with the same content.

**Observability, contract and tests**
- [ ] AC-12: Given a publication of the set, then the events `artifacts.published` (`INFO`: number held and stored, duration), `artifacts.retrying` (`INFO`: attempt, code, next wait), `artifacts.collision` (`WARN`: the colliding ids) and `artifacts.failed` (`WARN`: code) are logged and join the event catalogue in `docs/operations.md`; no log line contains a token or a document's content.
- [ ] AC-13: Given `openapi.yaml`, then it describes the `artifacts` member of the `ofc` health entry, and the E2E tests validate every response against it.
- [ ] AC-14: Given the tests, then PROJ-17's stand-in OFC also serves the id lookup and `POST /v1/definitions`, checked against a pinned copy of the OFC's `openapi.yaml` that includes OFC PROJ-6; they cover: an empty OFC (everything `stored`), a second start (everything `held`, nothing sent), a partly filled OFC (the held ones skipped, the rest stored), identical documents held from another publisher (`held`), a colliding id (nothing sent, `failed`, the id logged and in `/health`), a check configuration changed under the same id (collision with the new-id message), `503` with `Retry-After` and then success, a `409` after the lookup (`failed`, not retried), and `ofe publish --artifacts` exiting `0`, `1`, `2` and `4`.
- [ ] AC-15: Given `docs/operations.md`, then it states that `serve` publishes the artifact set at every start when an OFC is configured, the collision rule, and that a changed check configuration needs a new id for its publication.

## Edge Cases
- EC-1: No `checkConfiguration` → the set has no configuration; the rest is published as usual.
- EC-2: The OFE is upgraded and ships a new version of an artifact → a new version always has a new id (versioned artifacts never change their bytes), so it is published as a new id; the old ones stay in the OFC for older reports.
- EC-3: The Python reference check ships the attribute completeness definition with the same bytes as the Java check → it is one artifact of the set, published once.
- EC-4: The OFC is unreachable when `serve` starts → `serve` runs normally; the set stays `pending` and is retried (AC-8).
- EC-5: The token lacks the publisher role → the OFC answers `403` for the first upload: permanent, `failed` with that code; the `ofc` component already shows `not_publisher` (PROJ-17 AC-14).
- EC-6: A definition is refused with `422` (e.g. the OFC's off-core reads it differently) → `failed` with that code and the violations' codes logged; what was stored before it stays.
- EC-7: Two OFE instances with the same OFC start at the same time → both may find an id not held; one stores it, the other gets `200` (same bytes) or a permanent refusal and tries again at its next start, where the lookup shows it as `held`.

## Technical Requirements (optional)
- The OFC host, token, CA file and retry settings are PROJ-17's; this feature adds no setting.
- The lookups use the OFC's public read endpoints; the token is sent only with uploads and `GET /v1/publisher`.

## Open Questions
- [ ] _none_

## Product Decisions
- The set is what reports pin and the OFE itself makes: method document, manifest format, shipped definitions and the deployment's check configuration. Profiles, schemas, codelists and third-party definitions belong to their authors; publishing them would make the OFE their owner in the OFC (2026-12-07).
- `serve` publishes the set at every start when an OFC is configured, and `ofe publish --artifacts` does it from the CLI, so a deployment's OFC always holds what its reports pin without a manual step (2026-12-07).
- Check first, publish only what is missing: an artifact held with its own digest is done, whoever published it (2026-12-07).
- The OFE never adds its document under an id that already holds something else: one collision means nothing of the set is sent, and the colliding ids are reported. A set this OFE could not finish earlier never looks like a collision, because what it uploaded matches exactly (2026-12-07).
- No records of earlier publications: a check configuration changed under the same id is a collision, so a changed configuration needs a new id, as `docs/operations.md` already advises (2026-12-07).
- Report publishing stays independent of the artifact set; a collision is visible in `/health` and the log but does not stop reports (2026-12-07).
