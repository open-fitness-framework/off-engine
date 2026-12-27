package org.openfitnessframework.off.engine.config;

/**
 * The settings of the configuration (issuer, keys, checks, artifacts, evidence) with their names in
 * each source.
 */
public enum ConfigKey {
  /** The issuer identity, an HTTPS URI. */
  ISSUER("issuer", "OFE_ISSUER", "--issuer", false),
  /** The base of report ids; default {@code <issuer>/reports/}. */
  REPORT_ID_BASE("reportIdBase", "OFE_REPORT_ID_BASE", "--report-id-base", false),
  /** The operator of the engine, an absolute URI; default the issuer. */
  OPERATOR("operator", "OFE_OPERATOR", "--operator", false),
  /** The validity of reports, an ISO 8601 duration; none by default. */
  VALID_FOR("validFor", "OFE_VALID_FOR", "--valid-for", false),
  /** The file with the current private signing key (a private JWK). */
  SIGNING_KEY("signingKey", "OFE_SIGNING_KEY_FILE", "--signing-key", true),
  /** The file with the history of previous public keys. */
  KEY_HISTORY("keyHistory", "OFE_KEY_HISTORY_FILE", "--key-history", true),
  /** The directory with third-party check JARs (PROJ-6); none by default. */
  PLUGIN_DIRECTORY("pluginDirectory", "OFE_PLUGIN_DIR", "--plugin-dir", true),
  /**
   * The directory with external checks (PROJ-11): one check per subdirectory with a {@code
   * check.json}; none by default.
   */
  EXTERNAL_CHECKS_DIRECTORY(
      "externalChecksDirectory", "OFE_EXTERNAL_CHECKS_DIR", "--external-checks-dir", true),
  /**
   * The ids of checks that are not registered (PROJ-11, {@code checks.disable}); none by default.
   * Several ids are separated by {@code ,}; in the YAML file a list or one string.
   */
  CHECKS_DISABLE("checksDisable", "OFE_CHECKS_DISABLE", "--checks-disable", false),
  /**
   * The SHA-256 digests of the plug-in JARs that are accepted (PROJ-21), each {@code sha-256:<64
   * lowercase hex>}; not set means every JAR is accepted. Several entries are separated by {@code
   * ,}; in the YAML file a list or one string. Unlike the other list settings an empty value is
   * refused ({@link #emptyIsInvalid()}).
   */
  PLUGIN_ALLOWLIST("pluginAllowlist", "OFE_PLUGIN_ALLOWLIST", "--plugin-allow", false),
  /** The address space limit of an external check process on Linux in bytes; default 2 GiB. */
  EXTERNAL_CHECK_MAX_MEMORY_BYTES(
      "externalCheckMaxMemoryBytes",
      "OFE_EXTERNAL_CHECK_MAX_MEMORY_BYTES",
      "--external-check-max-memory-bytes",
      false),
  /** The number of processes an external check may start on Linux; default 64. */
  EXTERNAL_CHECK_MAX_PROCESSES(
      "externalCheckMaxProcesses",
      "OFE_EXTERNAL_CHECK_MAX_PROCESSES",
      "--external-check-max-processes",
      false),
  /** The largest number of checks running at the same time; default the number of CPU cores. */
  CHECK_PARALLELISM("checkParallelism", "OFE_CHECK_PARALLELISM", "--check-parallelism", false),
  /** The deadline of one check, an ISO 8601 duration; default 10 minutes. */
  CHECK_TIMEOUT("checkTimeout", "OFE_CHECK_TIMEOUT", "--check-timeout", false),
  /** The largest heap of a check worker of {@code ofe runner} in bytes (PROJ-20); default 1 GiB. */
  CHECK_WORKER_MAX_HEAP(
      "checkWorkerMaxHeap", "OFE_CHECK_WORKER_MAX_HEAP", "--check-worker-max-heap", false),
  /**
   * The local directories profiles are resolved from (PROJ-7), index or content-addressed; none by
   * default. Several directories are separated by the platform path separator ({@code :} on Unix);
   * in the YAML file a list or one string.
   */
  ARTIFACT_DIRECTORIES("artifactDirectories", "OFE_ARTIFACT_DIRS", "--artifact-dir", true),
  /** The check configuration file of the instance (PROJ-7); none by default. */
  CHECK_CONFIGURATION(
      "checkConfiguration", "OFE_CHECK_CONFIGURATION_FILE", "--check-configuration", true),
  /**
   * The base URL of published evidence files (PROJ-8): HTTPS, without user info, query or fragment,
   * ending with {@code /}. Not set means evidence is off.
   */
  EVIDENCE_BASE_URL("evidenceBaseUrl", "OFE_EVIDENCE_BASE_URL", "--evidence-base-url", false),
  /** The largest signed report (the JWS) in bytes; default 1 MiB. */
  MAX_REPORT_BYTES("maxReportBytes", "OFE_MAX_REPORT_BYTES", "--max-report-bytes", false),
  /** The largest {@code details} of one record (JCS bytes); default 64 KiB. */
  MAX_DETAILS_BYTES("maxDetailsBytes", "OFE_MAX_DETAILS_BYTES", "--max-details-bytes", false),
  /** The largest evidence file in bytes; default 16 MiB. */
  MAX_EVIDENCE_FILE_BYTES(
      "maxEvidenceFileBytes", "OFE_MAX_EVIDENCE_FILE_BYTES", "--max-evidence-file-bytes", false),
  /** The largest total of distinct evidence files of one report in bytes; default 256 MiB. */
  MAX_EVIDENCE_BYTES_PER_REPORT(
      "maxEvidenceBytesPerReport",
      "OFE_MAX_EVIDENCE_BYTES_PER_REPORT",
      "--max-evidence-bytes-per-report",
      false),
  /**
   * The destinations downloads may reach despite the blocked ranges (PROJ-12): host names, {@code
   * host:port} and CIDR ranges; empty by default. Several entries are separated by {@code ,}; in
   * the YAML file a list or one string.
   */
  DOWNLOAD_ALLOWLIST("downloadAllowlist", "OFE_DOWNLOAD_ALLOWLIST", "--download-allow", false),
  /** A PEM file with extra CA certificates trusted for downloads (PROJ-12); none by default. */
  DOWNLOAD_CA_FILE("downloadCaFile", "OFE_DOWNLOAD_CA_FILE", "--download-ca", true),
  /** The largest decoded size of one downloaded file in bytes; default 10 GiB. */
  DOWNLOAD_MAX_FILE_BYTES(
      "downloadMaxFileBytes", "OFE_DOWNLOAD_MAX_FILE_BYTES", "--download-max-file-bytes", false),
  /** The largest decoded size of all downloads of one order in bytes; default 50 GiB. */
  DOWNLOAD_MAX_ORDER_BYTES(
      "downloadMaxOrderBytes", "OFE_DOWNLOAD_MAX_ORDER_BYTES", "--download-max-order-bytes", false),
  /** The connect timeout of downloads, an ISO 8601 duration; default 10 seconds. */
  DOWNLOAD_CONNECT_TIMEOUT(
      "downloadConnectTimeout",
      "OFE_DOWNLOAD_CONNECT_TIMEOUT",
      "--download-connect-timeout",
      false),
  /** The longest time without data during a download, an ISO 8601 duration; default 60 s. */
  DOWNLOAD_IDLE_TIMEOUT(
      "downloadIdleTimeout", "OFE_DOWNLOAD_IDLE_TIMEOUT", "--download-idle-timeout", false),
  /** The time limit of all downloads of one order, an ISO 8601 duration; default 1 hour. */
  DOWNLOAD_TOTAL_TIMEOUT(
      "downloadTotalTimeout", "OFE_DOWNLOAD_TOTAL_TIMEOUT", "--download-total-timeout", false),
  /** The largest number of files of one order downloading at the same time; default 4. */
  DOWNLOAD_PARALLELISM(
      "downloadParallelism", "OFE_DOWNLOAD_PARALLELISM", "--download-parallelism", false),
  /**
   * The address the HTTP service binds to (PROJ-13); default {@code 0.0.0.0} with a gateway, {@code
   * 127.0.0.1} without one (then only loopback addresses are accepted).
   */
  BIND("bind", "OFE_BIND", "--bind", false),
  /** The issuer ({@code iss}) of the gateway's tokens (PROJ-13); none means no gateway. */
  GATEWAY_ISSUER("gatewayIssuer", "OFE_GATEWAY_ISSUER", "--gateway-issuer", false),
  /** The audience ({@code aud}) the gateway's tokens must name for the OFE (PROJ-13). */
  GATEWAY_AUDIENCE("gatewayAudience", "OFE_GATEWAY_AUDIENCE", "--gateway-audience", false),
  /** The URL of the gateway's JWKS (PROJ-13): HTTPS, plain HTTP only for a loopback host. */
  GATEWAY_JWKS_URL("gatewayJwksUrl", "OFE_GATEWAY_JWKS_URL", "--gateway-jwks-url", false),
  /**
   * A PEM file with extra CA certificates trusted for the gateway's JWKS (PROJ-28); none by
   * default.
   */
  GATEWAY_CA_FILE("gatewayCaFile", "OFE_GATEWAY_CA_FILE", "--gateway-ca-file", true),
  /** The token claim that must contain the submit role (PROJ-13); default {@code roles}. */
  GATEWAY_ROLE_CLAIM("gatewayRoleClaim", "OFE_GATEWAY_ROLE_CLAIM", "--gateway-role-claim", false),
  /** The value of the role claim that allows submitting jobs; default {@code ofe:submit}. */
  GATEWAY_ROLE_VALUE("gatewayRoleValue", "OFE_GATEWAY_ROLE_VALUE", "--gateway-role-value", false),
  /**
   * The external base URL of the HTTP service (PROJ-13), ending with {@code /}; HTTPS and required
   * with a gateway. Every {@code Location} header and link is built from it.
   */
  PUBLIC_BASE_URL("publicBaseUrl", "OFE_PUBLIC_BASE_URL", "--public-base-url", false),
  /**
   * Where the HTTP service runs checks ({@code checks.runner}): {@code remote} (the check runner,
   * PROJ-14; the default) or {@code local} (in the service process, explicit opt-in).
   */
  CHECKS_RUNNER("checksRunner", "OFE_CHECKS_RUNNER", "--checks-runner", false),
  /**
   * How long a job of the HTTP service waits for a ready check runner, an ISO 8601 duration
   * (PROJ-14); default 5 minutes. A job that waited longer fails with {@code RUNNER_UNAVAILABLE}.
   */
  RUNNER_WAIT("runnerWait", "OFE_RUNNER_WAIT", "--runner-wait", false),
  /** The largest number of queued jobs of the HTTP service (PROJ-13); default 100. */
  JOB_QUEUE_SIZE("jobQueueSize", "OFE_JOB_QUEUE_SIZE", "--job-queue-size", false),
  /** The number of jobs the HTTP service runs at the same time (PROJ-13); default 2. */
  JOB_WORKERS("jobWorkers", "OFE_JOB_WORKERS", "--job-workers", false),
  /** The largest number of queued or running jobs of one subject (PROJ-13); default 10. */
  JOBS_PER_SUBJECT("jobsPerSubject", "OFE_JOBS_PER_SUBJECT", "--jobs-per-subject", false),
  /** How long finished jobs are kept, an ISO 8601 duration (PROJ-13); default 24 hours. */
  JOB_RETENTION("jobRetention", "OFE_JOB_RETENTION", "--job-retention", false),
  /**
   * How long running jobs may finish after {@code SIGTERM}, an ISO 8601 duration (PROJ-13); default
   * 30 seconds.
   */
  SHUTDOWN_GRACE_PERIOD(
      "shutdownGracePeriod", "OFE_SHUTDOWN_GRACE_PERIOD", "--shutdown-grace-period", false),
  /**
   * The file with the token for {@code /health} (PROJ-3), read once at startup; none by default
   * (then {@code /health} always answers 401). In the YAML file {@code health.tokenFile}, also as a
   * nested {@code health:} mapping. The token itself is never read from an environment variable.
   */
  HEALTH_TOKEN_FILE("health.tokenFile", "HEALTH_TOKEN_FILE", "--health-token-file", true),
  /**
   * The log level (PROJ-15): {@code ERROR}, {@code WARN}, {@code INFO} (the default) or {@code
   * DEBUG}; lines below it are not written. In the YAML file {@code log.level}, also as a nested
   * {@code log:} mapping. Taken by every command, the check runner included.
   */
  LOG_LEVEL("log.level", "OFE_LOG_LEVEL", "--log-level", false),
  /**
   * Whether {@code serve} serves Prometheus metrics at {@code /metrics} on the management port
   * (PROJ-15): {@code true} or {@code false} (the default).
   */
  METRICS_ENABLED("metrics.enabled", "OFE_METRICS_ENABLED", "--metrics-enabled", false),
  /** The management port of {@code serve} (PROJ-15); default 9464. */
  METRICS_PORT("metrics.port", "OFE_METRICS_PORT", "--metrics-port", false),
  /**
   * The base URL of the OFF Catalogue reports and evidence are published to (PROJ-17): HTTPS,
   * ending with {@code /}. Not set means publishing is off. In the YAML file {@code ofc.baseUrl},
   * also as a nested {@code ofc:} mapping.
   */
  OFC_BASE_URL("ofc.baseUrl", "OFE_OFC_BASE_URL", "--ofc", false),
  /**
   * The file with the OFE's bearer token for the OFC (PROJ-17), read before every publication
   * attempt and every health check; required with {@link #OFC_BASE_URL}. The token itself is never
   * read from an environment variable.
   */
  OFC_TOKEN_FILE("ofc.tokenFile", "OFE_OFC_TOKEN_FILE", "--token-file", true),
  /** A PEM file with extra CA certificates trusted for OFC requests (PROJ-17); none by default. */
  OFC_CA_FILE("ofc.caFile", "OFE_OFC_CA_FILE", "--ofc-ca-file", true),
  /**
   * How long transient publication failures are retried, an ISO 8601 duration (PROJ-17); default 24
   * hours for {@code serve} (from the job's success) and 2 minutes for {@code ofe publish}.
   */
  OFC_RETRY_FOR("ofc.retryFor", "OFE_OFC_RETRY_FOR", "--retry-for", false),
  /** The largest number of publications of {@code serve} running at once (PROJ-17); default 2. */
  OFC_PARALLELISM("ofc.parallelism", "OFE_OFC_PARALLELISM", "--ofc-parallelism", false);

