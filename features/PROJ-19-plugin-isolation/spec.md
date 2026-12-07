# PROJ-19: Plug-in Isolation: No Plug-in Code in the OFE Process

**Status:** Planned
**Created:** 2026-12-07

## Dependencies
- PROJ-6 (check SPI, registry, plug-in directory, registry digest, failure codes)
- PROJ-7 (report building and the definition plug-in pass on the final report; method document v1)
- PROJ-14 (check runner, `hello`, one job at a time, `RUNNER_FAILED`) and PROJ-15 (runner protocol v2, replaced here by v3)
- PROJ-10 (`ofe conformance info`) and PROJ-18 (`ofe publish --artifacts`): both build the check registry but run no checks
- PROJ-11 as the model: external checks are already registered from a declaration without running any code
- Plug-in projects such as `off-checks-inspire-tn` target the first OFE release that contains this feature

## User Stories
- As an operator I want the OFE process, which holds the signing key, the tokens and network access, never to run plug-in code when it serves with the check runner, so that a malicious or compromised plug-in JAR cannot steal the key or other tenants' data (PRD success criterion: "Check code never runs in the process that holds the signing key and network access when the OFE runs as a service").
- As an operator I want to inspect a plug-in JAR (its checks, versions, definitions and digest) without running its code, so that I can decide whether to install it.
- As a plug-in author I want to declare my checks in a manifest and be told precisely when manifest and classes disagree, so that my JAR behaves the same in the CLI, in local mode and with the runner.
- As a plug-in author I want my `DefinitionPlugin` to keep working when the OFE serves with the runner, so that third-party definitions keep their consistency rules.
- As an operator I want the OFE and the runner to detect different JAR bytes behind the same check id and version, so that reports always name the checks that actually ran.
- As a CLI user I want to be told when plug-in code runs in the same process as my signing key, so that installing a JAR is a visible trust decision.

## Out of Scope
- A fresh runner JVM per job or per plug-in (cross-job memory carry-over, plug-ins tampering with each other inside the runner): PROJ-20
- An operator allowlist of plug-in JARs by digest or signature, marketplace signing and vetting: PROJ-21
- Digests of external check directories in the registry digest: PROJ-21, together with the allowlist
- The implementation's digest in the report's `assessment.tools`: PROJ-22, after an issue on the specification repository
- A KMS or HSM signer: PROJ-23
- Artifact access for external checks: PROJ-24
- Running `ofe assess` (CLI) through the check runner; the CLI keeps running checks in its own process
- Isolating plug-ins from each other inside the runner; network isolation per check
- Tooling that generates manifests (Maven plugin, generator command); `ofe checks list --verify` checks them
- Changes to external checks and to the external check protocol
- Built-in checks: they are part of the OFE, have no manifest and keep their `DefinitionPlugin`s in the OFE process
- Removing or changing methods of the `Check` SPI; embedders of `off-engine-core` keep passing `Check` objects

## Acceptance Criteria

**Plug-in manifest**
- [ ] AC-1: Given the engine, when the plug-in manifest format is requested (`ofe plugin-manifest`, `--ref`), then it returns one JSON Schema 2020-12 document with `$id` `https://open-fitness-framework.org/ofe/plugin-manifest/v1` and its `ArtifactRef`; v1 bytes never change.
- [ ] AC-2: Given a plug-in JAR, then its manifest is the file `META-INF/ofe/plugin-manifest.json` with exactly the members `format` (the format id of AC-1) and `checks`: a non-empty array of checks, each with exactly `id` (an absolute URI), `version` (non-blank) and `definitions`, a non-empty array of entries with exactly `definition` (an `ArtifactRef`), `path` (the definition document inside the JAR: a relative path with `/` as separator, without `.` or `..` segments) and `definitionPlugin` (boolean: whether the check supplies a `DefinitionPlugin` for this definition).
- [ ] AC-3: Given a configured plug-in directory, when any OFE command that builds the check registry (`serve`, `assess`, `publish`, `conformance info`, `checks list`) or the runner starts, then every JAR in it must have a manifest that validates against the format of AC-1 and is at most 1 MiB; a JAR without a manifest, with an invalid or oversized one, or that is not a readable JAR fails startup with `PLUGIN_MANIFEST_INVALID` naming the JAR; the engine never starts with a partial plug-in set (as PROJ-6 EC-4).
- [ ] AC-4: Given a valid manifest, then each definition document is read from the JAR at its declared `path` and verified as today: a missing entry gives `DEFINITION_NOT_FOUND`, other bytes `DEFINITION_DIGEST_MISMATCH`, an invalid document `DEFINITION_INVALID`; for plug-in JARs the check's `openDefinition` is never used; `INVALID_CHECK`, `DUPLICATE_CHECK` and `checksDisable` apply to manifest entries exactly as they apply to checks today.

