# PROJ-5: Issuer Configuration, Software Keys, JWKS Export and Rotation

**Status:** Planned
**Created:** 2026-12-05

## Dependencies
- None among the product features (runs in parallel with PROJ-4 and PROJ-6). Uses off-core 0.1.0: `Signer`, `SoftwareSigner` (private JWK, PKCS#8), `P256PublicKey`, `PublicKeyJwk`, HTTPS URI checks.
- Used by PROJ-7 (signing reports, report ids, validity), PROJ-13 (serving the JWKS), PROJ-3 (health component `signing-key`).

## User Stories
- As an operator I want to create and configure one issuer identity with a signing key so that the OFE can sign reports in my organisation's name.
- As an operator I want to keep the private key in a secrets store and give it to the OFE as a mounted file so that the key never sits in images, repositories or environment variables.
- As an operator I want to rotate the signing key without breaking the verification of earlier reports so that keys can be replaced safely.
- As a trust policy owner I want the issuer's public keys as a JWKS with thumbprints so that I can copy them into my trust policy after checking them out of band.
- As a maintainer I want key handling that refuses unsafe states and never overwrites or leaks keys so that neither humans nor later code changes cause key accidents.

## Out of Scope
- Serving the JWKS over HTTP (PROJ-13); signing reports, report building and corrections (PROJ-7)
- Talking to a secrets store (Infisical, Vault, …) from the OFE; the deployment provides the key as a file
- Keys in environment variables
- KMS and HSM signers (later `Signer` implementations)
- Revoking keys or reports (extension E4); a command to remove keys from the history
- Algorithms other than ES256
- Trust decisions: the JWKS is published information, not trust

## Acceptance Criteria

**Configuration**
- [ ] AC-1: Given a YAML configuration file, environment variables (`OFE_CONFIG`, `OFE_ISSUER`, `OFE_REPORT_ID_BASE`, `OFE_OPERATOR`, `OFE_VALID_FOR`, `OFE_SIGNING_KEY_FILE`, `OFE_KEY_HISTORY_FILE`) and command-line options, when the configuration is loaded, then later sources win in the order file → environment → options, the same for every command and for `serve`.
- [ ] AC-2: Given `issuer` is missing or not an HTTPS URI, when a command that signs or exports keys starts, then it exits 2 with code `ISSUER_MISSING` or `INVALID_URI`; the engine never invents an issuer.
- [ ] AC-3: Given no `reportIdBase`, then it is `<issuer>/reports/`; given a `reportIdBase` that is not an HTTPS URI or contains a fragment, then startup fails with `INVALID_URI` / `FRAGMENT_NOT_ALLOWED`.
- [ ] AC-4: Given the id generator, then every report id is `<reportIdBase><UUIDv7>`, 10,000 generated ids are unique and sort by creation time, and none contains a fragment.
- [ ] AC-5: Given no `operator`, then it equals `issuer`; given an `operator`, then it must be an absolute URI (`INVALID_URI` otherwise).
- [ ] AC-6: Given `validFor` (ISO 8601 duration), then validity is `validFrom` = `issuedAt` = signing time and `validUntil` = `validFrom + validFor`; without `validFor` there is no `validUntil`; a duration of zero or less, or an invalid duration, fails startup with `INVALID_DURATION`.
- [ ] AC-7: Given several invalid values, then startup reports all of them at once, each with its code and the source (file, variable, option).
- [ ] AC-8: Given `ofe config show` (and `--json`), then it prints every effective value and its source; for keys it shows only paths, `kid` and thumbprint, never key material.
- [ ] AC-9: Given the clock and the id generator, then both are injectable, so that tests produce fixed times and ids.

**Key files and startup checks**
- [ ] AC-10: Given `signingKey`, then it is a file containing one private JWK with `kty` `EC`, `crv` `P-256`, `x`, `y`, `d`, `kid` and `alg` `ES256`; it is read once at startup.
- [ ] AC-11: Given `keyHistory`, then it is a JSON file with the previous public keys, each with `kid`, public JWK (`kty`, `crv`, `x`, `y`), `createdAt` and `retiredAt`; it is optional (absent means no previous keys).
- [ ] AC-12: Given any of these states, when the OFE starts (or a CLI command needs the key), then it refuses with a distinct code and names the file: key file readable by group or others on POSIX (`KEY_FILE_PERMISSIONS`); key not P-256 or `d` not matching `x`/`y` (`INVALID_KEY`); `kid` not starting with `<issuer>#` (`KID_ISSUER_MISMATCH`); current `kid` also in the history (`KID_IN_HISTORY`); duplicate `kid`s in the history (`DUPLICATE_KID`); history `kid` of another issuer (`KID_ISSUER_MISMATCH`); private members in the history (`PRIVATE_KEY_IN_HISTORY`); malformed history (`INVALID_KEY_HISTORY`); `alg` other than `ES256` (`UNSUPPORTED_ALGORITHM`).
- [ ] AC-13: Given a valid key, then a signer is built with off-core's `SoftwareSigner`, and a test signature is verified with the public key before the OFE reports itself ready.

**Commands**
- [ ] AC-14: Given `ofe keys generate --issuer <uri> --out <file>`, then it writes a new private JWK with `kid` `<issuer>#key-<yyyymmdd>-<4 random hex>` (UTC date) and file mode `0600` on POSIX, and prints `kid`, public JWK and RFC 7638 thumbprint; it exits 2 without writing if `--out` exists.
- [ ] AC-15: Given `ofe keys import --pem <file> --issuer <uri> --out <file>` with a PKCS#8 P-256 key, then it writes a private JWK with a new `kid` like AC-14; a key of another curve or type exits 2 with `INVALID_KEY`; an existing `--out` exits 2 without writing.
- [ ] AC-16: Given `ofe keys rotate --current <file> --new <file> --history <file>`, then it adds the current key's public part with `createdAt` and `retiredAt` to the history (creating the file if absent) and prints old and new `kid` with thumbprints; the new key is the one to configure next.
- [ ] AC-17: Given `rotate` with a new key equal to the current one, of another issuer, or already in the history, then it exits 2 with `ROTATION_INVALID` and changes nothing.
- [ ] AC-18: Given `ofe keys export-jwks [--out <file>]`, then it writes a JWKS with the current public key and every history key, each with `kty`, `crv`, `x`, `y`, `kid`, `alg` `ES256` and `use` `sig`, sorted by `kid`, as deterministic bytes; the same inputs always give the same bytes.
- [ ] AC-19: Given `ofe keys show`, then it prints the current `kid`, public JWK and thumbprint, and the history `kid`s with thumbprints.
- [ ] AC-20: Given any command, log line, error message, `config show` output, JWKS or `toString` of a key object, then it never contains a private member (`d`); a test runs every output path against a known test key and checks for its `d` value.
- [ ] AC-21: Given `generate`, `import`, `rotate` or `export-jwks` is interrupted while writing, then no half-written file is left at the target path (write to a temporary file, then rename), and the previous content of an updated history file is intact.

## Edge Cases
- EC-1: Two `generate` runs on the same day → different `kid`s through the random suffix; if a `kid` collides with the history, generate a new suffix.
- EC-2: The key file is a symbolic link (typical for secret mounts) → allowed; permissions are checked on the target file.
- EC-3: On Windows, POSIX permissions cannot be checked → the check is skipped with a warning in the log; all other checks apply.
- EC-4: The history file is configured but missing → startup fails (`INVALID_KEY_HISTORY`), because a lost history would silently drop earlier keys from the JWKS; not configured at all → no previous keys.
- EC-5: The issuer is changed in the configuration while the key's `kid` belongs to the old issuer → `KID_ISSUER_MISMATCH`; a new issuer needs a new key.
- EC-6: `rotate` is given a `--history` path that does not exist yet → created with one entry.
- EC-7: The configured key is a PKCS#8 PEM instead of a private JWK → `INVALID_KEY` with the hint to use `ofe keys import`.

## Technical Requirements (optional)
- Crypto only through off-core (`SoftwareSigner`, `P256PublicKey`) and the JDK; no JOSE library at runtime.
- All codes of our own in one documented enum.
- CLI behaviour (exit codes, `--json`, stderr) follows `docs/design-system.md`.

## Open Questions
- [ ] _none_

## Product Decisions
- One configured HTTPS issuer per deployment; `kid` = `<issuer>#key-<yyyymmdd>-<4 hex>`; the JWKS is served at the issuer URI (alias `/.well-known/jwks.json`, PROJ-13) (2026-12-05).
- The OFE never talks to a secrets store and never reads keys from environment variables; it reads a mounted file. The deployment (e.g. with Infisical) provides the file, which keeps the OFE vendor-neutral and the key out of `docker inspect` and child processes (2026-12-05).
- The current private key (secret) and the public key history (not secret) are separate files; the JWKS is built from both, so the history does not depend on a secret backup (2026-12-05).
- Private keys are stored as private JWKs carrying their `kid`, so key and `kid` cannot drift apart; PKCS#8 only through `import` (2026-12-05).
- Key handling is deliberately strict: startup refuses unsafe states, commands never overwrite files, writes are atomic, the private part never appears in any output, ES256 only (2026-12-05).
- Report ids are `<reportIdBase><UUIDv7>`; `validFrom` = `issuedAt`; `validUntil` only through an explicit `validFor` (2026-12-05).
- Configuration from a YAML file, `OFE_…` environment variables and options, in that order of precedence, the same for every command (2026-12-05).
- No command to remove keys from the history in v1: removing a key does not revoke anything (that is E4) (2026-12-05).
