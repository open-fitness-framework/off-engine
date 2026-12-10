# PROJ-8: Report size is checked before signing, assuming fixed-length ES256

**Status:** in force
**Date:** 2026-12-05
**Source:** [features/PROJ-8-evidence/design.md](../../features/PROJ-8-evidence/design.md), Decision Log

## Context

PROJ-8 promises that nothing above `maxReportBytes` is ever signed and no evidence is stored for a report that will not be issued. Checking after signing would break both. PROJ-23 (KMS/HSM signer) will add another `Signer`.

## Decision

The report's size is measured before signing, with a signer that only records the length of the signing input; the JWS length is that length + 1 + 86 (ES256, raw 64-byte R||S). Every `Signer` must produce fixed-length JOSE ES256 signatures.

## Alternatives considered

- **Sign, then check the length:** a report above the limit would be signed, and its evidence stored

## Consequences

- A KMS or HSM signer (PROJ-23) converts DER signatures to raw R||S.
- Another algorithm needs a change of the size check first.

## Check

`git grep -n 'ES256_SIGNATURE_CHARS' -- off-engine-core/src/main` shows the constant `86` in `report/internal/Assessor.java`, and `git grep -n '"alg"' -- off-engine-core/src/main` shows only ES256.
