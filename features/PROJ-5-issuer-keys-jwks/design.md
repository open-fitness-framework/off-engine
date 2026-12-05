# Design: PROJ-5 Issuer Configuration, Software Keys, JWKS Export and Rotation

**Spec:** [spec.md](spec.md)

## A) Components
```
off-engine-core (engine, knows neither HTTP nor CLI)
+-- OfeCode                     one documented list of all codes of our own (ISSUER_MISSING, KEY_FILE_PERMISSIONS, …)
+-- Problem / Checked           a problem = code + source + message; a result = value or the complete list of problems
+-- config
|   +-- ConfigLoader            merges file (YAML) → OFE_… variables → options; remembers the source of every value
|   +-- EffectiveConfig         every effective value with its source (what `config show` prints)
|   +-- IssuerConfig            the validated issuer identity: issuer, reportIdBase, operator, validFor, key paths
|   +-- ValidFor                an ISO 8601 duration (years … seconds), always positive
|   +-- ReportIds / UuidV7ReportIds   id generator: <reportIdBase><UUIDv7>, time-sorted, injectable
|   +-- ReportStamps            signing time from the injected clock → report id, issuedAt, validFrom, validUntil
+-- keys
    +-- KeyStore                façade: load, generate, importPem, rotate, exportJwks
    +-- SigningKey              the loaded current key: kid, public key, thumbprint, signer (never prints d)
    +-- KeyHistory / HistoryEntry   previous public keys with createdAt and retiredAt
    +-- Thumbprints             RFC 7638 thumbprint of a P-256 public key
    +-- internal: private JWK reader, history reader/writer, atomic file writer, permission check

off-engine-cli (picocli, only translates)
+-- ConfigOptions (mixin)       --config, --issuer, --report-id-base, --operator, --valid-for, --signing-key, --key-history
+-- ofe config show [--json]
+-- ofe keys generate | import | rotate | export-jwks | show   (each with --json)
+-- ofe serve                   now loads the same configuration; with a signing key it checks the key and its
                                test signature before the HTTP service starts
```

## B) Data Model
**Configuration** (six values): `issuer`, `reportIdBase`, `operator`, `validFor`, `signingKey`, `keyHistory`.
- In the YAML file under exactly these names (unknown names are refused), as `OFE_ISSUER`, `OFE_REPORT_ID_BASE`, `OFE_OPERATOR`, `OFE_VALID_FOR`, `OFE_SIGNING_KEY_FILE`, `OFE_KEY_HISTORY_FILE`, and as options. The file itself comes from `OFE_CONFIG` or `--config`.
- Every value remembers where it came from: `file <path>`, `environment OFE_…`, `option --…`, or `default (from issuer)`.
- Relative key paths in the YAML file are resolved against the folder of the file; from variables and options against the working directory.

**Signing key file** (secret, mounted): one private JWK with `kty`, `crv`, `x`, `y`, `d`, `kid`, `alg`. Written by `generate`/`import` with mode `0600`.

**Key history file** (public, not secret): a JSON object `{"keys": [ … ]}`; each entry has `kid`, `jwk` (only `kty`, `crv`, `x`, `y`), `createdAt` and `retiredAt` (RFC 3339, UTC). Written in canonical JSON (JCS) so that the same history always gives the same bytes.

**JWKS**: `{"keys": [ … ]}` with the current key and all history keys, each with `kty`, `crv`, `x`, `y`, `kid`, `alg` `ES256`, `use` `sig`, sorted by `kid`, written as canonical JSON (JCS).

Stored in: files only, given by the operator; nothing in memory beyond the loaded key.

## C) Technical Decisions
- **Crypto only through off-core and the JDK.** off-core's `SoftwareSigner` checks that `d` matches `x`/`y` and signs; the JDK verifies the test signature and generates new keys. No JOSE library at runtime.
- **We read the private JWK ourselves before off-core does,** so that every problem gets its own code (`UNSUPPORTED_ALGORITHM` for another `alg`, `INVALID_KEY` for another curve, `KID_ISSUER_MISMATCH`, a hint to `ofe keys import` when the file is a PEM key).
- **Collect, then refuse.** Configuration and key checks gather all problems (each with code and source) and report them at once; the CLI exits 2 and lists them on stderr.
- **Never overwrite, always atomic.** New files go to a temporary file in the same folder (mode `0600` from the start), are flushed to disk and then renamed. An existing target is refused. Only the history file is replaced, and only by the same rename, so the old content stays intact until the new one is complete.
- **The private part never leaves the key file.** No object keeps `d` as text; `toString` of every key type shows only `kid` and public coordinates; messages never quote file contents. A test runs every output path against a test key generated at test time and searches for its `d`.
- **UUIDv7 with a counter** (RFC 9562): within the same millisecond the counter increases, so ids sort by creation time even when 10,000 are made at once.
- **Durations:** ISO 8601 with years, months, weeks, days and a time part; years and months are added in UTC calendar terms. Zero, negative or malformed values give `INVALID_DURATION`.
- **Signing time to the second:** `issuedAt` = `validFrom` = the clock's time cut to whole seconds, because report timestamps are written to the second.
- **`serve` stays startable without keys** (as approved in the check): it checks issuer and key only when one of them is configured.

