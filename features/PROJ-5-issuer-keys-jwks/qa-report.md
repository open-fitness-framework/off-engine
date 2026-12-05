# QA Report: PROJ-5 Issuer Configuration, Software Keys, JWKS Export and Rotation (#27)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-05 · **Commit:** `5a0722b` (code state; this report is committed on top)

## Result
**Production-ready:** Yes
- Acceptance criteria: 21 of 21 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: File → `OFE_…` → options precedence, tested with `config show --json` and `keys generate` (same loader for every command); `serve` reads the same configuration (manual run with `OFE_CONFIG` and relative key paths in the YAML file). `--config` and the other options are given after the command name (`ofe keys show --config …`).
- ✅ AC-2: Missing issuer → exit 2 `ISSUER_MISSING` for every `keys` command; `http://` issuer → `INVALID_URI`; nothing is written.
- ✅ AC-3: Default `<issuer>/reports/` (trailing slash not doubled); non-HTTPS → `INVALID_URI`, fragment → `FRAGMENT_NOT_ALLOWED`.
- ✅ AC-4: 10,000 ids `<reportIdBase><UUIDv7>`: unique, sorted, version 7, no fragment; also sorted within one millisecond, on counter overflow and when the clock goes back.
- ✅ AC-5: `operator` defaults to `issuer`; a relative value → `INVALID_URI`.
- ✅ AC-6: `validFrom` = `issuedAt` = clock time (whole seconds); `validUntil` only with `validFor` (years, months, weeks, days, time part); `P0D`, `PT0S`, `-P1D` and malformed values → `INVALID_DURATION`.
- ✅ AC-7: Four invalid values (environment and options) are reported at once, each with code and source.
- ✅ AC-8: `config show` and `--json` print every value with its source, for keys only paths, `kid` and thumbprint.
- ✅ AC-9: `ReportStamps` takes `Clock` and `ReportIdGenerator`; tests use a fixed clock and fixed ids. `KeyStore` takes `Clock` and `SecureRandom`.
- ✅ AC-10: Private JWK with `kty`, `crv`, `x`, `y`, `d`, `kid`, `alg` is read once at startup (`serve` logs `keys.loaded` before Javalin starts).
- ✅ AC-11: History `{"keys":[{kid, jwk, createdAt, retiredAt}]}`; not configured → no previous keys.
- ✅ AC-12: Each unsafe state gives its own code and names the file: `KEY_FILE_PERMISSIONS`, `INVALID_KEY` (other kty/crv, `d` not matching), `KID_ISSUER_MISMATCH` (key and history), `KID_IN_HISTORY`, `DUPLICATE_KID`, `PRIVATE_KEY_IN_HISTORY`, `INVALID_KEY_HISTORY`, `UNSUPPORTED_ALGORITHM`. `serve` exits 2 with these before the service starts.
- ✅ AC-13: Signer from off-core's `SoftwareSigner`; a test signature is verified with the JDK before `load` returns; a signature made with the loaded key verifies with the original public key.
- ✅ AC-14: `kid` `<issuer>#key-20261205-<4 hex>`, mode `0600`, output with `kid`, public JWK and thumbprint (equal to Nimbus' RFC 7638 thumbprint); existing `--out` → exit 2, file unchanged.
- ✅ AC-15: PKCS#8 P-256 import keeps the key material and gets a new `kid`; P-384, RSA, SEC 1, garbage → `INVALID_KEY`; existing `--out` → exit 2.
- ✅ AC-16: `rotate` creates or extends the history with `createdAt` (date in the `kid`, else file time) and `retiredAt`, prints old and new `kid` with thumbprints.
- ✅ AC-17: Same key (same file or same key material), other issuer, key already in the history → exit 2 `ROTATION_INVALID`, history bytes unchanged / not created.
- ✅ AC-18: JWKS with current and history keys, members `kty crv x y kid alg use`, sorted by `kid`, JCS bytes; two runs give identical bytes; Nimbus parses it.
- ✅ AC-19: `keys show` (text and `--json`) prints current `kid`, public JWK, thumbprint and the history `kid`s with thumbprints.
- ✅ AC-20: One test runs every command (success and error paths), `config show`, the JWKS, the history file, the `serve` log line and `toString` of the key objects against four test keys generated at test time and searches for each `d`: not found.
- ✅ AC-21: An interrupted write leaves no file and no temporary file at the target; an interrupted history update keeps the previous content (unit tests on the atomic writer).

## Edge Cases
- ✅ EC-1: A `kid` taken in the history gets a new suffix (test with given suffixes); two generate runs on one day differ.
- ✅ EC-2: Symbolic link to the key file is accepted; the permissions of the target are checked (test and manual run).
- ⚠️ EC-3: Implemented (no POSIX view → warning `keys.permissions.unchecked`, check skipped), but not testable on the Linux CI; not run on Windows.
- ✅ EC-4: Configured but missing history → `INVALID_KEY_HISTORY` (also `serve` exits 2, manual run).
- ✅ EC-5: Changed issuer with the old key → `KID_ISSUER_MISMATCH`.
- ✅ EC-6: `rotate` with a history path that does not exist → created with one entry.
- ✅ EC-7: PEM in the key file → `INVALID_KEY` with the hint to `ofe keys import`.

## Bugs
None found.

## Security
- No findings. Checked: no object keeps `d` as text (it lives only in off-core's `SoftwareSigner` and in a byte array that is zeroed after writing); error messages never quote file content (YAML parser messages are replaced by line/column); key files are written `0600` from the start (temporary file created with `0600`), never overwritten; existing symbolic links at an output path count as existing; the history accepts no private members; test keys are generated at test time, nothing key-like is committed.
- Note: the permission check refuses any group/other bit (stricter than "readable"), so a secret mount with mode `0644` or `0440` is refused; use `0400`/`0600`.

## Automated Tests
- Unit: off-engine-core 87 tests (line coverage 96 %, branch coverage 89 %), off-engine-cli 18 tests, off-engine-server 9 tests; `./mvnw -B verify` green (format, Error Prone + NullAway, javadoc, coverage gates).
- E2E: no change to the HTTP API; the existing E2E tests run in CI against the image.

## Screenshots
None: CLI and engine only, no visible UI.
