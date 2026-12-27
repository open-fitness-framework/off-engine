# QA Report: PROJ-28 CA File for the Gateway JWKS Fetch (#130)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-27 · **Commit:** `74336e5`

## Result
**Production-ready:** Yes
- Acceptance criteria: 10 of 10 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 open (1 found and fixed, see B-1)

"Manual" below means `ofe serve` from the runnable JAR against local HTTPS servers whose CAs and certificates were made with `openssl` for the test.

## Acceptance Criteria
- ✅ AC-1: file, environment and option with the usual precedence; a relative path in the YAML file is resolved against its folder (`ConfigLoaderTest`); `ofe serve --help` lists `--gateway-ca-file` (`ServeCommandTest`, manual)
- ✅ AC-2: no value or a blank one gives no extra certificates, and the client is built as before (`ServiceSettingsTest`)
- ✅ AC-3: `gateway_jwks.fetched`, a job with a valid token is accepted and succeeds, `gateway-jwks` is `up` (`GatewayCaServiceTest`; `JobApiIT` with the JAR as a process; manual)
- ✅ AC-4: without the file and with another CA only: the service starts, `gateway_jwks.fetch_failed`, `503 GATEWAY_JWKS_UNAVAILABLE`, `/readyz` 200 (`GatewayCaServiceTest`, manual)
- ✅ AC-5: the trusted CAs contain every CA of the JDK and every certificate of the file (`GatewayCaFileTest`); a file with two CAs works (manual). No connection to a public host was made
- ✅ AC-6: a certificate for another host name fails as in AC-4 (`GatewayCaFileTest`, manual)
- ✅ AC-7: the gateway's CA is refused for downloads and for the OFC; the CA of downloads and the OFC is refused for the gateway (`GatewayCaServiceTest`)
- ✅ AC-8: a redirect is not followed, the target gets no request, the fetch fails (`GatewayCaFileTest`, manual)
- ✅ AC-9: missing, not a regular file, unreadable, over 1 MiB, not PEM (text, broken, cut off, DER), empty, with private key material: `INVALID_CONFIG` with source and reason, never the content (`GatewayCaFileTest`); exit 2, reported together with a wrong `jobWorkers` or a missing `publicBaseUrl` (`ServeCommandTest`, manual)
- ✅ AC-10: `docs/operations.md` sections 6 and 8 and `CHANGELOG.md` (read)

## Edge Cases
- ✅ EC-1: ignored without a gateway, a missing file is no problem (`ServiceSettingsTest`)
- ✅ EC-2: checked also with a plain HTTP JWKS URL (`ServiceSettingsTest`)
- ✅ EC-3: the file is replaced after the start, the service keeps working (`GatewayCaServiceTest`)
- ✅ EC-4: the gateway moves to an untrusted CA: the cached keys stay, the health check fails (`GatewayCaFileTest`)
- ✅ EC-5: a CA the JDK already trusts causes no error (`GatewayCaFileTest`)

## Measured Limits
- ✅ AC-9: a file of exactly 1,048,576 bytes is accepted, one byte more is refused (generated in `GatewayCaFileTest`)

## Bugs
- **B-1 (Medium, fixed):** `ofe serve --help` was refused as an unknown option (exit 2), already before this feature · Steps: run `ofe serve --help` · Expected (AC-1): the options are listed · Fixed: `serve` has the standard help options of the other commands

## Security
- No findings. Certificate and host name checks stay on; the extra CAs reach only the JWKS client, not the process-wide TLS defaults; messages never repeat the file's content or a parser message.
- By design (AC-10): whoever controls a CA in the file can stand in for the gateway.

## Automated Tests
- Unit and integration: 1337 green, none skipped (SPI 5, Engine 957, First checks 75, HTTP adapter 130, CLI 170), coverage gates met
- E2E module: 46 green (JAR as processes); the tests that need `BASE_URL` run in CI only
- After B-1 was fixed, `ServeCommandTest` and `OfeTest` ran again; the full build on the final commit is in the pull request under "Checks"

## Screenshots
None: no user interface.