## D) Dependencies
- `tools.jackson.dataformat:jackson-dataformat-yaml` (Jackson 3, same generation as off-core) for the YAML configuration file, in `off-engine-core`
- `org.slf4j:slf4j-api` in `off-engine-core` for the warning when POSIX permissions cannot be checked (EC-3)

## E) Backend Needed?
No server logic beyond `serve` checking the key at startup. Everything else is local commands and the engine API.

## F) Operations
- **New dependencies → health check:** none (the `signing-key` health component comes with PROJ-3 and builds on `KeyStore`)
- **New state → `state`:** none new; the signing key file and the key history file are already listed in `docs/operations.md` section 3
- **New secrets (names only):** none new (the signing key file via `OFE_SIGNING_KEY_FILE` is already listed)
- **Feature flag:** none

## Decision Log
- **Config loader in `off-engine-core`** | **Alternative:** in the CLI | **Trade-off:** core gets a YAML dependency, but PROJ-7 and PROJ-13 use the same validated `IssuerConfig` without the CLI (2026-12-05)
- **History file as `{"keys": [...]}` in JCS** | **Alternative:** a plain array, pretty-printed | **Trade-off:** less readable for humans, but deterministic and open for later members (2026-12-05)
- **`export-jwks --out` refuses an existing file** | **Alternative:** overwrite the JWKS | **Trade-off:** the operator deletes or renames the old file first; consistent with "commands never overwrite files" (2026-12-05)
- **All `keys` commands need a configured issuer** | **Alternative:** derive the issuer from the current `kid` | **Trade-off:** one more setting, but a key of the wrong issuer can never slip into a rotation or a JWKS (2026-12-05)
- **`createdAt` of a retired key from the date in its `kid`** (start of that UTC day), else the modification time of the key file | **Alternative:** a separate metadata file | **Trade-off:** day precision only, but no extra state (2026-12-05)
- **Signing self-test failure has its own code `SIGNER_SELF_TEST_FAILED`** | **Alternative:** `INVALID_KEY` | **Trade-off:** one more code, but it separates a broken key from a broken crypto provider (2026-12-05)

## Implementation
- **Engine (`off-engine-core`):** `OfeCode`, `Problem` and `Checked` (base package); `config` with `ConfigLoader`, `EffectiveConfig`, `IssuerConfig`, `ValidFor`, `UuidV7Generator`, `ReportStamps`; `keys` with `KeyStore` (load, generate, importPem, rotate, exportJwks), `SigningKey`, `KeyHistory`, `HistoryEntry`, `Thumbprints`, `PublicJwks`; `keys.internal` with `AtomicFiles` and `KeyFilePermissions`.
- **CLI:** `ConfigOptions` mixin used by `serve`, `config show` and every `keys` command; problems are printed one per line on stderr as `ofe: CODE [source]: message` with exit code 2. `--json` prints canonical JSON (JCS).
- **Additions beyond the plan:**
  - `OUTPUT_EXISTS` (existing output file) and `INVALID_CONFIG` (unreadable or malformed YAML file, unknown setting) are codes of their own, because the spec names no code for these cases.
  - `rotate` takes `--current` and `--history` from the configuration (`signingKey`, `keyHistory`) when they are not given.
  - `rotate` also refuses a new key whose key material (not only its `kid`) is in the history, and a current key whose material is already in the history under another `kid` (`ROTATION_INVALID`).
  - `generate` and `import` avoid the `kid`s of the configured history if the history file exists (EC-1).
  - The key file permission check refuses any group or others permission bit (read, write, execute), not only read.
  - `config show` loads the configured key and history to show `kid`s and thumbprints; it still prints all values when something is invalid and then exits 2.
- **Deviations:** none from the spec.
