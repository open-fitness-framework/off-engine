package org.openfitnessframework.off.engine.cli;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.config.ConfigKey;
import picocli.CommandLine.Option;

/**
 * The configuration options shared by every command that reads the configuration (issuer, keys,
 * checks, evidence). Each option has a file and an environment form (file → environment → option).
 */
final class ConfigOptions {

  @Option(
      names = "--config",
      paramLabel = "<file>",
      description = "YAML configuration file (environment: OFE_CONFIG).")
  @Nullable String configFile;

  @Option(
      names = "--issuer",
      paramLabel = "<uri>",
      description = "Issuer identity, an HTTPS URI (file: issuer, environment: OFE_ISSUER).")
  @Nullable String issuer;

  @Option(
      names = "--report-id-base",
      paramLabel = "<uri>",
      description =
          "Base of report ids, default <issuer>/reports/ (file: reportIdBase, environment:"
              + " OFE_REPORT_ID_BASE).")
  @Nullable String reportIdBase;

  @Option(
      names = "--operator",
      paramLabel = "<uri>",
      description = "Operator, default the issuer (file: operator, environment: OFE_OPERATOR).")
  @Nullable String operator;

  @Option(
      names = "--valid-for",
      paramLabel = "<duration>",
      description =
          "Validity of reports as ISO 8601 duration, e.g. P90D (file: validFor, environment:"
              + " OFE_VALID_FOR).")
  @Nullable String validFor;

  @Option(
      names = "--signing-key",
      paramLabel = "<file>",
      description =
          "Private signing key file, a private JWK (file: signingKey, environment:"
              + " OFE_SIGNING_KEY_FILE).")
  @Nullable String signingKey;

  @Option(
      names = "--key-history",
      paramLabel = "<file>",
      description =
          "Key history file with previous public keys (file: keyHistory, environment:"
              + " OFE_KEY_HISTORY_FILE).")
  @Nullable String keyHistory;

  @Option(
      names = "--plugin-dir",
      paramLabel = "<dir>",
      description =
          "Directory with third-party check JARs (file: pluginDirectory, environment:"
              + " OFE_PLUGIN_DIR).")
  @Nullable String pluginDirectory;

  @Option(
      names = "--external-checks-dir",
      paramLabel = "<dir>",
      description =
          "Directory with external checks, one per subdirectory with a check.json (file:"
              + " externalChecksDirectory, environment: OFE_EXTERNAL_CHECKS_DIR).")
  @Nullable String externalChecksDirectory;

  @Option(
      names = "--checks-disable",
      paramLabel = "<check id>",
      description =
          "Id of a check that is not registered; repeatable (file: checksDisable, environment:"
              + " OFE_CHECKS_DISABLE, separated by commas).")
  List<String> checksDisable = new ArrayList<>();

  @Option(
      names = "--plugin-allow",
      paramLabel = "<sha-256:hex>",
      description =
          "SHA-256 of a plug-in JAR that is accepted, sha-256:<64 lowercase hex>; repeatable. Not"
              + " set: every JAR is accepted; set: every unlisted JAR stops startup with"
              + " PLUGIN_NOT_ALLOWED (file: pluginAllowlist, environment: OFE_PLUGIN_ALLOWLIST,"
              + " separated by commas).")
  List<String> pluginAllowlist = new ArrayList<>();

  @Option(
      names = "--external-check-max-memory-bytes",
      paramLabel = "<bytes>",
      description =
          "Address space limit of an external check process on Linux, default 2147483648 (file:"
              + " externalCheckMaxMemoryBytes, environment: OFE_EXTERNAL_CHECK_MAX_MEMORY_BYTES).")
  @Nullable String externalCheckMaxMemoryBytes;

  @Option(
      names = "--external-check-max-processes",
      paramLabel = "<n>",
      description =
          "Number of processes an external check may start on Linux, default 64 (file:"
              + " externalCheckMaxProcesses, environment: OFE_EXTERNAL_CHECK_MAX_PROCESSES).")
  @Nullable String externalCheckMaxProcesses;

  @Option(
      names = "--check-parallelism",
      paramLabel = "<n>",
      description =
          "Largest number of checks running at the same time, default the number of CPU cores"
              + " (file: checkParallelism, environment: OFE_CHECK_PARALLELISM).")
  @Nullable String checkParallelism;

  @Option(
      names = "--check-timeout",
      paramLabel = "<duration>",
      description =
          "Deadline of one check as ISO 8601 duration, default PT10M (file: checkTimeout,"
              + " environment: OFE_CHECK_TIMEOUT).")
  @Nullable String checkTimeout;

