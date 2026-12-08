# Design: PROJ-21 Plug-in Allowlist

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- config
|   +-- ConfigKey.PLUGIN_ALLOWLIST    pluginAllowlist / OFE_PLUGIN_ALLOWLIST / --plugin-allow,
|   |                                 a list setting separated by commas
|   +-- ConfigLoader                  the one exception to "empty means not set": every empty
|                                     form of the allowlist is INVALID_CONFIG (fail closed, AC-2)
+-- registry
|   +-- PluginAllowlist               the validated entries (sha-256:<64 lowercase hex>, duplicates
|   |                                 count once), "is this digest listed?", the exact entry of a JAR
|   +-- CheckRegistry                 reads the allowlist from the configuration; enforces it when
|   |                                 building the registry, or only reports it (inspection for
|   |                                 `ofe checks list`); knows the unused entries
|   +-- internal/PluginDirectory      with an allowlist: first pass over every JAR = digest only;
|   |                                 any unlisted JAR → PLUGIN_NOT_ALLOWED for all of them, and
|   |                                 nothing of any JAR is parsed or loaded
|   +-- internal/JarSnapshots         with an allowlist: each JAR is streamed once into a private
|                                     copy (folder only the process user can open) while its
|                                     SHA-256 is computed; manifest, definitions and classes come
|                                     only from that copy (AC-12)
+-- events/OfeEvent                   checks.allowlist_missing, checks.allowlist_unused, and the
                                      optional member allowlistEntries of checks.loaded

off-engine-cli
+-- --plugin-allow (repeatable)       in the shared configuration options
+-- ofe checks list [--json]          new part "plug-in JARs": file, entry, status
|                                     (allowed / not allowed / no allowlist); never fails because
|                                     of the allowlist (inspection)
+-- ofe checks list --verify          enforces like every other registry-building command
+-- ofe serve / ofe runner            allowlist_missing warning; checks.loaded names the entries;
|                                     the runner permits pluginAllowlist as a check setting
+-- every registry-building command   one allowlist_unused warning for entries without a JAR
```

## B) Data Model
- **Allowlist entry:** text `sha-256:` + 64 lowercase hexadecimal digits, the SHA-256 of the JAR
  file's bytes. The same form `ofe checks list` shows and `sha256sum` prints (with the prefix).
- **Plug-in JAR status** in `ofe checks list`: `allowed`, `not allowed`, `no allowlist`.
- **Private snapshot:** a temporary folder per registry load (`ofe-plugins-…` in the system's
  temporary directory, permissions `0700`, files `0600`), deleted when the process ends. Only used
  when an allowlist is configured.
- Nothing is stored permanently; no new state.

## C) Technical Decisions
- **Digest first, then parse.** With an allowlist the engine reads each JAR once as a byte stream,
  computes the SHA-256 and compares it before anything opens the file as an archive. An unlisted
  JAR is never parsed. If any JAR is unlisted, the whole plug-in directory is refused before any
  JAR is parsed or loaded, so `--verify` loads no classes at all (AC-10).
- **The checked bytes are the used bytes (private copy).** Java's zip reader and class loader need a
  file. The bytes are therefore written to a private copy while they are hashed, and everything
  later (manifest, definition documents, classes, also classes loaded lazily during a job) comes
  from that copy. Swapping the original JAR after startup changes nothing until the next restart.
  The copy lives in the temporary directory (a tmpfs in the container setup); it costs about the
  JARs' size and disappears when the process ends.
- **Without an allowlist nothing changes** (AC-3): no copy, no digest pass, the files are read as
  before. Only `serve` and the runner add one warning when plug-in JARs exist.
- **The allowlist is not part of the registry digest or `hello`** (AC-7): the digest already covers
  each JAR's SHA-256; what is approved where is local policy.
- **Empty allowlist fails closed** (AC-2): the configuration loader normally drops empty values;
  for this one setting every empty form (empty/blank YAML value, empty YAML list, set but empty or
  separator-only environment variable, `--plugin-allow` with an empty value) is `INVALID_CONFIG`.
  An empty part between valid entries in the environment variable (`a,,b`) is dropped like for the
  other list settings; an empty `--plugin-allow` value is always refused.
- **An invalid entry is a configuration error in every command**, also in `ofe checks list`:
  "never fails because of the allowlist" (AC-9) concerns unlisted JARs, not a malformed setting.
- **Warnings are logged by the CLI**, as for `checks.plugins_in_process`; the engine only reports
  the facts (unused entries, number of entries).

## D) Dependencies
- No new packages.

## E) Backend Needed?
No new backend. The change lives in the engine's registry and configuration and in the CLI.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none (the private copies are temporary and per process)
- **New secrets (names only):** none
- **Feature flag:** none (opt-in setting; without it nothing changes)
- New code `PLUGIN_NOT_ALLOWED`, new events `checks.allowlist_missing` and
  `checks.allowlist_unused`, the optional member `allowlistEntries` of `checks.loaded`, and the
  setting are documented in `docs/operations.md`, the README and the CHANGELOG. The runner needs
  the same allowlist (or one that accepts the same JARs).

## Decision Log
- **Decision:** private copy on disk of the checked bytes | **Alternative:** keep the JAR in memory
  with an own zip reader and class loader | **Trade-off:** reuses the JDK's proven zip reader and
  class loader with unchanged behaviour; needs room in the temporary directory and a copy that is
  only removed on a normal exit (2026-12-08)
- **Decision:** the copy is only made with an allowlist | **Alternative:** always copy |
  **Trade-off:** keeps AC-3 ("exactly as before") literally; without an allowlist a swapped JAR is
  read as before (2026-12-08)
- **Decision:** one unlisted JAR stops the digest pass from going further for every JAR |
  **Alternative:** parse the listed JARs too and report their problems | **Trade-off:** no plug-in
  bytes are parsed or loaded when startup fails anyway; other problems show up after the allowlist
  is fixed (2026-12-08)
