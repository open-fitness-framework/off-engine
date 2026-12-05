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

The test environment runs two services from the same image: `ofe` (`ofe serve`, reachable at `http://localhost:8080`) and `runner` (`ofe runner`, `network_mode: none`), sharing a job volume.

Server provisioning: none.

## 2. Orchestration tier

- **Tier:** `compose` (required by the schema; only the CI test environment uses it).
- **Reason:** nothing is deployed from this project. The OFE ships as one image that runs as two services (`ofe serve`, `ofe runner`), which fits `compose` in the combined deployment as well.
- **Target tier later:** decided by the combined deployment project.

No environment runs on the factory server, so no capacity calculation is needed.

## 3. State, backup and restore

**State** (`state` in `.factory/delivery.json`): none in this project (`[]`, backup disabled), because nothing runs here. The application has the following state, which **the combined deployment must back up**:

| Type | Name (proposed) | Content | Backup |
|---|---|---|---|
| volume | `ofe-data` | issued reports, evidence (content-addressed) | yes: evidence must stay retrievable at its `href` as long as reports refer to it |
| volume or secret mount | `ofe-keys` | signing keys and the JWKS history (current and previous public keys with `kid`) | yes, encrypted: losing the history breaks verification of earlier reports |
| volume | `ofe-jobs` | downloads and per-job check inputs and outputs, shared with the runner | no: temporary, deleted at the end of each job |
| memory | – | job queue and finished jobs (24 h) | no: lost on restart, clients resubmit |

- **Retention:**
  - downloaded snapshots and job directories are deleted when the job ends (also on failure and timeout);
  - finished jobs stay retrievable for 24 h by default (configurable);
  - reports and evidence are kept until an operator deletes them.
- **PITR:** not applicable (no database).
- **Offline copy of `RESTIC_PASSWORD`:** not applicable here; the combined deployment names it.
- **Staging data:** not applicable here.

## 4. Health

Endpoints: `/livez`, `/readyz`, `/health` (only with `Authorization: Bearer $HEALTH_TOKEN`). Built by PROJ-3; PROJ-2 provides a minimal `/livez` and `/readyz` for CI.

| Component | Critical | What is checked |
|---|---|---|
| `signing-key` | yes | the configured signing key can be loaded and its `kid` is in the published JWKS |
| `storage` | yes | the data directory and the job directory are writable |
| `runner` | yes | only with `checks.runner=remote`: the runner answers on its Unix socket with matching versions of the check protocol and the registry |
| `gateway-jwks` | no | only with a gateway configured: the gateway's JWKS can be fetched, or a cached copy is younger than its max age |
| `ofc` | no | only with publishing configured: the OFC publish endpoint is reachable (jobs still finish, publishing is retried) |

Components that are not configured are not listed in `/health`. `/readyz` fails only on `signing-key`, `storage` and `runner`. The runner has no network; its liveness and readiness are answered over the Unix socket (details in PROJ-14).

## 5. Observability and watchdog

- **Logs and host metrics:** not shipped from this project (no host). The application writes JSON lines to stdout (`ts`, `level`, `event`, `jobId`, `client`), never record contents, tokens, key material or URL query strings, so that Grafana Alloy in the combined deployment can collect them without changes (PROJ-15).
- **App metrics (`/metrics`):** available behind a configuration switch (Prometheus format: jobs, queue length, check durations and failures, downloads), off by default (PROJ-15). `observability.metrics` in `.factory/delivery.json` stays `false` because nothing is deployed here.
- **Watchdog:** none in this project (`watchdog.provider: none`). Heartbeats, backup and restore-test checks belong to the combined deployment.
- **GitHub Actions probe:** off.
- **External HTTP check:** none.

Instead, for this project:
- **CI failures on `main`** notify the maintainers through GitHub.
- **Dependabot alerts and security updates** for Maven, GitHub Actions, Docker and uv; the image is scanned in CI (`image.scan`).
- **Security reports** through GitHub private vulnerability reporting (switched on by the human, section 11).

## 6. Secrets

No Infisical project in this project: nothing runs here. The secrets below are the **names the application reads**; the combined deployment provides them.

| Name | Purpose |
|---|---|
| `OFE_SIGNING_KEY` (or the key directory as a secret mount) | ES256 private key(s) of the issuer identity |
| `HEALTH_TOKEN` | access to `/health` |
| `OFE_OFC_PUBLISH_TOKEN` | only with publishing (PROJ-17): credential of the OFE at the gateway/OFC; may become OIDC client credentials |

Configuration, not secret: issuer identity (HTTPS URI), report id base, validity settings, gateway issuer, audience and JWKS URL, private-host allowlist for downloads, `checks.runner`, data, key and job directories.

Release secrets (PROJ-16) as **GitHub environment secrets** of the environment `release` (required reviewer: the maintainer, tags `v*` only), the same set as off-core:

| Name | Environment | Purpose |
|---|---|---|
| `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_TOKEN` | `release` | Central Portal user token |
| `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE` | `release` | signing the Maven artifacts with the OFF release signing subkey (offline primary key: see off-core `docs/operations.md`, section 3) |

The image is pushed to GHCR with the workflow's `GITHUB_TOKEN`. Test keys in fixtures are generated, committed only as clearly marked test keys, and never secrets.

## 7. Feature flags

- **OpenFeature + flagd:** not set up (`flags.enabled: false`). Optional behaviour (HTTP service, runner mode, metrics, publishing) is configuration, not feature flags.

## 8. Additional requirements

| Requirement | Decision |
|---|---|
| Data protection (GDPR): snapshots may contain personal data | processed locally in a per-job directory, deleted at the end of the job; no record contents in logs or error messages; the OFE adds no personal data to evidence or record details on its own initiative; each check decides what evidence it emits (Section 13) |
| Untrusted data and third-party checks (Section 13) | all checks run in the check runner (`network_mode: none`, no secrets, read-only root filesystem, time and resource limits) when serving HTTP; parsers hardened; first-party checks free of network APIs by build rules |
| Downloads (Section 13 network controls) | HTTPS only, no URL credentials, private and loopback addresses blocked unless allowlisted, size and time limits, binding verified before any check runs |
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

## 10. Runbooks

- **Release (PROJ-16):** tag `v*` → approval on the GitHub environment `release` → Maven Central bundle, runnable JAR on GitHub Releases, image on GHCR. Details come with PROJ-16.
- **Key rotation:** `ofe keys rotate` creates a new `kid`, keeps the previous public key in the JWKS for verification; policy owners copy the new key into their trust policies after checking it out of band (the JWKS is not trust).
- **Deploy, rollback, restore, incident:** in the combined deployment project.

## 11. One-time steps (human)

- [ ] GitHub Actions allowed, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [ ] GitHub Packages (GHCR) not blocked for the repository or organization
- [ ] Dependabot alerts and security updates on (Settings → Code security)
- [ ] Private vulnerability reporting on (Settings → Code security)
- [ ] For PROJ-16: GitHub environment `release` (required reviewer: you, tags `v*` only) with the release secrets of section 6
