# Project Map

This project runs through the **Software Factory**. off-engine is the OFF Engine (OFE): a Java engine with a CLI and an optional HTTP job API, delivered as a JAR, an OCI image and Maven modules. It is not deployed from this repo.

## Workflow
1. `/init`: once at the start (done). Briefing → vision (`docs/PRD.md`), stack (`docs/stack.md`), API guide (`docs/design-system.md`), operations (`docs/operations.md`), feature map (`features/INDEX.md`), skeleton.
2. `/write-spec PROJ-X`: write the spec for a feature in an interview → `features/PROJ-X-name/spec.md`. The spec is the contract.
3. `/to-factory PROJ-X`: hand over to the factory. The factory builds, tests and opens a pull request.
4. Review and merge the pull request.

## Where things are
- `docs/briefing.md`: starting point and scope
- `docs/PRD.md`: vision, goals, constraints
- `docs/stack.md`: technical decisions and conventions (binding for the factory)
- `docs/design-system.md`: API and output guide (Java API, CLI, HTTP API, logs, versioned artifacts)
- `docs/operations.md`: what this project delivers, the state, secrets and health components the combined deployment needs, deviations
- `features/`: feature map and per feature `spec.md` (you), `design.md` + `qa-report.md` (factory)
- `.factory/setup.json`: how to install and check; `.factory/Dockerfile`: adds the JDK to the factory job image
- Specification: https://github.com/open-fitness-framework/off-specification (tracks `0.3-draft`); shared library: https://github.com/open-fitness-framework/off-core

## Rules
- Spec first, then implementation. No feature without `spec.md`.
- `./mvnw -B verify` must be green (format, Error Prone + NullAway, tests, coverage, javadoc).
- The engine (`off-engine-core`) knows neither HTTP nor CLI. The OFE produces evidence and never decides fitness.
- Check code runs in the runner when serving HTTP; no record contents, tokens or keys in logs. Spec ambiguities become issues on the specification repo.
- Commits: `type(PROJ-X): description`, in English.
