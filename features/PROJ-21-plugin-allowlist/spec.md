# PROJ-21: Plug-in Allowlist

**Status:** Planned
**Created:** 2026-12-08

## Dependencies
- PROJ-6 (plug-in directory, registry, "never start with a partial plug-in set")
- PROJ-14 (check runner and its permitted check settings, `RUNNER_CONFIG_NOT_ALLOWED`)
- PROJ-15 (log events and their documentation)
- PROJ-19 (SHA-256 of each plug-in JAR, manifest-only registration, `ofe checks list` and `--verify`, `checks.plugins_in_process`)

## User Stories
- As an operator I want to name the exact plug-in builds my OFE accepts so that a swapped, tampered or unvetted JAR in the plug-in directory never runs.
- As an operator I want to inspect a plug-in JAR and get the exact entry to approve without running its code, so that I approve deliberately.
- As an operator I want to approve the next version of a plug-in before I swap the JAR, so that updates need no coordinated change.
- As an operator running `ofe serve` without an allowlist I want to be reminded that any JAR in the directory is accepted, so that I can decide to close that gap.
- As a plug-in author I want to keep running my own freshly built JAR with the CLI without maintaining an allowlist, so that local development stays simple.

## Out of Scope
- Trusted signing keys or signatures for plug-in JARs, a marketplace and its signing process: later feature
- External check directories: neither an allowlist for them nor their digest in the registry digest (PROJ-25)
- Making the allowlist mandatory; it is opt-in in every mode
- Recording the allowlist or the plug-ins' digests in reports or publishing them to the OFC (PROJ-22)
- A fresh runner JVM per job (PROJ-20)
- Built-in checks: they are part of the OFE and never need an entry
- Digest algorithms other than SHA-256
- Reloading the allowlist or the plug-in directory while the OFE or the runner runs

## Acceptance Criteria

**Setting**
- [ ] AC-1: Given the configuration, then the list setting `pluginAllowlist` (configuration file), `OFE_PLUGIN_ALLOWLIST` (environment) and `--plugin-allow` (option, repeatable) works like the other list settings (as `checksDisable`), except for empty values (AC-2), and each entry is `sha-256:` followed by exactly 64 lowercase hexadecimal digits; any other entry stops startup with `INVALID_CONFIG` naming the entry; the same entry given twice counts once.
- [ ] AC-2: Given `pluginAllowlist` without entries, that is an empty or blank YAML value or an empty YAML list in the configuration file, an `OFE_PLUGIN_ALLOWLIST` environment variable that is set but empty or holds only separators, or `--plugin-allow` with an empty value, then startup stops with `INVALID_CONFIG`. Unlike the other list settings, which treat an empty value as not set, an empty allowlist is never read as "no allowlist".

**Without an allowlist**
- [ ] AC-3: Given no allowlist, then every command accepts every plug-in JAR exactly as before this feature.
- [ ] AC-4: Given no allowlist and a plug-in directory with at least one JAR, when `ofe serve` or `ofe runner` starts, then each logs exactly one WARN line `checks.allowlist_missing` naming the number of plug-in JARs; there is no such line with an allowlist, without plug-in JARs, or from the CLI commands.

**With an allowlist**
- [ ] AC-5: Given an allowlist, when a command that builds the check registry (`serve`, `assess`, `publish`, `conformance info`, `checks list --verify`) or the runner starts, then the SHA-256 of each JAR in the plug-in directory is computed over the file's bytes and compared with the allowlist before the JAR is opened as an archive; every JAR whose digest is not listed stops startup with `PLUGIN_NOT_ALLOWED`, naming each such file with its `sha-256:<hex>` (all of them, not only the first), and nothing of these JARs is read: no manifest, no definitions, no classes. The engine never starts with a partial plug-in set.
- [ ] AC-6: Given an allowlist that lists every JAR of the plug-in directory, then registration, the registry digest, `checks list` output apart from AC-9, and the records of every report are exactly the same as without the allowlist.
- [ ] AC-7: Given an allowlist, then the allowlist itself is neither part of the registry digest nor of the runner's `hello`; an OFE and a runner with different allowlists that both accept the same JARs match.
- [ ] AC-8: Given an allowlist entry that matches no JAR of the plug-in directory (or no plug-in directory is configured), then startup continues and one WARN line `checks.allowlist_unused` names every unused entry.

**Inspection**
- [ ] AC-9: Given `ofe checks list` (and `--json`), with or without an allowlist, then it never fails because of the allowlist and runs no plug-in code: for each plug-in JAR it shows the exact entry to approve (`sha-256:<hex>`) and a status `allowed`, `not allowed` or `no allowlist`; it reads the manifests of unlisted JARs too, so that they can be inspected before approval; it exits 0 as far as the allowlist is concerned.
- [ ] AC-10: Given `ofe checks list --verify` and an allowlist that does not list every JAR, then it exits 2 with `PLUGIN_NOT_ALLOWED` as in AC-5 and loads no plug-in classes at all.

