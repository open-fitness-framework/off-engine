# Operations: off-engine

> Created by `/init` on 2026-12-05. Basis: the Software Factory operations conventions (`conventions/README.md` in the factory repo).
> **This project does not deploy the OFE.** It delivers a runnable JAR, an OCI image and Maven modules. The OFE runs as part of a combined OFE + OFC + OVA deployment (its own project, not yet set up), which owns environments, hosts, secrets, backups, the authentication gateway and monitoring. This project builds everything the *application* has to provide for that: the image, health endpoints, structured logs, metrics and the check runner. Every deviation is listed under "Deviations" with a reason.
> **Never put secret values here**, only their names.

## 1. Environments and placement

| Environment | Host | Domain | Port (127.0.0.1) | Trigger | Data |
|---|---|---|---|---|---|
| test | GitHub runner (CI only) | – | – | every PR (from PROJ-2) | synthetic test data and generated test keys (`deploy/compose.test.yml`, test fixtures) |
| staging | – (combined deployment project) | – | – | – | – |
| production | – (combined deployment project) | – | – | – | – |

The test environment runs two services from the same image: `ofe` (`ofe serve`, reachable at `http://localhost:8080`) and `runner` (`ofe runner`), sharing a job volume. Since PROJ-14 check execution runs in the runner (`checks.runner=remote`, the default of `serve`); since PROJ-19 that holds for all plug-in code: the `ofe` service registers plug-in JARs from their manifests only and never loads their classes (trust model in section 8).

**Runner service (PROJ-14).** The combined deployment runs it the same way as `deploy/compose.test.yml`:
- user `10002:10001` (`ofe-runner`, primary group `ofe`); `ofe serve` runs as `10001:10001` (`ofe`), the image's default. Both users exist in the image with fixed ids;
- `network_mode: none`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges`, a small tmpfs at `/tmp`, memory, CPU and process limits (test environment: 1 GiB, 1 CPU, 256 processes), `restart: unless-stopped`;
- no secrets and no secret mounts; only the check settings (plug-in and external-checks directories, `checksDisable`, `pluginAllowlist`, check configuration, artifact directories, check limits). Any other `OFE_…` setting makes `ofe runner` exit with `RUNNER_CONFIG_NOT_ALLOWED` (exit code 2);
- mounts: the job volume (read-write), the plug-in, external-checks and artifact directories and the check configuration file read-only, with the same content as in the `ofe` service. A different content gives a `hello` mismatch (`runner.mismatch` in the OFE's log, `/readyz` 503 until both match);
- the process limit of external checks (`OFE_EXTERNAL_CHECK_MAX_PROCESSES`, default 64) is the kernel's per-user limit and counts every thread of `ofe-runner`, the runner JVM's included; raise it for checks that start subprocesses;
- protocol: runner protocol v3 (`https://open-fitness-framework.org/ofe/runner-protocol/v3`, PROJ-19) over the socket, JSON lines, exactly six message types: `hello` (both ways, the OFE first: protocol version, registry digest and check-configuration digest; any difference is a `RUNNER_MISMATCH`), `ping` (liveness, answered with a `ping`), `run` and `result` (one job's check execution and its raw results, PROJ-14/PROJ-15), and `validate` and `validated`: before signing, within the same job, the OFE sends the records of plug-in checks whose manifest declares a `DefinitionPlugin` together with the report's subject, assessment and evidence items, and the runner answers "accepted" or the violation codes per record (`DEFINITION_PLUGIN_FAILED` when the plug-in throws). `validate` carries no key material, no tokens and no evidence file contents. A missing, late (check timeout plus grace) or forged answer fails the job with `RUNNER_FAILED`, without a report;
- at startup the runner loads the plug-in classes and compares them with their manifests; a difference stops it with `PLUGIN_MANIFEST_MISMATCH` (exit code 2), so `/readyz` stays 503 until the plug-in directory is fixed;
- plug-in allowlist (PROJ-21): give the runner the same `pluginAllowlist` / `OFE_PLUGIN_ALLOWLIST` as the `ofe` service (or one that accepts the same JARs). The allowlist is not part of the registry digest or `hello`, so different allowlists that accept the same JARs match; a runner whose allowlist refuses a JAR does not start (`PLUGIN_NOT_ALLOWED` in its log, naming the JAR), and the OFE stays not ready (`/readyz` 503) and runs no job;
- health check `ofe runner --probe` (exit 0 when the runner process is alive and has loaded its registry; it uses neither network nor the socket). The `ofe` service's container health check requests `/livez` (with the image's Python 3; the image has no curl).