**No plug-in code in the OFE process**
- [ ] AC-5: Given a command that runs no checks in its own process (`ofe serve` with `checks.runner=remote`, `ofe publish` including `--artifacts`, `ofe conformance info`, and `ofe checks list` without `--verify`), then it registers plug-in checks from their manifests only: it creates no class loader for plug-in JARs and runs none of their code (static initialisers, constructors, `Check` methods, `DefinitionPlugin`s); it reads the JARs only as zip archives and extracts nothing to disk.
- [ ] AC-6: Given a canary plug-in in the test environment (PROJ-2) whose static initialiser, constructor, every `Check` method and its `DefinitionPlugin` each leave a marker that the test can observe together with the process it ran in, when `ofe serve` with the runner starts and runs a job with the canary's definition, then no marker comes from the OFE process, the markers of `execute` and of the `DefinitionPlugin` come from the runner, and the job ends with a report.

**Manifest consistency where classes are loaded**
- [ ] AC-7: Given the runner, `ofe assess`, `serve` with `checks.runner=local` or `ofe checks list --verify`, when plug-in classes are loaded, then each check's `id`, `version`, `definitions` and, per definition, whether it supplies a `DefinitionPlugin` equal its manifest entry, and every check of the JAR's service file has exactly one manifest entry and every manifest entry exactly one check; otherwise startup fails with `PLUGIN_MANIFEST_MISMATCH` naming the JAR and the check.
- [ ] AC-8: Given a JAR whose manifest does not match its classes, when `ofe serve` starts with the runner, then the runner refuses to start with `PLUGIN_MANIFEST_MISMATCH`, the OFE never becomes ready (`/readyz` 503) and no job runs.

**Registry digest**
- [ ] AC-9: Given plug-in JARs, then the registry digest (PROJ-6 AC-8) additionally covers the SHA-256 of each plug-in JAR file: two JARs with the same manifest but different bytes give different registry digests, so an OFE and a runner holding them do not match (`RUNNER_MISMATCH`); the digest stays identical across restarts and platforms for the same files; built-in and external checks are covered as before.

**DefinitionPlugins of plug-ins**
- [ ] AC-10: Given `serve` with the runner and a report body (built, not yet signed) with records whose definition belongs to a plug-in check with `definitionPlugin: true`, then the OFE sends exactly these records, together with the report's `subject`, `assessment` and evidence items (what off-core's `ReportContext` holds), to the runner in a `validate` message of runner protocol v3 (`https://open-fitness-framework.org/ofe/runner-protocol/v3`) as part of the same job (no other job is sent in between), and the runner answers in a `validated` message with "accepted" or a list of violation codes for each of them. v3 has exactly six message types: the four of v2 (PROJ-14 AC-4, PROJ-15 AC-14) plus `validate` (OFE to runner) and `validated` (runner to OFE).
- [ ] AC-11: Given the runner's answer, then a rejected record is replaced exactly as an in-process rejection today (PROJ-7: `CHECK_OUTPUT_INVALID` with the violation codes, its evidence files dropped, `report.plugin_rejected` logged); an answer that names a record the OFE did not send, misses one, or does not validate ends the connection, and the job fails with `RUNNER_FAILED` and no report.
- [ ] AC-12: Given the runner does not answer `validate` within the configured check timeout (`checkTimeout`) plus 30 seconds, then the job fails with `RUNNER_FAILED` and no report, and a late answer is ignored.
- [ ] AC-13: Given a plug-in `DefinitionPlugin` that throws, in the runner, in local mode or in the CLI, then only that record is replaced as `CHECK_OUTPUT_INVALID` with the code `DEFINITION_PLUGIN_FAILED` in place of violation codes, the log names the check and the exception class (never the message), all other records are kept and the report is issued.
- [ ] AC-14: Given the same order, data, checks and configuration, then the report's records are identical whether plug-in `DefinitionPlugin`s run in the runner, in local mode or in the CLI.
- [ ] AC-15: Given runner protocol v3, then an OFE and a runner that speak different protocol versions do not match (`RUNNER_MISMATCH`, as PROJ-14 AC-5); `validate` carries no key material, no tokens and no evidence file contents; every other message of v2 is unchanged.