**Runner and integrity**
- [ ] AC-11: Given `ofe runner`, then `pluginAllowlist` is a permitted check setting (never `RUNNER_CONFIG_NOT_ALLOWED`) and the runner enforces it exactly as the OFE does (AC-2, AC-4, AC-5, AC-8, AC-12).
- [ ] AC-12: Given a JAR that passed the allowlist, then the manifest, definition documents and classes that the OFE or the runner use come only from the bytes whose digest was checked: when the JAR file is replaced on disk by another build after startup, the running OFE and runner keep using the checked bytes (a test runs a job after the swap and gets the original check's result), and only a restart reads the new file, which is then checked against the allowlist again.

**Logging and documentation**
- [ ] AC-13: Given an allowlist, then the startup line `checks.loaded` additionally names the number of allowlist entries; without an allowlist the member is absent.
- [ ] AC-14: Given `docs/operations.md`, the README and the CHANGELOG, then they describe the setting, the codes and events of this feature, that the runner needs the same allowlist (or one that accepts the same JARs), how to obtain an entry (`ofe checks list`, or `sha256sum` of the JAR), and recommend an allowlist for `ofe serve` with third-party plug-ins; the CHANGELOG lists the feature under "Added" as a non-breaking change.

## Edge Cases
- EC-1: An entry in uppercase hex, with another algorithm (`sha-512:…`), with 63 or 65 digits, or without the `sha-256:` prefix → `INVALID_CONFIG` naming the entry (AC-1).
- EC-2: The same JAR bytes under two file names → both match the one entry; the two JARs then declare the same checks and stop startup with `DUPLICATE_CHECK` as today (PROJ-6).
- EC-3: An allowlist and an empty plug-in directory → nothing to check; every entry is reported by `checks.allowlist_unused`; startup continues.
- EC-4: A JAR in the plug-in directory is a symbolic link → the digest is computed over the bytes actually read through the link, and exactly those bytes are used (AC-12).
- EC-5: A JAR file cannot be read (permissions, I/O error) → its digest cannot be computed; startup stops as for an unreadable JAR today (`PLUGIN_MANIFEST_INVALID`), whether or not an allowlist is configured.
- EC-6: The allowlist is given in the configuration file and as an environment variable or option → the usual precedence of the configuration applies; lists from different sources are not merged.
- EC-7: The OFE accepts the JARs but the runner's allowlist refuses one → the runner does not start, the OFE never becomes ready (`/readyz` 503), and no job runs; the runner's log names the JAR.
- EC-8: A new plug-in version is approved first (entry added, unused warning), then the JAR is swapped and both OFE and runner restart → the new JAR is accepted; the old entry now appears in `checks.allowlist_unused` until it is removed.

## Technical Requirements (optional)
- New code `PLUGIN_NOT_ALLOWED` and the events `checks.allowlist_missing` and `checks.allowlist_unused` in the documented enums and in `docs/operations.md`; `INVALID_CONFIG` is reused for invalid entries.
- The digest is compared before any archive parsing, so an unlisted JAR is never parsed by the OFE or the runner (except by `ofe checks list` for inspection, AC-9).

## Open Questions
- [ ] _none_

## Product Decisions
- Digests now, signatures later (2026-12-08): a list of SHA-256 digests needs no key management, revocation or signature format, works offline and matches what PROJ-19 already computes; trusted signing keys follow as their own feature once a marketplace and its signing process exist.
- Opt-in in every mode (2026-12-08): the allowlist is enforced only when configured, so 0.2.0 breaks no existing deployment and plug-in authors keep using the CLI without it; `serve` and the runner warn once when plug-ins run without one. Making it mandatory for `serve` was considered and rejected by the product owner.
- External check directories are left out (2026-12-08): neither their allowlisting nor their digest in the registry digest is part of this feature.
- An unlisted JAR stops startup (2026-12-08), consistent with PROJ-6's "never start with a partial plug-in set"; skipping it with a warning was rejected because the registry would silently differ from the directory.
- The digest is compared before the JAR is opened (2026-12-08), so an unvetted JAR is never parsed; only `ofe checks list` reads unlisted manifests, because inspection before approval is its purpose and it runs no code.
- Unused entries only warn (2026-12-08), so operators can approve the next version before swapping the JAR; an error like `UNKNOWN_CHECK_IN_CONFIGURATION` was rejected because updates would then need the JAR and the list changed at once.
- The allowlist is not part of the registry digest or `hello` (2026-12-08): what must match between OFE and runner is the set of JARs that runs, not how it was approved.
- The checked bytes are the used bytes (2026-12-08): an allowlist that a JAR swapped after startup could bypass would be worthless, so manifest, definitions and classes come only from the checked bytes until the next restart.
- Revision after the `/to-factory` pre-check (2026-12-08): the configuration loader treats every empty list setting as not set; for the allowlist that would turn a mistaken empty value into "accept every JAR". AC-2 therefore names every empty form and makes it `INVALID_CONFIG` (fail closed), as an explicit exception to the other list settings.