  /** The separator of several paths in one value: the platform path separator. */
  public static final String PATH_LIST_SEPARATOR = java.io.File.pathSeparator;

  /** The separator of several entries of a list setting that is not a path list. */
  public static final String ENTRY_LIST_SEPARATOR = ",";

  /** Environment variable with the path of the YAML configuration file. */
  public static final String ENV_CONFIG = "OFE_CONFIG";

  /** Option with the path of the YAML configuration file. */
  public static final String OPTION_CONFIG = "--config";

  private final String fileName;
  private final String environmentName;
  private final String optionName;
  private final boolean path;

  ConfigKey(String fileName, String environmentName, String optionName, boolean path) {
    this.fileName = fileName;
    this.environmentName = environmentName;
    this.optionName = optionName;
    this.path = path;
  }

  /**
   * The name in the YAML file.
   *
   * @return e.g. {@code reportIdBase}
   */
  public String fileName() {
    return fileName;
  }

  /**
   * The name of the environment variable.
   *
   * @return e.g. {@code OFE_REPORT_ID_BASE}
   */
  public String environmentName() {
    return environmentName;
  }

  /**
   * The name of the command-line option.
   *
   * @return e.g. {@code --report-id-base}
   */
  public String optionName() {
    return optionName;
  }

  /**
   * Whether the value is a file path (relative paths in the YAML file are resolved against its
   * folder).
   *
   * @return {@code true} for {@link #SIGNING_KEY}, {@link #KEY_HISTORY}, {@link #PLUGIN_DIRECTORY},
   *     {@link #EXTERNAL_CHECKS_DIRECTORY}, {@link #ARTIFACT_DIRECTORIES}, {@link
   *     #CHECK_CONFIGURATION}, {@link #DOWNLOAD_CA_FILE}, {@link #GATEWAY_CA_FILE}, {@link
   *     #HEALTH_TOKEN_FILE}, {@link #OFC_TOKEN_FILE} and {@link #OFC_CA_FILE}
   */
  public boolean isPath() {
    return path;
  }