**Inspection and warning**
- [ ] AC-16: Given `ofe checks list` (and `--json`), then it reads plug-in manifests and external check declarations only and runs no plug-in code; each plug-in check additionally shows the SHA-256 of its JAR; the registry digest shown equals the one `serve` and the runner compute for the same configuration.
- [ ] AC-17: Given `ofe checks list --verify`, then it additionally loads the plug-in classes and applies AC-7: exit 0 when everything matches, exit 2 with `PLUGIN_MANIFEST_MISMATCH` otherwise; its help text states that it runs plug-in code.
- [ ] AC-18: Given `ofe assess`, or `ofe serve` with `checks.runner=local`, with at least one plug-in JAR, then exactly one WARN log line `checks.plugins_in_process` at startup names each JAR with its SHA-256; there is no such line without plug-in JARs, and none for `serve` with the runner.

**Documentation and migration**
- [ ] AC-19: Given `docs/operations.md`, the README and the SPI package documentation, then they state the trust model exactly: with the runner, plug-in code runs only in the runner; in the CLI and with `checks.runner=local`, all plug-in code runs in the process that holds the signing key; installing a plug-in JAR is a trust decision. The statement that all checks run in the check runner is corrected, and the runner section describes protocol v3.
- [ ] AC-20: Given the SPI package documentation, then it describes the manifest (location, members, the consistency rule, the codes of AC-3, AC-4, AC-7 and AC-13) so that an author can build a plug-in from the Javadoc and `ofe plugin-manifest` alone; the CHANGELOG marks the manifest as a breaking change and lists the steps to migrate a plug-in built for 0.1.0.
- [ ] AC-21: Given the repository's own plug-in JARs (the Appendix A test plug-in and the test checks loaded from JARs in PROJ-6 and PROJ-14 tests), then they carry manifests, and `scripts/appendix-a-demo` and all end-to-end tests produce the same results as before.

