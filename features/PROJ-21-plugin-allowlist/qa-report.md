# QA Report: PROJ-21 Plug-in Allowlist (#81)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-08 · **Branch:** `factory/81`

## Result
**Production-ready:** Yes
- Acceptance criteria: 14 of 14 passed (AC-14 by review of the documents)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `pluginAllowlist` (YAML list or one string), `OFE_PLUGIN_ALLOWLIST` (comma-separated) and repeatable `--plugin-allow` are read like `checksDisable`; entries other than `sha-256:` + 64 lowercase hex stop with `INVALID_CONFIG` naming the entry; duplicates count once (`ConfigLoaderTest`, `PluginAllowlistTest`, `ChecksCommandTest`).
- ✅ AC-2: empty/blank YAML value, empty YAML list, list of blanks, set-but-empty or separator-only environment variable and an empty `--plugin-allow` value all give `INVALID_CONFIG`; `checksDisable` still treats an empty value as not set (`ConfigLoaderTest`; manual run of the runnable JAR: exit 2).
- ✅ AC-3: without an allowlist nothing changes: no digest pass, no copy; all existing registry, CLI and E2E tests unchanged and green.
- ✅ AC-4: `serve` (unit) and `ofe runner` (unit and as a process in `PluginIsolationIT`) log exactly one `checks.allowlist_missing` with `jars`; none with an allowlist or without plug-in JARs.
- ✅ AC-5: unlisted JARs are all named with `sha-256:<hex>` (`PLUGIN_NOT_ALLOWED`); a JAR without manifest that is unlisted gives no `PLUGIN_MANIFEST_INVALID` (never parsed) and no class of any JAR is loaded (marker test); `serve`, `assess`, `conformance info`, `checks list --verify` and the runner exit 2.
- ✅ AC-6: with every JAR listed, registration, registry digest, plug-in JARs, definitions and `checks list --verify` output (apart from the status) are identical; `assess` gives the same PASSED record and tools.
- ✅ AC-7: registry digest identical with and without allowlist; E2E: an OFE without allowlist and a runner with one match (`/readyz` 200) and run a job.
- ✅ AC-8: unused entries (also with an empty or missing plug-in directory) are reported once in `checks.allowlist_unused`; startup continues.
- ✅ AC-9: `ofe checks list` (text and `--json`, `pluginJars` with `file`, `entry`, `status`) shows `allowed`, `not allowed`, `no allowlist`, reads unlisted manifests, runs no plug-in code and exits 0.
- ✅ AC-10: `checks list --verify` with an unlisted JAR exits 2 with `PLUGIN_NOT_ALLOWED` and loads no class (marker test).
- ✅ AC-11: `pluginAllowlist` is a permitted runner setting (no `RUNNER_CONFIG_NOT_ALLOWED`) and enforced (unit test and E2E process).
- ✅ AC-12: core test overwrites the JAR in place after startup with another build; a class first loaded by `execute` still gives the original result and the definition document the original bytes; a reload is refused. E2E: after the swap the runner (allowlist) runs a job that succeeds with the original plug-in.
- ✅ AC-13: `checks.loaded` carries `allowlistEntries` only with an allowlist (serve unit test, runner unit and E2E).
- ✅ AC-14: `docs/operations.md` (runner section, event catalogue, trust model, runbook with entry format, how to get an entry, update procedure, recommendation), README and CHANGELOG ("Added", non-breaking) updated; the event catalogue test passes.

## Edge Cases
- ✅ EC-1: uppercase hex, `sha-512:`, 63/65 digits, no prefix, `sha256:` → `INVALID_CONFIG` naming the entry.
- ✅ EC-2: same bytes under two names match one entry and stop with `DUPLICATE_CHECK`.
- ✅ EC-3: empty plug-in directory: every entry unused, startup continues.
- ✅ EC-4: a symbolic link is hashed over the bytes read through it; those bytes are used.
- ✅ EC-5: unreadable JAR → `PLUGIN_MANIFEST_INVALID` with and without allowlist (skipped automatically when the test runs as a user who can read everything).
- ✅ EC-6: environment wins over file; lists are not merged.
- ✅ EC-7: E2E: OFE accepts, the runner's allowlist refuses → runner exits 2 naming the JAR, `/readyz` 503, no job runs.
- ✅ EC-8: covered by the parts: unused new entry warns, JAR swap + restart checks again (reload with old entry refused / new entry accepted).

## Bugs
- none

## Security
- The digest is compared before any zip parsing; refused JARs' copies are deleted at once.
- Accepted JARs are used only from a private copy (`0700` folder, `0600` files) of exactly the hashed bytes, so a TOCTOU swap after hashing has no effect.
- An empty allowlist fails closed. Logs contain only digests, file names and counts.
- Note: the copies live in the temporary directory until the process ends; after a hard kill they stay until the tmpfs is cleared (documented).

## Automated Tests
- Unit: `PluginAllowlistTest`, `PluginAllowlistRegistryTest`, `ConfigLoaderTest` (+3), `ChecksCommandTest` (+4), `ServeCommandTest` (+4), `RunnerCommandTest` (+2), `AssessCommandTest` (+2), `EventCatalogueDocTest`.
- E2E: `PluginIsolationIT` (+2, OFE and runner as processes of the runnable JAR). `./mvnw -B verify` green.

## Screenshots
- none (no UI; CLI and log behaviour are covered by tests)
