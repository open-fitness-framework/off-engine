# Design: PROJ-18 Publishing the OFE's Own Artifacts to the OFC

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core
+-- publish
|   +-- OfeArtifact                  one artifact of the set: kind (schema, method, definition,
|   |                                configuration), id, exact bytes, SHA-256, OFC type, media type
|   +-- ArtifactSet                  the set in publishing order: manifest format, method, the
|   |                                shipped definitions (given by the caller, deduplicated by id and
|   |                                digest), the check configuration when set
|   +-- ArtifactPublisher            one attempt: looks every id up (public GET v1/artifacts?id=,
|   |                                all pages, no token), classifies held / to publish / collision,
|   |                                then sends only the missing ones in order (definitions to
|   |                                POST v1/definitions, the rest to POST v1/artifacts?artifactType=
|   |                                &id=); transient/permanent exactly as Publisher (PROJ-17 AC-8)
|   +-- ArtifactPublication          repeats attempts after transient failures until a deadline
|   |                                (RetryPolicy), logs artifacts.published / .retrying /
|   |                                .collision / .failed; the caller sleeps or schedules
|   +-- internal/OfcClient           + lookup(id) (public, follows the "next" link only below the
|                                    base URL), uploadArtifact(type, id, …), postDefinition(…)
+-- report/CheckConfiguration        keeps the exact file bytes (bytes()) for the set
+-- OfeCode                          ARTIFACT_ID_COLLISION
+-- events/OfeEvent                  artifacts.published, artifacts.retrying, artifacts.collision,
                                     artifacts.failed

off-engine-checks
+-- OfeDefinitions.artifacts()       the two shipped definitions as OfeArtifacts (resource bytes,
                                     checked against the pinned digests)

off-engine-server
+-- ServiceSetup                     + the artifact set (null without publishing)
+-- internal/ArtifactSetPublishing   one background thread per start: runs ArtifactPublication,
|                                    sleeps between retries, deadline = start + ofc.retryFor;
|                                    state pending / published / failed (code, colliding ids)
+-- internal/HealthComponent(s)      details become JSON values; the ofc entry gains "artifacts"
+-- openapi.yaml                     HealthCheck.artifacts (version 0.6.0)

off-engine-cli
+-- ofe publish --artifacts          exclusive with --report (both or neither → exit 2); loads the
|                                    registry and check configuration like serve, checks the token,
|                                    publishes the set with --retry-for, prints one line per artifact
+-- ofe serve                        builds the set and hands it to the server

tests
+-- StandInOfc                       + GET /v1/artifacts?id= (ArtifactRefPage), POST /v1/definitions,
|                                    POST /v1/artifacts for method/schema/configuration with ids,
|                                    id ownership and id type; pinned OFC openapi.yaml updated to a
|                                    commit that includes OFC PROJ-6
+-- ArtifactPublisherTest (core), health/serve tests (server), PublishCommandTest (cli),
    PublishIT (e2e: the cases of AC-14 against the runnable JAR)
```

## B) Data Model
**Artifact** (in memory only): `kind` (`schema`, `method`, `definition`, `configuration`), `id`,
`sha256`, `bytes`, OFC `artifactType`, `mediaType` (`application/schema+json` for the manifest
format, `application/json` for the others).

**Result per artifact** of an attempt: `held` (the OFC holds this id with this digest), `stored`
(sent and answered `201`/`200`), `collision` (the id holds only other digests), `not sent`.

**Set state** (in memory, `serve` only): `status` `pending` | `published` | `failed`; on `failed`
`code` and, for `ARTIFACT_ID_COLLISION`, `collisions` (the colliding ids).

**`/health` `ofc` entry:** new member `artifacts`: `{ "status": "failed", "code":
"ARTIFACT_ID_COLLISION", "collisions": ["https://…"] }`. `pending` and `failed` (report
publications, PROJ-17) stay as they are; the component's own `status` is still the publisher check.

**`ofe publish --artifacts` output:** one line per artifact `<kind> <id> <sha256-hex> <result>`
(a refusal adds the code to the artifact it hit); `--json`: `{ "status": "published" | "failed" |
"unavailable", "code"?, "collisions"?, "artifacts": [ { "kind", "id", "digest": {algorithm,
value}, "result", "code"? } ] }`.

## C) Technical Decisions
- **The set is built by the entry points, the logic lives in core.** Core knows the manifest
  format, the method and the check configuration; the shipped definitions live in
  `off-engine-checks`, so the CLI passes them in. Definitions of plug-ins and external checks are
  never added (AC-2); the Python reference check ships the same bytes as the Java check, so its
  definition is the same artifact (EC-3).
- **Lookup first, all of it, without the token.** Every id is looked up before anything is sent;
  a collision anywhere means nothing is sent. Pages are followed through `next` only when it lies
  below the OFC's base URL. An id held with our digest is `held` (whoever stored it).
- **Same failure rules as reports.** No answer, `5xx`, `429` and `401` are transient; every other
  answer is permanent with the OFC's code (`OFC_HTTP_<status>` without one). A permanent failure
  stops the attempt; what was stored stays.
- **Retry:** the whole attempt (lookup and upload) is repeated, waits from `RetryPolicy`
  (growing, at least `Retry-After`), deadline = start of `serve` + `ofc.retryFor`, or start of the
  run + `--retry-for` for the CLI.
- **Background in `serve`:** a single daemon thread started after `jobs.start()`; nothing waits
  for it, `/readyz` does not look at it, report publishing has its own pool. Shutdown interrupts it.
- **`ofe publish --artifacts`** checks the token first (`GET v1/publisher`, as for `--report`),
  then publishes. Exit `1` for a collision or a refusal, `4` when still unavailable.
- **Health details become JSON values** (numbers or objects) so the `ofc` entry can carry the
  `artifacts` object; the other components are unchanged.

## D) Dependencies
None new.

## E) Backend Needed?
Yes: outgoing HTTPS to the OFC from `serve` and the CLI; no new state on disk.

## F) Operations
- No new setting, secret or state; the OFC is already the non-critical `ofc` health component.
- `docs/operations.md`: publication at every start, the collision rule, the new-id rule for a
  changed check configuration, the four new events.

## Decision Log
- **Decision:** a refused artifact is printed as `not sent` with the OFC's code | **Alternative:**
  a fifth result `refused` | **Trade-off:** keeps the four results the spec lists; the code says
  why (2026-12-07)
- **Decision:** one thread per start instead of the report publication pool | **Alternative:**
  share the pool | **Trade-off:** the set never takes a slot from report publishing (AC-7)
  (2026-12-07)