**Job volume layout and permissions.** The volume root (`/var/lib/ofe/jobs`) belongs to `ofe:ofe` with mode `0710`; `run/` belongs to `ofe-runner:ofe` (`0750`) and holds the socket `run/runner.sock`, mode `0060` (only the group `ofe` may connect; the runner itself accepts only the job volume's owner as its peer). Every job directory `<jobId>/` belongs to `ofe` and is `0700` while downloading, `0750` while its checks run; the snapshot `in/` is read-only (`0555` directories, `0444` files), check outputs go to `out/<recordId>/` (`0770`). The OFE deletes every job directory at the end of the job and leftovers at startup (except `run/`). A fresh named volume takes these modes from the image; a host directory must be prepared the same way.

**Readiness.** `/readyz` answers `200` only while the OFE is connected to a runner whose `hello` matches. A job waits up to `runnerWait` (`OFE_RUNNER_WAIT`, `--runner-wait`, default `PT5M`) for a ready runner and then fails with `RUNNER_UNAVAILABLE`; a runner that dies or stops answering during a job fails it with `RUNNER_FAILED`, and the OFE reconnects when the orchestrator has restarted it. The runner takes one job at a time.

Since PROJ-13 the `ofe` service runs with recognizable test values: issuer `https://ofe.test.example/issuer` with a signing key generated at every container start (`ofe keys generate` into the tmpfs, so no key is committed), `publicBaseUrl` `https://ofe.test.example/`, a test gateway (`https://gateway.test.example`) whose JWKS URL cannot be reached, and `checks.runner=remote`. So `/livez`, `/readyz`, `/openapi.json` and `/.well-known/jwks.json` answer `200` and the job API answers `503 GATEWAY_JWKS_UNAVAILABLE`. The job API itself is tested end to end by `JobApiIT` (off-engine-e2e), which starts `ofe serve` from the runnable JAR with a gateway JWKS and gateway keys the test generates. The runner is tested with two processes of the runnable JAR (`RunnerProcessIT`) and, in the test environment, with an `ofe` and a `runner` container of the built image and a hostile test check (`ContainerRunnerE2EIT`, its own Compose project from `off-engine-e2e/src/test/resources/runner-e2e/compose.yml`).

`ci.yml` and `delivery.yml` skip changes that touch only `docs/**`, `features/**` or `*.md` files in the repository root (`paths-ignore`; a change with any other file runs everything). The required checks `verify-commits` and the gitleaks secret scan always run. Decided 2026-12-05 to keep spec and documentation PRs fast; safe because neither skipped workflow is a required check.

Server provisioning: none.

`staging` and `production` are not added to `.factory/delivery.json` in this project (no PROJ-4 or PROJ-5 here, see "Deviations").

## 2. Orchestration tier

- **Tier:** `compose` (required by the schema; only the CI test environment uses it).
- **Reason:** nothing is deployed from this project. The OFE ships as one image that runs as two services (`ofe serve`, `ofe runner`), which fits `compose` in the combined deployment as well.
- **Target tier later:** decided by the combined deployment project.

No environment runs on the factory server, so no capacity calculation is needed.

## 3. State, backup and restore

**State** (`state` in `.factory/delivery.json`): none in this project (`[]`, backup disabled), because nothing runs here. The application has the following state, which **the combined deployment must back up**:

| Type | Name (proposed) | Content | Backup |
|---|---|---|---|
| volume | `ofe-data` | data directory: issued reports (`reports/<sha256-hex>.jws`, the signed JWS of every succeeded job of the HTTP service, written once, PROJ-13), evidence (content-addressed, PROJ-8: `evidence/<sha256-hex>` with the exact bytes a report pins plus a `<sha256-hex>.json` sidecar with `mediaType` and `size`; written once, never overwritten or deleted by the OFE), publication records (PROJ-17, only with publishing configured: `publications/<sha256-hex>.json` with `reportDigest`, `jobId` and `succeededAt` per report still to be published to the OFC; written atomically before the job is shown as succeeded, deleted when the publication is `published` or `failed`, resumed when `serve` starts) | yes: evidence must stay retrievable at its `href` (`evidenceBaseUrl` + SHA-256 hex) as long as reports refer to it |
| secret mount (file) | `ofe-signing-key` | the current private signing key, one private JWK; its path is `OFE_SIGNING_KEY_FILE` (PROJ-5) | yes, in the deployment's secret store, which is the source of the mounted file; never as a plain volume backup |
| volume (file) | `ofe-keys` | key directory: the key history file with the previous **public** keys (`OFE_KEY_HISTORY_FILE`, PROJ-5); not secret | yes: losing the history drops earlier keys from the JWKS and breaks verification of earlier reports; a configured but missing history file stops the OFE from starting |
| volume | `ofe-jobs` | job directory: downloads and per-job check inputs and outputs, shared with the runner; also holds the runner's Unix socket. Size it for the download limits (default 10 GiB per file, 50 GiB per order, times the number of jobs running at once); an order whose announced sizes exceed the free space is rejected before downloading (PROJ-12) | no: temporary, deleted at the end of each job |
| directory (read-only) | `ofe-plugins` | optional plug-in directory with third-party check JARs (PROJ-6), each with its manifest `META-INF/ofe/plugin-manifest.json` (PROJ-19). With the runner, the `ofe` process reads only the manifests (and the definition documents they name) and never runs plug-in code; the CLI and `checks.runner=local` load the JARs, so they are trusted code there (section 8) | no: provided by the deployment from its own source (image or release artifacts), not written by the OFE |
| directory (read-only) | `ofe-external-checks` | optional external-checks directory (PROJ-11): one external check per subdirectory with a `check.json`, its `definitions/` and its program; `externalChecksDirectory` / `OFE_EXTERNAL_CHECKS_DIR`. The image ships the Python reference check at `/opt/ofe/checks/python-attribute-completeness`, not registered by default: point the directory to `/opt/ofe/checks` and list `https://open-fitness-framework.org/ofe/checks/attribute-completeness` in `checksDisable` / `OFE_CHECKS_DISABLE` to use it instead of the Java check. Each external check process gets a private directory below the job directory (working directory, `HOME`, `TMPDIR`), deleted after its statement | no: provided by the deployment from its own source; not written by the OFE |
| directory (read-only) | `ofe-artifacts` | optional artifact directories with the fitness profiles orders may name and the artifacts checks read through their context, such as the pinned schemas of schema conformity (PROJ-6 AC-24, PROJ-9), index (`artifacts.json`) or content-addressed (`sha-256/<hex>`); `artifactDirectories` / `OFE_ARTIFACT_DIRS` (PROJ-7); the runner (PROJ-14) mounts them read-only as well | no: provided by the deployment from its own source; profiles are checked by digest on every order |
| file (read-only) | `ofe-check-configuration` | optional check configuration `{"id": <uri>, "checks": {…}}`, pinned at startup and named in every report as `assessment.configuration`; `checkConfiguration` / `OFE_CHECK_CONFIGURATION_FILE` (PROJ-7) | yes, in the deployment's configuration source: reports name it by id and digest, so the exact bytes must stay available for as long as reports refer to it; a changed file is a new configuration (new digest, ideally a new id) |
| memory | – | job queue, running jobs and finished jobs (24 h, `OFE_JOB_RETENTION`), each with its owner (the token's `sub`) | no: lost on restart, clients resubmit; reports of succeeded jobs stay in `reports/` |
| memory | – | cached gateway JWKS (PROJ-3, PROJ-13) and a short cache of health results (2 s) | no: rebuilt after a restart |

- **Evidence publishing (PROJ-8):** evidence is off unless `evidenceBaseUrl` (`OFE_EVIDENCE_BASE_URL`) is set; it must be the HTTPS location where the files of `evidence/` (or the CLI's `--evidence-dir`) are published, ending with `/`. Size limits (`maxReportBytes` 1 MiB, `maxDetailsBytes` 64 KiB, `maxEvidenceFileBytes` 16 MiB, `maxEvidenceBytesPerReport` 256 MiB, environment `OFE_MAX_…`) bound how much one report can add to the data volume.
- **Retention:**
  - downloaded snapshots and job directories are deleted when the job ends (also on failure and timeout);
  - finished jobs stay retrievable for 24 h by default (`OFE_JOB_RETENTION`); their reports stay in `reports/`;
  - reports and evidence are kept until an operator deletes them.
- **Backup:** not applicable here (`backup.enabled: false`); the combined deployment backs up the state marked "yes" above.
- **Restore test:** not applicable here; owned by the combined deployment.
- **Restic repository:** not applicable here; owned by the combined deployment.
- **PITR:** not applicable (no database).
- **Offline copy of `RESTIC_PASSWORD`:** not applicable here; the combined deployment names it.
- **Staging data:** not applicable here.

## 4. Health

Endpoints (PROJ-3; described in `openapi.yaml`):
- `/livez`: 200 while the process serves requests; checks no component.
- `/readyz`: 200 when every critical component below is up, otherwise 503; the body is only `{"status":"ok"}` or `{"status":"unavailable"}`.
- `/health`: only with `Authorization: Bearer <health token>`, otherwise 401 without details. JSON with `status` (`up`, `degraded` when only non-critical components are down, `down` with HTTP 503 when a critical one is), `version` and `commit` (the image's `APP_VERSION` and `GIT_COMMIT`), `checksRunner` (`remote` or `local`) and `checks`: one entry per configured component with `status`, `critical` and `latencyMs` (up) or a short fixed `error` (down, e.g. `timeout`, `not connected`, `kid not in JWKS`).
- Every component counts as down with `error: "timeout"` after 3 s, so both endpoints answer within about 3 s. Results are reused for 2 s and concurrent requests share one running check, so `/readyz` polling and `/health` never multiply the checks.
- A component changing between up and down is logged (`health.down`, `health.up`) with its name and fixed error text.

**Health token.** Read once at startup from the file named by `HEALTH_TOKEN_FILE` (configuration file: `health.tokenFile`, option `--health-token-file`), surrounding whitespace removed, compared in constant time. The file follows the signing key's rules (PROJ-5): readable by group or others on POSIX → `serve` does not start (`KEY_FILE_PERMISSIONS`); symbolic links (secret mounts) are followed. A set `HEALTH_TOKEN` environment variable stops `serve` with `HEALTH_TOKEN_IN_ENVIRONMENT`. No file configured, or an empty file (warning at startup) → `/health` always answers 401 and the OFE still starts. A changed token needs a restart. In the test environment the token is the recognizable test value `test-health-token` from the Compose secret `deploy/test-health-token`, copied to the container's tmpfs with mode `0600` at start (a bind-mounted secret keeps the checkout's mode, which is readable by others).

| Component | Critical | What is checked |
|---|---|---|
| `signing-key` | yes | the configured signing key can be loaded and its `kid` is in the published JWKS |
| `storage` | yes | the data directory and the job directory are writable |
| `runner` | yes | only with `checks.runner=remote` (the default of `serve`): the OFE is connected to the runner over its Unix socket, its last `hello` (runner protocol, registry digest, check-configuration digest) matches the OFE's, and a `ping` sent for the check is answered (besides the background ping every 5 s) |
| `gateway-jwks` | no | only with a gateway configured: the cached copy of the gateway's JWKS is younger than 5 min (PROJ-13), or a refresh made for the check succeeds (at most one attempt per 10 s). Never critical, even without a cached copy: an unreachable gateway only blocks the job API, tokens keep working with a cached copy |
| `ofc` | no | only with publishing configured (PROJ-17): `GET <ofc>v1/publisher` with the current token answers `200` with `publisher: true`; otherwise down with `unreachable`, `timeout`, `token_rejected` (also for a missing, empty or unreadable token file) or `not_publisher`. Never critical: jobs still finish and publications are retried. The entry also carries `pending` (publications waiting or being retried), `failed` (publications failed since startup) and `artifacts`: the publication of the OFE's own artifact set at this start (PROJ-18), `status` `pending`, `published` or `failed`, on `failed` the `code` and, for `ARTIFACT_ID_COLLISION`, the colliding ids in `collisions`; it never changes the component's own status |

Components that are not configured are not listed in `/health`. `/readyz` fails only on `signing-key`, `storage` and `runner`. The runner has no network; the OFE learns its state over the Unix socket, and the runner container's own health check is `ofe runner --probe` (details in PROJ-14).

**Dependencies that are not health components**, each with the reason:

| Dependency | Why it is not checked |
|---|---|
| download targets (snapshot URLs, PROJ-12) | supplied per job by the client and different for every order; there is no fixed target to probe. A failed or blocked download fails only that job, with a clear error in the job status |
| plug-in directory (PROJ-6) | checked once at startup: a configured but missing directory stops the OFE, so a running OFE always has it |
| external-checks directory (PROJ-11) | checked once at startup like the plug-in directory: every declaration, its definitions and its program (and on Linux `setsid` and `prlimit`) must be valid and present, otherwise the OFE does not start; no check is run to test it |
| key history file (PROJ-5) | checked once at startup like the plug-in directory; the loaded keys are covered by `signing-key` |
| artifact directories and check configuration (PROJ-7) | read-only inputs checked once at startup: a missing directory, an invalid index or an invalid check configuration stops the OFE |
| Maven Central, GitHub Releases, GHCR | release-time targets of PROJ-16, not used by a running OFE |
| Infisical or another secret store | the OFE never talks to a secret store; it reads mounted files (PROJ-5) |

## 5. Observability and watchdog

- **Logs and host metrics:** not shipped from this project (no host). `ofe serve` and `ofe runner` write JSON lines to stdout so that Grafana Alloy in the combined deployment can collect them without changes (PROJ-15, see "Log lines" below).
- **App metrics (`/metrics`):** off by default; when on, served on a separate management port (PROJ-15, see "Metrics" below). `observability.metrics` in `.factory/delivery.json` stays `false` because nothing is deployed here.
- **Watchdog:** none in this project (`watchdog.provider: none`). Heartbeats, backup and restore-test checks belong to the combined deployment.
- **GitHub Actions probe:** off.
- **External HTTP check:** none.

Instead, for this project:
- **CI failures on `main`** notify the maintainers through GitHub.
- **Dependabot alerts and security updates** for Maven, GitHub Actions, Docker and uv; the image is scanned in CI (`image.scan`).
- **Security reports** through GitHub private vulnerability reporting (switched on by the human, section 11).

### Log lines (PROJ-15)

- **Where:** `ofe serve` and `ofe runner` write one JSON object per line to stdout. Every other command (and `ofe runner --probe`) writes readable text lines to stderr, or JSON lines with `--log-format json`; stdout stays for results.
- **Format:** `ts` (UTC, RFC 3339 with milliseconds), `level`, `event`, then the context fields, then the event's fields, all top-level members. Numbers and booleans are JSON numbers and booleans; lists are arrays of strings. Example: `{"ts":"2026-12-06T10:15:02.120Z","level":"INFO","event":"job.finished","requestId":"0b1c…","jobId":"7f9e…","client":"github|1001","status":"succeeded","durationMs":5120,"statements":3,"reportId":"https://…"}`.
- **Level:** `ERROR`, `WARN`, `INFO` (default) or `DEBUG`; lines below it are not written. `--log-level`, `OFE_LOG_LEVEL` or `log.level` in the configuration file. `http.request` is written only at `DEBUG`.
- **Context fields:** `requestId` on every line of a request and of the job it created, including the runner's lines for that job (`X-Request-Id` of the request if it has 1 to 128 characters of `[A-Za-z0-9._-]`, otherwise a new id; the response returns it in `X-Request-Id`); `jobId` on every line of a job (`job.*`, `download.*`, `check.*`, `report.issued`, the runner's lines).
- **Never logged:** record contents (parameters, values, details, limitations), evidence contents, a check's stdout, tokens, claims, key material, URL query strings and fragments, exception messages (only class names). The only exceptions are up to 64 KiB of an external check's stderr (`external_check.stderr`, PROJ-11) and the URL's scheme, host and path. `LogLeakIT` checks this with the runnable JAR.
- **Logging failures** (stdout closed) never stop the service or a job.

**Event catalogue.** Every line is one of these events, with exactly these fields; `?` marks a field that is left out when it has no value. `OfeEvent` in `off-engine-core` is the source; `EventCatalogueDocTest` keeps this table and the code equal.

| Event | Level | Fields | When |
|---|---|---|---|
| `service.started` | INFO | `service`, `version`, `host?`, `port?`, `gateway?`, `checksRunner?`, `metricsPort?` | `serve` or `runner` is up (`host`, `port`, `gateway`, `checksRunner`, `metricsPort` only for `serve`) |
| `service.stopping` | INFO | `service`, `queuedCancelled?`, `running?`, `graceSeconds?` | shutdown begins (`serve`: queued jobs cancelled, jobs still running, grace period) |
| `service.stopped` | INFO | `service` | shutdown done |
| `config.loaded` | INFO | `service`, `file`, `settings` | configuration read: whether a file was used and the names of the settings, never their values |
| `service.loopback_only` | INFO | `subject`, `host` | no gateway configured: the job API binds to loopback only |
| `jwks.external` | INFO | `issuer`, `jwksPath` | the issuer JWKS is served by someone else at the given path |
| `evidence.external` | INFO | – | evidence is served by someone else (`evidenceBaseUrl`) |
| `checks.local` | WARN | – | checks run inside the `serve` process (`checks.runner=local`, not for production) |
| `checks.plugins_in_process` | WARN | `jars` | plug-in JARs (each `<file> sha-256:<hex>`) are loaded into the process that holds the signing key (`ofe assess`, `checks.runner=local`) |
| `checks.allowlist_missing` | WARN | `jars` | `serve` or the runner accepts plug-in JARs without `pluginAllowlist`: the number of JARs in the plug-in directory, each accepted unchecked (PROJ-21) |
| `checks.allowlist_unused` | WARN | `entries` | entries of `pluginAllowlist` (`sha-256:<hex>`) that match no JAR of the plug-in directory; startup continues (PROJ-21) |
| `checks.remote` | INFO | `socket`, `runnerWaitSeconds` | checks run in the runner, reached through the socket |
| `checks.loaded` | INFO | `checks`, `registryDigest`, `checkConfigurationDigest`, `parallelism`, `timeoutSeconds`, `artifactDirectories`, `allowlistEntries?` | check registry loaded: check count, digests, parallelism, timeout; with `pluginAllowlist` the number of its entries (PROJ-21) |
| `assess.configured` | INFO | `checkConfiguration?`, `artifactDirectories` | check configuration and artifact directories of `serve` |
| `keys.loaded` | INFO | `kid`, `thumbprint`, `previousKeys` | signing key loaded: `kid`, thumbprint, number of previous keys (never key material) |
| `keys.permissions_unchecked` | WARN | `what`, `file` | file permissions could not be checked on this file system |
| `health.no_token` | INFO | – | no health token: `/health` answers 401 |
| `health.empty_token` | WARN | – | the health token file is empty: `/health` answers 401 |
| `health.token_loaded` | INFO | – | health token read (never its value) |
| `http.request` | DEBUG | `method`, `route`, `status`, `durationMs` | one HTTP request: method, route template (never a concrete id), status, duration |
| `request.error` | ERROR | `method`, `route`, `exception` | a request failed with an internal error (exception class names only) |
| `auth.rejected` | INFO | `reason`, `forwardedFor?` | a job request was refused (401, or 403 `ROLE_MISSING`): reason code and `X-Forwarded-For`, never the token or a claim |
| `gateway_jwks.fetched` | INFO | `keys`, `url` | gateway JWKS fetched (URL without query) |
| `gateway_jwks.fetch_failed` | WARN | `url`, `exception`, `keysAvailable` | gateway JWKS fetch failed; whether older keys are still available |
| `health.check_failed` | WARN | `component`, `exception` | a health component could not be checked |
| `health.up` | INFO | `component` | a health component changed to up |
| `health.down` | WARN | `component`, `error`, `critical` | a health component changed to down, with its fixed error text |
| `job.accepted` | INFO | `jobId`, `client`, `statements` | a job was queued |
| `job.started` | INFO | `jobId`, `client`, `queuedMs` | a worker took the job; time spent in the queue |
| `job.finished` | INFO | `jobId`, `client`, `status`, `durationMs`, `statements`, `reportId?`, `code?` | the job ended: status, run time from start to end (0 if it never started), statements, report id or problem code |
| `job.error` | ERROR | `jobId`, `client`, `exception` | internal error while running a job |
| `job.cancel_slow` | WARN | `jobId`, `client`, `waitSeconds` | a cancelled job's worker did not stop in time |
| `jobdir.leftovers_deleted` | INFO | `directories` | job directories left from an earlier run were deleted at startup |
| `jobdir.cleanup_failed` | WARN | `exception` | a job directory could not be deleted |
| `report.discard_failed` | WARN | `exception` | a report of a cancelled job could not be deleted |
| `assess.started` | INFO | `statements`, `profile?` | an assessment begins: statements, profile id |
| `assess.rejected` | INFO | `codes` | the assessment was refused before any check ran: problem codes |
| `download.started` | INFO | `file`, `url` | a download begins (URL: scheme, host and path only) |
| `download.retry` | INFO | `url`, `attempt`, `attempts`, `code` | a download is retried after a transient error |
| `download.finished` | INFO | `file`, `bytes`, `durationMs` | a download completed: bytes, duration |
| `download.failed` | WARN | `file`, `code`, `bytes`, `durationMs` | a download failed: problem code, bytes so far, duration |
| `download.pool_not_stopped` | WARN | – | the download threads did not stop in time |
| `check.missing` | INFO | `statement`, `definition` | no check is registered for a statement's definition |
| `check.timeout` | WARN | `statement`, `check`, `definition`, `timeoutSeconds` | a check ran into its timeout |
| `check.failed` | WARN | `statement`, `check`, `definition`, `cause` | a check failed without a result |
| `check.output_invalid` | WARN | `statement`, `check`, `definition`, `violations` | a check's output was invalid: violation codes |
| `check.finished` | INFO | `statement`, `check`, `result`, `replaced`, `durationMs?` | a statement was judged: check id, result, replacement code (`none`) and, when known, run time (in remote mode the runner's) |
| `evidence.limit_exceeded` | WARN | `record`, `violations` | a record's evidence exceeded a limit |
| `report.plugin_rejected` | WARN | `record`, `check`, `violations` | a plug-in's record was rejected by the report validation |
| `report.plugin_failed` | WARN | `record`, `check`, `exception` | a plug-in's `DefinitionPlugin` threw; the record is replaced (`DEFINITION_PLUGIN_FAILED`); class names only |
| `evidence.stored` | INFO | `files`, `reused` | evidence files stored: new and reused |
| `evidence.store_failed` | ERROR | `code`, `sha256` | an evidence file could not be stored |
| `evidence.corrupt` | ERROR | `sha256` | a stored evidence file does not match its digest |
| `report.too_large` | ERROR | `reportId`, `bytes`, `limit` | the report is larger than allowed |
| `report.invalid` | ERROR | `part`, `codes` | the report failed validation: part and codes |
| `report.self_verification_failed` | ERROR | `reportId` | the signed report did not verify with the OFE's own JWKS |
| `report.issued` | INFO | `reportId`, `records`, `evidenceFiles` | a report was signed: id, records, evidence files |
| `external_check.limits_unavailable` | WARN | – | `setsid`/`prlimit` missing: limits for external checks are not available |
| `external_check.output_too_large` | WARN | `check` | an external check wrote more than allowed to stdout |
| `external_check.cleanup_failed` | WARN | `exception` | an external check's process group could not be cleaned up |
| `external_check.stderr` | INFO | `check`, `bytes`, `loggedBytes`, `stderr` | stderr of an external check, at most 64 KiB, control characters escaped (PROJ-11) |
| `runner.connected` | INFO | `registryDigest` | the OFE is connected to a runner whose `hello` matches |
| `runner.lost` | WARN | `reason` | the runner connection was lost (`silent` or `disconnected`) |
| `runner.mismatch` | WARN | `peer`, `protocol`, `protocolMatches`, `registryMatches`, `checkConfigurationMatches` | the runner's `hello` differs (`RUNNER_MISMATCH`): which parts match |
| `runner.not_connected` | INFO | – | no runner connected (yet) |
| `runner.unavailable` | WARN | – | a job found no ready runner within `runnerWait` (`RUNNER_UNAVAILABLE`) |
| `runner.not_sent` | WARN | `exception` | a job could not be sent to the runner |
| `runner.job_sent` | INFO | `statements` | a job was sent to the runner |
| `runner.job_result` | INFO | `runTimesIgnored` | the runner's result arrived; number of run times ignored as implausible |
| `runner.validate_sent` | INFO | `records` | records were sent to the runner for its plug-in `DefinitionPlugin`s (`validate`, protocol v3) |
| `runner.validated` | INFO | `records`, `rejected` | the runner's `validated` answer arrived and was accepted |
| `runner.failed` | WARN | `reason` | the runner failed during a job (`RUNNER_FAILED`) |
| `runner.protocol_error` | WARN | `peer`, `reason` | a protocol message was invalid |
| `runner.result_ignored` | WARN | `resultJobId` | a result for another job was ignored |
| `runner.listening` | INFO | `clientUser` | the runner listens on its socket for the given user |
| `runner.client_refused` | WARN | `reason` | a client was refused (`other_user` or `busy`) |
| `runner.client_connected` | INFO | – | the OFE connected to the runner |
| `runner.client_disconnected` | INFO | `exception?` | the OFE disconnected from the runner |
| `runner.job_started` | INFO | `statements` | the runner started a job |
| `runner.job_finished` | INFO | `durationMs` | the runner finished a job |
| `runner.validate_finished` | INFO | `records`, `rejected`, `durationMs` | the runner judged the records of a `validate` and answered |
| `runner.job_dropped` | INFO | `reason` | the runner dropped a job (`client_gone` or `cancelled`) |
| `runner.job_error` | ERROR | `exception` | internal error in the runner while running a job |
| `runner.result_not_sent` | WARN | `exception` | the runner could not send a result |
| `runner.output_invalid` | WARN | `record`, `violations` | a check's output in the runner was invalid |
| `runner.share_failed` | WARN | `exception` | the runner could not open a check's output to the OFE's group |
| `publish.configured` | INFO | `ofc`, `retryForSeconds`, `parallelism`, `resumed` | publishing to the OFC is configured (`serve`): OFC URL as scheme, host and path, retry period, parallelism, pending records resumed at startup (PROJ-17) |
| `publish.finished` | INFO | `reportDigest`, `jobId?`, `evidenceStored`, `evidenceUnchanged`, `url`, `durationMs` | a report and its evidence were published: evidence files stored (`201`) and already there (`200`), the report's OFC URL, duration since the first attempt |
| `publish.retrying` | INFO | `reportDigest`, `jobId?`, `attempt`, `code`, `waitMs` | a publication failed transiently (no answer, `5xx`, `429`, `401`, unreadable token) and is repeated after the wait |
| `publish.failed` | WARN | `reportDigest`, `jobId?`, `code` | a publication ended without success: the OFC refused a part (its code), an input is missing or corrupt, or the retry period passed (last code) |
| `publish.equivocation` | WARN | `reportDigest`, `reportId` | the OFC holds another report of the same issuer and id with another payload; the report is published anyway |
| `publish.evidence_url_mismatch` | WARN | `evidenceUrl`, `ofcArtifacts` | `evidenceBaseUrl` is not `<ofc>artifacts/sha256/`: evidence links will not point at the OFC's copies; publishing goes on |
| `publish.record_failed` | WARN | `reportDigest`, `exception` | a publication record in `publications/` could not be read, written or deleted (`*` when no digest is known) |
| `artifacts.published` | INFO | `held`, `stored`, `durationMs` | the OFE's own artifact set is in the OFC (PROJ-18): artifacts the OFC already held with their digest, artifacts stored now, duration since the first attempt |
| `artifacts.retrying` | INFO | `attempt`, `code`, `waitMs` | publishing the artifact set failed transiently (no answer, `5xx`, `429`, `401`, unreadable token) and is repeated after the wait |
| `artifacts.collision` | WARN | `ids`, `message` | ids of the artifact set hold only other digests in the OFC; nothing of the set was sent. For the check configuration the message says that a changed configuration needs a new id |
| `artifacts.failed` | WARN | `code`, `violations?` | publishing the artifact set ended without success: `ARTIFACT_ID_COLLISION`, the OFC's code of a permanent refusal, or the last code when the retry period passed; `violations` lists the codes of the refusal's violations (e.g. a `422` for a definition), only the codes, never pointers or messages |
| `library.log` | DEBUG | `logger`, `exception?` | a line of a library (Jetty, Javalin, …) at its own level (Jetty and Javalin at `WARN` or above): only the logger name and exception class names, never the message |

### Metrics (PROJ-15)

- **Switch:** `metrics.enabled` (`OFE_METRICS_ENABLED`, `--metrics-enabled`, default `false`). Off, no port is opened.
- **Where:** `GET /metrics` in the Prometheus text format on the management port `metrics.port` (`OFE_METRICS_PORT`, `--metrics-port`, default `9464`), bound to the same address as the API; never on the API port. `/metrics` has no authentication: the combined deployment must not publish the management port beyond its monitoring network (Prometheus or Alloy scrape it inside). The port must differ from the API port; a port in use stops `ofe serve` with exit code 2 and a message naming the port.
- **Metrics:** `ofe_jobs_total` (`status`, `code`, `none` without a problem), `ofe_jobs_queued`, `ofe_jobs_running`, `ofe_job_duration_seconds` (`status`; from start to end, 0 for a job that never started), `ofe_checks_total` (`check`, `result`, `replaced`), `ofe_check_duration_seconds` (`check`; in remote mode the run time the runner reports, implausible values are not recorded), `ofe_downloads_total` and `ofe_download_bytes_total` (`result`: `ok` or the problem code), `ofe_reports_issued_total`, `ofe_runner_up` (always 0 with `checks.runner=local`), `ofe_auth_rejected_total`, `ofe_publications_total` (`result`: `published`, `failed`; PROJ-17), `ofe_publications_pending` (publications of `serve` waiting or being retried; always 0 without publishing), `ofe_publication_retries_total`, `ofe_build_info` (`version`, `commit`, `registry_digest`) and the standard JVM metrics (`jvm_…`, `process_…`).
- **Labels** come only from fixed sets (statuses, codes, results) or the check registry (check ids, escaped per the text format), never from subjects, job or report ids, URLs, host names or record values.
- **Counters follow the log:** the metrics change only through the events `job.finished`, `check.finished`, `download.finished`, `download.failed`, `report.issued`, `auth.rejected`, `publish.finished`, `publish.failed` and `publish.retrying` (the pending gauge reads the publication queue), so logs and metrics never disagree. `ofe_checks_total` and `ofe_check_duration_seconds` appear with the first statement judged.

## 6. Secrets

No Infisical project in this project: nothing runs here. The secrets below are the **names the application reads**; the combined deployment provides them.

| Name | Purpose |
|---|---|
| signing key file (path in `OFE_SIGNING_KEY_FILE`) | ES256 private key of the issuer identity as a private JWK, provided by the deployment as a mounted file (mode `0600`); the OFE never reads keys from environment variables (PROJ-5) |
| `HEALTH_TOKEN_FILE` | path of the file with the token for `/health` (the token itself is the secret; a `HEALTH_TOKEN` environment variable is refused, PROJ-3) |
| `OFE_OFC_TOKEN_FILE` | only with publishing (PROJ-17): path of the file with the OFE's bearer token for the OFC (a gateway token with the role `ofc:publish`), read before every attempt and every `ofc` health check so the deployment can rotate it; the file follows the signing key's rules (mode `0600`, symbolic links followed); a token in an environment variable (`OFE_OFC_PUBLISH_TOKEN`) is refused |

Configuration, not secret: configuration file (`OFE_CONFIG`), issuer identity (`OFE_ISSUER`, HTTPS URI), report id base (`OFE_REPORT_ID_BASE`), operator (`OFE_OPERATOR`), validity (`OFE_VALID_FOR`), key history file (`OFE_KEY_HISTORY_FILE`), gateway issuer, audience and JWKS URL, download controls (PROJ-12: allowlist `OFE_DOWNLOAD_ALLOWLIST`, extra CA file `OFE_DOWNLOAD_CA_FILE` with public CA certificates only, size limits `OFE_DOWNLOAD_MAX_FILE_BYTES` / `OFE_DOWNLOAD_MAX_ORDER_BYTES`, time limits `OFE_DOWNLOAD_CONNECT_TIMEOUT` / `OFE_DOWNLOAD_IDLE_TIMEOUT` / `OFE_DOWNLOAD_TOTAL_TIMEOUT`, `OFE_DOWNLOAD_PARALLELISM`), `checks.runner` (`OFE_CHECKS_RUNNER`, `remote` by default for `serve`, `local` runs checks inside the OFE process, PROJ-14), `runnerWait` (`OFE_RUNNER_WAIT`, default `PT5M`), HTTP service (PROJ-13: `OFE_BIND`, `OFE_GATEWAY_ISSUER` / `OFE_GATEWAY_AUDIENCE` / `OFE_GATEWAY_JWKS_URL` (all three or none), `OFE_GATEWAY_ROLE_CLAIM` default `roles`, `OFE_GATEWAY_ROLE_VALUE` default `ofe:submit`, `OFE_PUBLIC_BASE_URL`, `OFE_JOB_QUEUE_SIZE` default 100, `OFE_JOB_WORKERS` default 2, `OFE_JOBS_PER_SUBJECT` default 10, `OFE_JOB_RETENTION` default `PT24H`, `OFE_SHUTDOWN_GRACE_PERIOD` default `PT30S`), data, key, job and plug-in directories, external checks (PROJ-11: `OFE_EXTERNAL_CHECKS_DIR`, `OFE_CHECKS_DISABLE`, limits `OFE_EXTERNAL_CHECK_MAX_MEMORY_BYTES` default 2 GiB and `OFE_EXTERNAL_CHECK_MAX_PROCESSES` default 64; the file size limit of a check is `OFE_MAX_EVIDENCE_FILE_BYTES`). Logs and metrics (PROJ-15): `OFE_LOG_LEVEL` (default `INFO`), `OFE_METRICS_ENABLED` (default `false`), `OFE_METRICS_PORT` (default `9464`). Publishing to the OFC (PROJ-17, off unless `OFE_OFC_BASE_URL` is set): `OFE_OFC_BASE_URL` (HTTPS base URL of the OFC ending with `/`, e.g. `https://ofc.example.org/`; `ofc.baseUrl`, `--ofc`), `OFE_OFC_TOKEN_FILE` (above), `OFE_OFC_CA_FILE` (optional PEM file with extra public CA certificates for the OFC; `ofc.caFile`, `--ofc-ca-file`), `OFE_OFC_RETRY_FOR` (how long transient failures are retried, counted from the job's success; default `PT24H` for `serve`, `PT2M` for `ofe publish`; `ofc.retryFor`, `--retry-for`), `OFE_OFC_PARALLELISM` (publications of `serve` running at once, 1 to 64, default 2; `ofc.parallelism`, `--ofc-parallelism`). Set `OFE_EVIDENCE_BASE_URL` to `<OFE_OFC_BASE_URL>artifacts/sha256/` so evidence links point at the OFC's copies; otherwise `publish.evidence_url_mismatch` is logged. The check runner never gets these settings. External check processes never see the OFE's environment: they get exactly `PATH`, `LANG`, `TZ`, `HOME` and `TMPDIR`.

**Dependency on Infisical:** none in this project. The combined deployment decides how it provides the files and variables above.

Release secrets (PROJ-16) as **GitHub environment secrets** of the environment `release` (required reviewer: the maintainer, tags `v*` only), the same set as off-core:

| Name | Environment | Purpose |
|---|---|---|
| `MAVEN_CENTRAL_USERNAME` | `release` | the **username** of the Central Portal user token (central.sonatype.com → View Account → Generate User Token): the generated id, not the portal login |
| `MAVEN_CENTRAL_TOKEN` | `release` | the **password** of that user token only, without the username and the colon: `scripts/release/upload-bundle` joins the two as `username:password` itself, so the full token string here makes the portal answer `401 Invalid token` |
| `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` | `release` | signing the Maven artifacts with the OFF release signing subkey (offline primary key: see off-core `docs/operations.md`, section 3) |

They are referenced only in the job "Publish to Maven Central" of `.github/workflows/release.yml`, the only job bound to `release`; dry runs never see them. The image is pushed to GHCR with the workflow's `GITHUB_TOKEN`. Test keys and test tokens are generated at test time (in tests, or at container start in the test environment) and never committed: the secret scan in `factory-verify` and CI blocks private keys, JWS and tokens in the repository.

## 7. Feature flags

- **OpenFeature + flagd:** not set up (`flags.enabled: false`). Optional behaviour (HTTP service, runner mode, metrics, publishing) is configuration, not feature flags.
- **File:** not applicable (no `flags/flags.json`).

## 8. Additional requirements

| Requirement | Decision |
|---|---|
| Data protection (GDPR): snapshots may contain personal data | processed locally in a per-job directory, deleted at the end of the job; no record contents in logs or error messages; the OFE adds no personal data to evidence or record details on its own initiative; each check decides what evidence it emits (Section 13) |
| Untrusted data and third-party checks (Section 13) | when serving HTTP, check execution runs in the check runner (`network_mode: none`, no secrets, read-only root filesystem, time and resource limits): `execute` of Java plug-ins and every external check program. **Plug-in trust model (PROJ-19):** with the runner (`serve`, the default `checks.runner=remote`), plug-in code runs only in the runner: the `ofe` process registers each plug-in JAR from its manifest (`META-INF/ofe/plugin-manifest.json`, format `ofe plugin-manifest`) and the definition documents it names, never loads a plug-in class, and has the runner run the plug-ins' `DefinitionPlugin`s (`validate`, runner protocol v3). The registry digest includes the SHA-256 of every plug-in JAR. In the CLI (`ofe assess`, `ofe checks list --verify`) and with `checks.runner=local`, all plug-in code (static initialisers, constructors, `Check` methods, `DefinitionPlugin`s) runs in the process that holds the signing key; the OFE warns with `checks.plugins_in_process` naming each JAR and its SHA-256. Installing a plug-in JAR is a trust decision: install only JARs you would trust with the signing key wherever they run in-process, and check the SHA-256 shown by `ofe checks list`. **Plug-in allowlist (PROJ-21):** `pluginAllowlist` (file; `OFE_PLUGIN_ALLOWLIST`, comma-separated; `--plugin-allow`, repeatable) names the exact JAR builds that are accepted, each `sha-256:<64 lowercase hex>`; with it, every JAR whose SHA-256 is not listed stops startup with `PLUGIN_NOT_ALLOWED` before it is opened (runbook in section 10). We recommend an allowlist for `ofe serve` with third-party plug-ins. For third-party code prefer external checks, which the OFE registers from their declaration without running them. Parsers are hardened, and first-party checks are kept free of network APIs by build rules |
| Outgoing HTTPS to the OFC (PROJ-17, PROJ-18) | with publishing configured, the OFE (not the runner) needs outgoing HTTPS to `OFE_OFC_BASE_URL`: `GET v1/publisher`, `POST v1/artifacts`, `POST v1/reports`, `POST v1/definitions` and the public lookup `GET v1/artifacts?id=` (sent without the token). No proxy, no redirects followed, connect timeout 10 s, request timeout 2 min. Trust: the JDK's CAs plus `OFE_OFC_CA_FILE`. The token is sent only as `Authorization: Bearer` to that origin and never logged; OFC URLs appear in logs only as scheme, host and path |
| Downloads (Section 13 network controls) | HTTPS only, no URL credentials, private and loopback addresses blocked unless allowlisted, size and time limits, binding verified before any check runs |
| Signing key protection (Sections 6.1, 8.1) | private key only as a mounted file with mode `0600`, never in images, the repository, environment variables or any output; startup refuses unsafe key states (PROJ-5) |
| Authentication | no login in the OFE; gateway-signed JWT verified by the OFE; without a configured gateway the job API binds to loopback only; JWKS, OpenAPI, evidence and the health endpoints are public, `/health` details only with the health token (`HEALTH_TOKEN_FILE`) |
| Gateway contract (PROJ-13) | the gateway forwards `Authorization: Bearer <JWT>` signed with ES256 or RS256 by a key in its JWKS (`OFE_GATEWAY_JWKS_URL`, HTTPS; cached 5 min, an unknown `kid` refreshes it at most once per 30 s, at most 256 KiB). Header only `alg`, `kid`, `typ`; claims `iss` = `OFE_GATEWAY_ISSUER`, `aud` contains `OFE_GATEWAY_AUDIENCE`, `exp` required, `nbf` checked when present, **`sub` required and stable per user**: it owns the user's jobs, and another `sub` sees them as `404`. Submitting needs the role value in the role claim (an array of strings, or a space-separated string). Every failure is the same `401`; tokens are never logged. Until the JWKS has been fetched once, job endpoints answer `503` |
| HTTP limits (PROJ-13) | request headers 16 KiB (`431`), body 1 MiB (`413`), idle client 30 s, at most 200 open connections; no `Server` header, `X-Content-Type-Options: nosniff` everywhere, `Cache-Control: no-store` on job resources; graceful shutdown on `SIGTERM` (queued jobs cancelled, running jobs get `OFE_SHUTDOWN_GRACE_PERIOD`) |
| No secrets in logs and reports (Section 6.4) | no record contents, tokens, key material or URL query strings in logs, errors or exception messages; no URL credentials or expiring tokens in reports |
| Availability target, data location | none of our own; decided by the combined deployment |
| Retention | as in section 3 |

## 9. Deviations from the convention

| What | Instead of the convention | Reason | Date |
|---|---|---|---|
| Environments | only `test`; no staging or production | the OFE is deployed only as part of the combined OFE + OFC + OVA setup, which has its own project | 2026-12-05 |
| Platform specs | only PROJ-1 to PROJ-3; PROJ-4 (deploy staging), PROJ-5 (production), PROJ-6 (backup) and PROJ-7 (observability and watchdog) skipped | they belong to the environment, i.e. the combined deployment project; the application side of observability is the product feature PROJ-15 | 2026-12-05 |
| State and backup | `state: []`, backup disabled, although the application has state | nothing runs here; the state to back up is documented in section 3 for the deployment project | 2026-12-05 |
| Health check order | PROJ-3 after PROJ-13 and PROJ-14 | its critical components (signing key, storage, runner) only exist then; PROJ-2 brings the minimal endpoints CI needs | 2026-12-05 |
| Authentication | no login in the app; gateway-signed JWT | auth, OIDC and roles live in a shared gateway of the combined deployment | 2026-12-05 |
| Secrets | no Infisical project; secret names only, values provided by the combined deployment | nothing runs here; the OFE reads mounted files and environment variables and never talks to a secret store | 2026-12-05 |
| Observability and watchdog | `observability.enabled: false`, `watchdog.provider: none` | no host and no environment here; the application side (JSON logs, `/metrics`) is PROJ-15, collection and heartbeats belong to the combined deployment | 2026-12-05 |
| `/health` components | only configured components appear in `/health`, although `health.components` lists all five | `runner`, `gateway-jwks` and `ofc` exist only in some configurations; listing them as down when they are not used would be wrong. `ofc` is listed only with publishing configured (`OFE_OFC_BASE_URL`) | 2026-12-05 |
| Health token variable | the token is read from the file named by `HEALTH_TOKEN_FILE`; the convention's `HEALTH_TOKEN` variable is refused at startup (`HEALTH_TOKEN_IN_ENVIRONMENT`) | environment variables leak through `docker inspect`, `/proc` and child processes; the token is handled like the signing key (PROJ-5). The combined deployment provides the token as a secret file (mode `0600`) and sets `HEALTH_TOKEN_FILE`; the test environment uses a Compose secret with `test-health-token` (PROJ-3) | 2026-12-06 |

## 10. Runbooks

- **Release (PROJ-16):** one pull request, one tag, one approval. Workflow `.github/workflows/release.yml`, helpers in `scripts/release/` (adapted from off-core's release, PROJ-14 there). What is published: the parent POM and `off-engine-spi`, `-core`, `-checks`, `-server`, `-cli` on Maven Central (JAR, sources, javadoc, CycloneDX SBOM, `.asc`, `.md5`, `.sha1`; the cli also the runnable JAR, classifier `all`; `off-engine-e2e` and the test JARs are not published); `ofe-X.Y.Z.jar`, `python-attribute-completeness-X.Y.Z.tar.gz` and `SHA256SUMS` on the GitHub Release; the image `ghcr.io/open-fitness-framework/off-engine` with the tags `X.Y.Z` and `X.Y` (never `latest`) for `linux/amd64` and `linux/arm64`.
  1. **Prepare (pull request).** On a branch: move the entries of "Unreleased" in `CHANGELOG.md` into a new section `## [X.Y.Z]` (keep an empty "Unreleased" above it), then run `scripts/release/prepare X.Y.Z`. It fails if the section is missing; otherwise it adds today's date to the heading, sets `X.Y.Z` in all POMs (from `X.Y.Z-SNAPSHOT`), sets `project.build.outputTimestamp` to the release date and runs `scripts/release/check-version`. `scripts/release/set-version` alone only sets the version. Commit (`chore(PROJ-16): release X.Y.Z`), open a PR; its CI and the release dry run (it changes the POMs) must be green; merge it.
  2. **Tag on `main`.** `git switch main && git pull && git tag vX.Y.Z && git push origin vX.Y.Z`. Only `v<major>.<minor>.<patch>` on a commit reachable from `main` starts a release; any other tag, or a tag on another branch, fails in the first job ("Mode and tag") before anything is built. The same job fails if `X.Y.Z` is already on Maven Central (a tag pushed twice or moved, EC-2). The workflow never moves tags; a wrong tag is fixed by the next patch version.
  3. **Checks (automatic, before anything is signed or uploaded).** Tag version = version of every POM, no `-SNAPSHOT` anywhere (also off-core); `CHANGELOG.md` has the section; `./mvnw -B verify` on Java 21 and 25; every JAR has `META-INF/LICENSE` and `Implementation-Version` = `X.Y.Z`; `ofe version` and the OFE entry in a report's `tools` (Appendix A demo) show `X.Y.Z`; the reproducible-build check (every published JAR built twice, byte-identical). In parallel the job "Image" builds the image once for amd64 and arm64 from the tagged commit (`Dockerfile`, with SBOM and provenance) into a registry that exists only inside the job, starts the amd64 image with `deploy/compose.test.yml` (OFE and runner), checks the OCI labels, `ofe version` and `/health` for `X.Y.Z`, runs the E2E tests and the image scan (Trivy: a critical vulnerability with a fix stops the release; one without a fix is listed in the release notes, EC-3). Any failure names the reason in the job log and stops the run.
  4. **Approve.** The job "Publish to Maven Central" waits in the environment `release`. Approve it in the run (Review deployments → `release` → Approve) after checking that every job before is green and the version is right. Without approval nothing is signed with the release key, uploaded or pushed; if the environment's wait time runs out, the run ends and can be re-run ("Re-run failed jobs").
  5. **Publish to Maven Central (after approval).** The job imports the signing subkey from `GPG_PRIVATE_KEY` (a warning names the fingerprint if the secret contains the primary key: replace it with a subkey-only export), builds and signs all artifacts, assembles one Central Portal bundle, checks it with `scripts/release/check-bundle` (files, signatures, checksums, POM metadata, SBOMs = runtime dependencies, LICENSE, versions) and uploads exactly that bundle with publishing type "automatic". It waits for the portal: if validation fails, the job fails with the portal's messages and nothing is published (fix it, then release the next patch version).
  6. **Push the image.** The job "Push the tested image to GHCR" copies the image archive saved by the job "Image" to `ghcr.io/open-fitness-framework/off-engine:X.Y.Z` with unchanged digests (no rebuild), checks that the pushed digest is the tested one, adds the tag `X.Y` (moved to the newest patch of that minor version) and pushes a build provenance attestation for the image.
  7. **GitHub Release.** Build provenance attestations for every published JAR, `ofe-X.Y.Z.jar` and the Python tarball, then the GitHub Release `vX.Y.Z`: the `CHANGELOG.md` section as notes plus the image digests (index, amd64, arm64), the note that arm64 is built but not runtime-tested and the scan's critical findings without a fix; files `ofe-X.Y.Z.jar`, `python-attribute-completeness-X.Y.Z.tar.gz`, `SHA256SUMS`.
  8. **Next `-SNAPSHOT` (pull request).** The workflow opens a PR that sets all POMs to `X.Y.(Z+1)-SNAPSHOT` and adds an empty "Unreleased" section. GitHub does not start CI for PRs opened by a workflow: close and reopen the PR to run the required checks, then merge it.
  9. **Check.** The artifacts appear on `https://central.sonatype.com/namespace/org.open-fitness-framework` (search can lag for hours; `repo.maven.apache.org` is sooner), the image under the organization's packages. Verify one JAR and the image as described in the README ("Verifying a release"). After the first release: make the GHCR package `off-engine` public and link it to this repository.
- **Central Portal refuses the upload (`401 Invalid token`):** nothing is published and the version is still free. Correct `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_TOKEN` in the environment `release` (section 6: username and password of the user token, separately), then open the failed run, use "Re-run failed jobs" and approve again; it publishes from the same tag with the tested image, which is kept for 7 days.
- **Release failed after the Central upload (EC-1):** a Maven Central version cannot be published again. If the image push, the GitHub Release or the snapshot PR failed, open the failed run and use "Re-run failed jobs": it repeats only the failed jobs and the ones after them (push of the saved, tested image; GitHub Release; snapshot PR) for the same tag, not the Central upload. The saved image is kept for 7 days; after that, release the next patch version instead. If the GitHub Release exists already, the job stops rather than creating a second one.
- **Release dry run:** everything of a release except the approval, the upload and the push, with a GPG key generated for the run (never committed, never the release key) and without any secret of the environment `release`.
  - **In CI:** Actions → release → Run workflow, `dry-run` ticked, optional version (default: the POM version without `-SNAPSHOT`; with an explicit version a missing `CHANGELOG.md` section fails as in a release, without one it is a warning). It runs the checks on Java 21 and 25, the image build and tests (amd64 and arm64 built, amd64 tested), the signed bundle and its check. Pull requests that change `release.yml`, `scripts/release/`, the `Dockerfile`, `.dockerignore`, a `pom.xml` or `.mvn/` run it automatically. The checked bundle and the GitHub Release files are kept as the workflow artifact `release-<version>-dry-run` for 14 days; the job summary shows the bundle contents and a preview of the release notes.
  - **Locally:** `scripts/release/dry-run [--image] [X.Y.Z]` runs the same Maven steps in a temporary copy of the committed sources (the working tree is not changed) with the local Java, and leaves the bundle and the Python tarball in `target/release-dry-run/`. Needs `gpg` and `python3`; `--image` also builds the image for the local platform and runs `scripts/release/test-image` on it (needs Docker with Compose and buildx). The script tests: `python3 -m unittest discover -s scripts/release/tests -t scripts/release/tests`.
- **Signing subkey leaked or expired:** as for off-core (the same key, off-core `docs/operations.md`): revoke the subkey with the offline primary key, create a new signing subkey, publish the updated public key, and replace `GPG_PRIVATE_KEY` (subkey-only export) and `GPG_PASSPHRASE` in the environment `release` of this repository.
- **Bad release:** Maven Central artifacts cannot be deleted. Publish a fixed patch release and mark the bad version in its release notes; the `X.Y` image tag moves to the fix.
- **Plug-in allowlist (PROJ-21):** opt-in in every mode. Not set: every JAR in the plug-in directory is accepted as before; `ofe serve` and `ofe runner` log one `checks.allowlist_missing` when plug-in JARs exist. Set: at startup of every command that builds the check registry (`serve`, `runner`, `assess`, `publish`, `conformance info`, `checks list --verify`) the SHA-256 of each JAR's bytes is compared with the list **before the JAR is opened as an archive**; any unlisted JAR stops startup (exit code 2) with `PLUGIN_NOT_ALLOWED`, naming every such file with its `sha-256:<hex>`, and nothing of any JAR is parsed or loaded. Accepted JARs are copied once into a private temporary folder (`ofe-plugins-…` in the temporary directory, `0700`) while they are hashed, and the OFE and the runner use only that copy: a JAR replaced on disk after startup changes nothing until a restart, which checks it again. The copy needs room for the JARs in the temporary directory (the tmpfs at `/tmp` in the container setup) and is deleted when the process ends.
  - **Entry format:** `sha-256:` followed by exactly 64 lowercase hexadecimal digits; anything else, and every empty form (an empty or blank value or empty list in the file, a set but empty `OFE_PLUGIN_ALLOWLIST`, an empty `--plugin-allow`), stops startup with `INVALID_CONFIG`. An empty allowlist is never read as "no allowlist". The same entry twice counts once; the usual precedence (file → environment → option) applies, lists of different sources are not merged.
  - **Getting an entry:** `ofe checks list --plugin-dir <dir>` (or `--json`) reads the manifests of all JARs without running any plug-in code, also of unlisted ones, and shows each JAR with its entry and status (`allowed`, `not allowed`, `no allowlist`); it never fails because of the allowlist. Or compute it yourself: `sha256sum <file>.jar` and prefix the hex with `sha-256:`.
  - **Updating a plug-in:** add the new JAR's entry first (the OFE logs it in `checks.allowlist_unused` until the JAR is there), swap the JAR in the `ofe` service and the runner, restart both, then remove the old entry (it stays in `checks.allowlist_unused` until removed).
- **Key rotation:** `ofe keys rotate` creates a new `kid`, keeps the previous public key in the JWKS for verification; policy owners copy the new key into their trust policies after checking it out of band (the JWKS is not trust).
- **The OFE's own artifacts in the OFC (PROJ-18):** with an OFC configured, `serve` publishes its artifact set at **every start**, in the background: the manifest format (`schema`), the method document (`method`), the definitions the OFE ships (schema conformity 1.0, attribute completeness 1.0, via `POST v1/definitions`) and, when `checkConfiguration` is set, the check configuration (`configuration`), each with exactly the bytes reports pin. Profiles, schemas and codelists of the artifact directories and third-party definitions are never published; their authors publish them. Startup, `/readyz`, jobs and report publishing never wait for it; transient failures are retried until `OFE_OFC_RETRY_FOR` after startup; the state is the `artifacts` member of the `ofc` health entry. From the CLI: `ofe publish --artifacts --ofc <url> --token-file <file> [--config <file>]` (exit `0` published, `1` collision or refusal, `2` invalid input, `3` internal error, `4` OFC still unavailable).
- **Collision rule:** before anything is sent, every id is looked up in the OFC. An id held with the artifact's own digest is done, whoever published it; an id not held is published; an id held **only with other digests** is a collision, and then **nothing** of the set is sent (`artifacts.collision`, `ARTIFACT_ID_COLLISION` in `/health` with the ids). The OFE keeps no records of earlier publications, so a collision is resolved only in the OFC (`ofc ownership reassign`, by the OFC operator) or by a new id.
- **A changed check configuration needs a new id:** the check configuration is published under the `id` in its file. Changing the file but keeping the `id` makes it a collision at the next start (the OFC already holds the old bytes under that id), and nothing of the set is published. Give every changed configuration a new `id` (e.g. a version suffix); the old one stays in the OFC for the reports that pin it.
- **Deploy, rollback, restore, recovery on a new host, incident:** in the combined deployment project.

## 11. One-time steps (human)

- [x] GitHub Actions allowed, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [x] GitHub Packages (GHCR) not blocked for the repository or organization
- [x] Dependabot alerts and security updates on (Settings → Code security)
- [x] Private vulnerability reporting on (Settings → Code security)
- [x] For PROJ-16: GitHub environment `release` (required reviewer: you, tags `v*` only) with the release secrets of section 6
- [x] For PROJ-16: Settings → Actions → General → "Allow GitHub Actions to create and approve pull requests" (the snapshot PR after a release)
- [x] For PROJ-16, after the first release: the GHCR package `off-engine` is public and linked to the repository

## 12. Check by the factory

**Date:** 2026-12-05 · **Spec:** PROJ-1 (conventions check) · **Basis:** Software Factory operations conventions, `docs/briefing.md`, `docs/PRD.md`, `docs/stack.md`, the skeleton, the specs PROJ-2 to PROJ-6, `.factory/delivery.json`, `.factory/setup.json`, `.github/`.

**Result:** gaps found and closed in this document. No contradiction with tier `compose` or with "this project deploys nothing", so no decision was needed from the project owner. `.factory/delivery.json` is unchanged and valid against the schema of factory-pipelines v0.3.1 (`delivery-config` green). The repository contained only the skeleton (no application code beyond `OffEngineInfo`), so state, dependencies and secrets were derived from the briefing, the PRD, the stack and the specs. The secret scan (gitleaks) found no secrets in the history.

| Checked item | Finding | Action |
|---|---|---|
| State | data, key and job directories and the in-memory job store were listed; the key layout did not match PROJ-5 (private key file and public key history are separate files), and the plug-in directory (PROJ-6) and the in-memory caches (gateway JWKS, health results) were missing | section 3: key state split into signing key (secret mount) and key history (volume), plug-in directory and caches added, each with its backup decision; `state: []` stays, reason in section 9 |
| Dependencies | runner socket, gateway JWKS and OFC are health components; download targets had no entry | section 4: table of dependencies that are not health components, each with a reason (download targets, plug-in directory, key history, release targets, secret store) |
| Requirements | data protection, sandboxing and download controls were mapped; key protection, authentication and "no secrets in logs and reports" were not | section 8: three rows added |
| Tier | `compose` fits the CI test environment (two services from one image); nothing is deployed from this project | none |
| Secrets | `OFE_SIGNING_KEY` contradicted PROJ-5 (keys never in environment variables, mounted file only); committing marked test keys contradicted the secret scan | section 6: signing key as a mounted file (`OFE_SIGNING_KEY_FILE`), configuration variables of PROJ-5 named, test keys generated at test time and never committed; no Infisical (section 9) |
| Template sections | sections 3 (backup, restore test, restic repository), 6 (dependency on Infisical), 7 (file) and 10 (recovery on a new host) had no entry; observability, watchdog, secrets and the conditional `/health` components were not listed as deviations | entries marked as not applicable with a reason; three deviations added to section 9 |
| `delivery.json` ↔ this document | consistent: `health.components`, `state`, `backup`, `observability`, `watchdog` and `flags` match the decisions here. `$schema` points to the moving tag `v0`, the check `delivery-config` to `v0.3.1`; both resolve to the same schema today | none (`$schema` is only an editor hint; the check is the binding one) |
