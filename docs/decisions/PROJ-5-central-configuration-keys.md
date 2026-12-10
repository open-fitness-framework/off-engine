# PROJ-5: Every setting is a ConfigKey read through ConfigLoader

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-5-issuer-keys-jwks/design.md](../../features/PROJ-5-issuer-keys-jwks/design.md), Decision Log

## Context

PROJ-5 needed issuer and key settings in the CLI, in `serve` and in the engine. A loader in the CLI would have left the engine and the HTTP service without the same validated settings. Every later feature with settings (PROJ-3, 6, 13, 17, 20, 21) added them the same way.

## Decision

Every setting is a `ConfigKey` in `off-engine-core` (`config/ConfigKey.java`) with a YAML name, an `OFE_…` environment variable and a CLI option, read through `ConfigLoader` into `EffectiveConfig`. No module reads its own environment variables. Exceptions are only variables the OFE refuses on purpose (`HEALTH_TOKEN`, `OFE_OFC_PUBLISH_TOKEN`: secrets come from files).

## Alternatives considered

- **Config loader in the CLI:** the engine and `serve` would need their own parsing; PROJ-7 and PROJ-13 use the same `IssuerConfig` without the CLI

## Consequences

- A new setting is a new `ConfigKey`, with Javadoc stating its unit; it appears in `ofe config show` and has file, environment and option forms.
- The runner refuses every `ConfigKey` that is not a check setting (`RUNNER_CONFIG_NOT_ALLOWED`); a setting read from the raw environment escapes that guard.
- Core depends on a YAML parser.

## Check

`git grep -nE '"(OFE_[A-Z_]+|PORT)"' -- '*/src/main/*.java' ':!**/config/ConfigKey.java'` finds only the `OFE_EVENT` log marker and refused secret variables (`PublishSettings.ENV_TOKEN`). **Fails today:** `ServerConfig.java:20-26` (`PORT`, `OFE_DATA_DIR`, `OFE_JOB_DIR`) and `cli/RunnerCommand.java:73` (`OFE_JOB_DIR`); listed in [architecture.md](../architecture.md) section 9.
