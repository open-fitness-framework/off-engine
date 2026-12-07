# Pinned copy of the OFC's OpenAPI document

`openapi.yaml` in this folder is an unchanged copy of the OFF Catalogue's API contract, used by the
stand-in OFC of the PROJ-17 and PROJ-18 tests (`org.openfitnessframework.off.engine.publish.StandInOfc`), which
checks every request it receives and every answer it gives against it.

- Repository: https://github.com/open-fitness-framework/off-catalogue
- File: `off-catalogue-server/src/main/resources/openapi/openapi.yaml`
- Commit: `f51ea90c809970a0bbdda86aed04df58944d7fd3` (document version 0.1.0; includes OFC PROJ-4 id lookup, PROJ-5 id ownership, PROJ-6 `POST /v1/definitions` and PROJ-16 uploads of `method`, `schema` and `configuration`)

Update it only by copying a newer version of that file and recording its commit here.