  @Option(
      names = "--check-worker-max-heap",
      paramLabel = "<bytes>",
      description =
          "Largest heap of a check worker of ofe runner in bytes, default 1073741824 (1 GiB)"
              + " (file: checkWorkerMaxHeap, environment: OFE_CHECK_WORKER_MAX_HEAP).")
  @Nullable String checkWorkerMaxHeap;

  @Option(
      names = "--artifact-dir",
      paramLabel = "<dir>",
      description =
          "Local directory profiles are resolved from, index (artifacts.json) or content-addressed"
              + " (sha-256/); repeatable (file: artifactDirectories, environment:"
              + " OFE_ARTIFACT_DIRS, separated by the path separator).")
  List<String> artifactDirectories = new ArrayList<>();

  @Option(
      names = "--check-configuration",
      paramLabel = "<file>",
      description =
          "Check configuration file {\"id\": <uri>, \"checks\": {…}}, pinned at startup (file:"
              + " checkConfiguration, environment: OFE_CHECK_CONFIGURATION_FILE).")
  @Nullable String checkConfiguration;

  @Option(
      names = "--evidence-base-url",
      paramLabel = "<url>",
      description =
          "Base URL of published evidence files: HTTPS, no user info, query or fragment, ending"
              + " with /; not set means evidence is off (file: evidenceBaseUrl, environment:"
              + " OFE_EVIDENCE_BASE_URL).")
  @Nullable String evidenceBaseUrl;

  @Option(
      names = "--max-report-bytes",
      paramLabel = "<bytes>",
      description =
          "Largest signed report, default 1048576 (file: maxReportBytes, environment:"
              + " OFE_MAX_REPORT_BYTES).")
  @Nullable String maxReportBytes;

  @Option(
      names = "--max-details-bytes",
      paramLabel = "<bytes>",
      description =
          "Largest details of one record (JCS), default 65536 (file: maxDetailsBytes, environment:"
              + " OFE_MAX_DETAILS_BYTES).")
  @Nullable String maxDetailsBytes;

  @Option(
      names = "--max-evidence-file-bytes",
      paramLabel = "<bytes>",
      description =
          "Largest evidence file, default 16777216 (file: maxEvidenceFileBytes, environment:"
              + " OFE_MAX_EVIDENCE_FILE_BYTES).")
  @Nullable String maxEvidenceFileBytes;

  @Option(
      names = "--max-evidence-bytes-per-report",
      paramLabel = "<bytes>",
      description =
          "Largest total of distinct evidence files per report, default 268435456 (file:"
              + " maxEvidenceBytesPerReport, environment: OFE_MAX_EVIDENCE_BYTES_PER_REPORT).")
  @Nullable String maxEvidenceBytesPerReport;

  @Option(
      names = "--download-allow",
      paramLabel = "<entry>",
      description =
          "Destination downloads may reach despite the blocked ranges: host, host:port, IP address"
              + " or CIDR range; repeatable (file: downloadAllowlist, environment:"
              + " OFE_DOWNLOAD_ALLOWLIST, separated by commas).")
  List<String> downloadAllowlist = new ArrayList<>();

  @Option(
      names = "--download-ca",
      paramLabel = "<file>",
      description =
          "PEM file with extra CA certificates trusted for downloads, added to the system trust"
              + " store (file: downloadCaFile, environment: OFE_DOWNLOAD_CA_FILE).")
  @Nullable String downloadCaFile;

  @Option(
      names = "--download-max-file-bytes",
      paramLabel = "<bytes>",
      description =
          "Largest decoded size of one downloaded file, default 10737418240 (10 GiB) (file:"
              + " downloadMaxFileBytes, environment: OFE_DOWNLOAD_MAX_FILE_BYTES).")
  @Nullable String downloadMaxFileBytes;

  @Option(
      names = "--download-max-order-bytes",
      paramLabel = "<bytes>",
      description =
          "Largest decoded size of all downloads of one order, default 53687091200 (50 GiB)"
              + " (file: downloadMaxOrderBytes, environment: OFE_DOWNLOAD_MAX_ORDER_BYTES).")
  @Nullable String downloadMaxOrderBytes;

  @Option(
      names = "--download-connect-timeout",
      paramLabel = "<duration>",
      description =
          "Connect timeout of downloads as ISO 8601 duration, default PT10S (file:"
              + " downloadConnectTimeout, environment: OFE_DOWNLOAD_CONNECT_TIMEOUT).")
  @Nullable String downloadConnectTimeout;

  @Option(
      names = "--download-idle-timeout",
      paramLabel = "<duration>",
      description =
          "Longest time without data during a download, default PT60S (file:"
              + " downloadIdleTimeout, environment: OFE_DOWNLOAD_IDLE_TIMEOUT).")
  @Nullable String downloadIdleTimeout;