  /**
   * Whether the value is a list, separated by {@link #listSeparator()} (in the YAML file also a
   * list).
   *
   * @return {@code true} for {@link #ARTIFACT_DIRECTORIES}, {@link #DOWNLOAD_ALLOWLIST}, {@link
   *     #CHECKS_DISABLE} and {@link #PLUGIN_ALLOWLIST}
   */
  public boolean isList() {
    return this == ARTIFACT_DIRECTORIES
        || this == DOWNLOAD_ALLOWLIST
        || this == CHECKS_DISABLE
        || this == PLUGIN_ALLOWLIST;
  }

  /**
   * Whether a value without entries is refused ({@code INVALID_CONFIG}) instead of counting as not
   * set: an empty or blank YAML value, an empty YAML list, an environment variable that is set but
   * empty or holds only separators, an option with an empty value (PROJ-21 AC-2, fail closed).
   *
   * @return {@code true} for {@link #PLUGIN_ALLOWLIST}
   */
  public boolean emptyIsInvalid() {
    return this == PLUGIN_ALLOWLIST;
  }

  /**
   * The separator of several values of a list setting in one text.
   *
   * @return {@link #PATH_LIST_SEPARATOR} for paths, {@value #ENTRY_LIST_SEPARATOR} otherwise
   */
  public String listSeparator() {
    return path ? PATH_LIST_SEPARATOR : ENTRY_LIST_SEPARATOR;
  }
}
