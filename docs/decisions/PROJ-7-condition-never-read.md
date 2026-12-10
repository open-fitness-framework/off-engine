# PROJ-7: The OFE never reads a requirement's condition

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-7-orders-reports-assess/design.md](../../features/PROJ-7-orders-reports-assess/design.md), Decision Log

## Context

The OFE produces evidence; the OVA decides fitness. PROJ-7 had to decide what a definition without a registered check yields, and reading the condition was the obvious shortcut. Confirmed by the human in #35.

## Decision

The OFE never reads a requirement's `condition` (thresholds, comparisons). A definition without a registered check always gives a `test` record with `earl:untested`.

## Alternatives considered

- **Take the record kind from the requirement's condition:** the OFE would start reading thresholds; statement lists have no condition at all

## Consequences

- No feature derives behaviour, kind or result from `condition`.
- A metric without a check shows `earl:untested`; evaluators exclude it for the kind mismatch.

## Check

`git grep -nE '\.condition\(\)|"condition"' -- '*/src/main/*.java'` finds nothing.
