# PROJ-14: The runner only runs checks; the OFE alone judges and signs

**Status:** in force
**Date:** 2026-12-06
**Source:** [features/PROJ-14-check-runner/design.md](../../features/PROJ-14-check-runner/design.md), Decision Log

## Context

PROJ-14 moved check execution out of the process that holds the signing key. The runner runs untrusted code (plug-ins, external programs), so anything it says may be forged. PROJ-19 ("the runner's answer is untrusted"), PROJ-20 (evidence seal checked by the OFE) and PROJ-27 (deadline computed by the OFE) build on this.

## Decision

The runner and its workers return raw PROJ-11 response documents (also for Java plug-ins) or crash markers, and `validated` verdicts only for records the OFE asked about. The OFE alone reads them strictly, builds records, checks the evidence SHA-256 seals, validates definitions and signs. A forged runner can do no more than a misbehaving check.

## Alternatives considered

- **A result format of its own for the runner:** two readers for the same content; one strict reader for everything the runner says is smaller to secure

## Consequences

- A feature must never let the runner pre-build records, digests or decisions the OFE trusts without checking.
- The runner never gets key material, tokens or the signer.
- A Java check that returns nothing is `CHECK_OUTPUT_INVALID` in remote mode, not `CHECK_FAILED`.

## Check

`git grep -nE '\b(Signer|SigningKey|KeyStore|EvidenceStore|Assessor|EvidenceAssembly|CheckExecutor)\b' -- off-engine-core/src/main/java/org/openfitnessframework/off/engine/runner/RunnerServer.java off-engine-core/src/main/java/org/openfitnessframework/off/engine/runner/worker/` finds nothing.
