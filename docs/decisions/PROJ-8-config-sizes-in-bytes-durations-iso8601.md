# PROJ-8: Size settings are byte counts, duration settings ISO 8601

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-8-evidence/design.md](../../features/PROJ-8-evidence/design.md), Decision Log

## Context

Settings exist as YAML keys, environment variables and options, and operators share env files between the `ofe` and `runner` services. PROJ-8 chose plain byte counts; PROJ-27 chose ISO 8601 for `checkTimeout` to match the other duration settings. PROJ-11, 12 and 20 use bytes, PROJ-12, 13, 14 and 17 ISO durations.

## Decision

Every size setting is a plain number of bytes without a unit suffix. Every duration setting is an ISO 8601 duration (`PT10M`).

## Alternatives considered

- **Units such as `16MiB`:** more readable, but parsed differently across file, environment and option

## Consequences

- A new size or duration setting follows the same notation, and its `ConfigKey` Javadoc says "in bytes" or "an ISO 8601 duration".
- This covers settings only; runner protocol fields and log fields have their own forms (`runTimeMs`, `…Seconds`).

## Check

`git grep -nE '"(Ki|Mi|Gi)B"' -- '*/src/main/*.java'` finds nothing, and every `*Bytes`/`*Heap`/time key in `config/ConfigKey.java` states its unit in its Javadoc.