## Edge Cases
- EC-1: A JAR is not a valid zip, or an entry claims a huge size (zip bomb) → `PLUGIN_MANIFEST_INVALID`; reading stops at the limits (manifest 1 MiB, definition documents at off-core's per-artifact limit); nothing is extracted to disk.
- EC-2: A manifest `path` that is absolute, uses `\`, contains `.` or `..` segments or names a directory entry → `PLUGIN_MANIFEST_INVALID`.
- EC-3: The manifest says `definitionPlugin: true` but the class supplies none (or the other way round) → `PLUGIN_MANIFEST_MISMATCH` wherever classes are loaded; with the runner, the runner reports it at its startup (AC-8).
- EC-4: Two JARs declare the same check id or the same definition → `DUPLICATE_CHECK`, detected from the manifests in every mode.
- EC-5: A check listed in `checksDisable` → its manifest entry is not registered and its `DefinitionPlugin` never runs; a listed id that matches no manifest entry or other check → `UNKNOWN_CHECK_IN_CONFIGURATION` (as today).
- EC-6: A JAR is replaced while OFE and runner are running → nothing changes until a restart; if only one side restarts, the JAR digests differ → `RUNNER_MISMATCH` until both run the same bytes.
- EC-7: A report has no records of plug-in definitions with `definitionPlugin: true` → no `validate` message is sent.
- EC-8: The runner dies or the connection drops during `validate` → `RUNNER_FAILED`, no report, the job directory is deleted (PROJ-14 AC-14).
- EC-9: A plug-in `DefinitionPlugin` hangs in the runner → the runner's answer comes too late → AC-12.
- EC-10: A multi-release JAR or a JAR containing other JARs → only the top-level entry `META-INF/ofe/plugin-manifest.json` counts; nested JARs are never read.
- EC-11: A JAR with a manifest but no service file → `PLUGIN_MANIFEST_MISMATCH` wherever classes are loaded (the manifest lists checks without classes).
- EC-12: A record's check is from a plug-in, but its manifest entry has `definitionPlugin: false` → the record is not sent to the runner; only off-core's generic record checks apply.

## Technical Requirements (optional)
- New codes `PLUGIN_MANIFEST_INVALID`, `PLUGIN_MANIFEST_MISMATCH` and `DEFINITION_PLUGIN_FAILED`, and the event `checks.plugins_in_process`, in the documented enums and in `docs/operations.md`; existing codes are reused where named.
- The OFE treats plug-in JARs as untrusted data: zip reading with size limits, no extraction, no class loading in `serve` with the runner.
- Method document v1 stays unchanged: a failing `DefinitionPlugin` is a rejection by the definition plug-in, which its `CHECK_OUTPUT_INVALID` rule already covers.
- Runner protocol v3 replaces v2; an OFE and a runner of different versions never work together.

## Open Questions
- [ ] _none_

## Product Decisions
- Motivation (2026-12-07): in `serve` with the runner, the OFE still loaded plug-in JARs to build its registry (static initialisers, constructors, `id`/`version`/`definitions`/`openDefinition`/`definitionPlugin`) and ran plug-in `DefinitionPlugin`s on every report, next to the signing key, tokens and network access. This contradicted the PRD success criterion and `docs/operations.md`. With third-party JARs (for example from a future marketplace), one malicious or compromised plug-in would get every installing issuer's signing key.
- Scope is the guarantee "no plug-in code in the OFE process when serving with the runner": manifest-based registration, plug-in `DefinitionPlugin`s in the runner, JAR bytes in the registry digest, corrected documentation. A fresh runner JVM per job, a JAR allowlist or signatures, implementation digests in reports and a KMS signer are separate later work (2026-12-07).
- The manifest lives inside the JAR at a fixed path, so the JAR is the single unit to ship, sign and pin, and its digest covers manifest and definitions; a declaration next to the JAR was rejected because it can drift from the JAR (2026-12-07).
- JARs without a manifest are refused in every mode, also in the CLI and local mode, so that a JAR behaves the same everywhere; a breaking change accepted while the OFE is 0.x and no third-party plug-ins are known (2026-12-07).
- The `Check` SPI stays unchanged, because embedders pass `Check` objects without any JAR. For plug-in JARs the manifest is authoritative and definition bytes come only from it; wherever classes are loaded they must match the manifest. A slimmer manifest-only SPI was rejected: it would break the engine API and force manifests onto built-in checks (2026-12-07).
- Plug-in `DefinitionPlugin`s run in the runner (protocol v3), keeping PROJ-6 AC-3's promise for third parties and the same records in every mode; the runner's answer is untrusted and can only reject records it was asked about. Allowing `DefinitionPlugin`s only for built-in checks was rejected because third-party definitions would lose their consistency rules (2026-12-07).
- `ofe checks list` reads manifests only, so operators can inspect a third-party JAR without running it; `--verify` loads the classes on purpose for authors (2026-12-07).
- `ofe assess` and `serve` with `checks.runner=local` warn once when plug-in JARs run next to the signing key; an opt-in flag was rejected because it would break existing scripts such as `appendix-a-demo` (2026-12-07).
- A throwing plug-in `DefinitionPlugin` replaces only its record in every mode (fail closed per record, like a crashing check in PROJ-6); failing the whole job was rejected because one buggy third-party plug-in would block every order that uses its definitions (2026-12-07).
- Revision after the `/to-factory` pre-check (2026-12-07): `ofe publish` (which holds the OFC token and network access) and `ofe conformance info` also build the registry but run no checks, so they read manifests only (AC-3, AC-5). The context sent to the runner is exactly off-core's `ReportContext` (subject, assessment, evidence items). Protocol v3 extends PROJ-14 AC-4's four message types with `validate` and `validated` (AC-10).
- The registry digest covers plug-in JAR bytes only; external check directories can hold whole interpreters and never run code in the OFE, so covering them waits for the allowlist feature (2026-12-07).