  @Option(
      names = "--download-total-timeout",
      paramLabel = "<duration>",
      description =
          "Time limit of all downloads of one order, default PT1H (file: downloadTotalTimeout,"
              + " environment: OFE_DOWNLOAD_TOTAL_TIMEOUT).")
  @Nullable String downloadTotalTimeout;

  @Option(
      names = "--download-parallelism",
      paramLabel = "<n>",
      description =
          "Largest number of files of one order downloading at the same time, default 4 (file:"
              + " downloadParallelism, environment: OFE_DOWNLOAD_PARALLELISM).")
  @Nullable String downloadParallelism;

  /** Settings given by options of one command only (e.g. the service options of serve). */
  final Map<ConfigKey, String> extra = new EnumMap<>(ConfigKey.class);

  Map<ConfigKey, String> values() {
    Map<ConfigKey, String> values = new EnumMap<>(extra);
    put(values, ConfigKey.ISSUER, issuer);
    put(values, ConfigKey.REPORT_ID_BASE, reportIdBase);
    put(values, ConfigKey.OPERATOR, operator);
    put(values, ConfigKey.VALID_FOR, validFor);
    put(values, ConfigKey.SIGNING_KEY, signingKey);
    put(values, ConfigKey.KEY_HISTORY, keyHistory);
    put(values, ConfigKey.PLUGIN_DIRECTORY, pluginDirectory);
    put(values, ConfigKey.EXTERNAL_CHECKS_DIRECTORY, externalChecksDirectory);
    if (!checksDisable.isEmpty()) {
      put(
          values,
          ConfigKey.CHECKS_DISABLE,
          String.join(ConfigKey.CHECKS_DISABLE.listSeparator(), checksDisable));
    }
    if (!pluginAllowlist.isEmpty()) {
      // joined as given: an empty value stays visible and is refused (PROJ-21 AC-2)
      values.put(
          ConfigKey.PLUGIN_ALLOWLIST,
          String.join(ConfigKey.PLUGIN_ALLOWLIST.listSeparator(), pluginAllowlist));
    }
    put(values, ConfigKey.EXTERNAL_CHECK_MAX_MEMORY_BYTES, externalCheckMaxMemoryBytes);
    put(values, ConfigKey.EXTERNAL_CHECK_MAX_PROCESSES, externalCheckMaxProcesses);
    put(values, ConfigKey.CHECK_PARALLELISM, checkParallelism);
    put(values, ConfigKey.CHECK_TIMEOUT, checkTimeout);
    put(values, ConfigKey.CHECK_WORKER_MAX_HEAP, checkWorkerMaxHeap);
    if (!artifactDirectories.isEmpty()) {
      put(
          values,
          ConfigKey.ARTIFACT_DIRECTORIES,
          String.join(ConfigKey.PATH_LIST_SEPARATOR, artifactDirectories));
    }
    put(values, ConfigKey.CHECK_CONFIGURATION, checkConfiguration);
    put(values, ConfigKey.EVIDENCE_BASE_URL, evidenceBaseUrl);
    put(values, ConfigKey.MAX_REPORT_BYTES, maxReportBytes);
    put(values, ConfigKey.MAX_DETAILS_BYTES, maxDetailsBytes);
    put(values, ConfigKey.MAX_EVIDENCE_FILE_BYTES, maxEvidenceFileBytes);
    put(values, ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT, maxEvidenceBytesPerReport);
    if (!downloadAllowlist.isEmpty()) {
      put(
          values,
          ConfigKey.DOWNLOAD_ALLOWLIST,
          String.join(ConfigKey.DOWNLOAD_ALLOWLIST.listSeparator(), downloadAllowlist));
    }
    put(values, ConfigKey.DOWNLOAD_CA_FILE, downloadCaFile);
    put(values, ConfigKey.DOWNLOAD_MAX_FILE_BYTES, downloadMaxFileBytes);
    put(values, ConfigKey.DOWNLOAD_MAX_ORDER_BYTES, downloadMaxOrderBytes);
    put(values, ConfigKey.DOWNLOAD_CONNECT_TIMEOUT, downloadConnectTimeout);
    put(values, ConfigKey.DOWNLOAD_IDLE_TIMEOUT, downloadIdleTimeout);
    put(values, ConfigKey.DOWNLOAD_TOTAL_TIMEOUT, downloadTotalTimeout);
    put(values, ConfigKey.DOWNLOAD_PARALLELISM, downloadParallelism);
    return values;
  }

  private static void put(Map<ConfigKey, String> values, ConfigKey key, @Nullable String value) {
    if (value != null) {
      values.put(key, value);
    }
  }
}
