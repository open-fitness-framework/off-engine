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
 * checks). Each option has a file and an environment form (file → environment → option).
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

  Map<ConfigKey, String> values() {
    Map<ConfigKey, String> values = new EnumMap<>(ConfigKey.class);
    put(values, ConfigKey.ISSUER, issuer);
    put(values, ConfigKey.REPORT_ID_BASE, reportIdBase);
    put(values, ConfigKey.OPERATOR, operator);
    put(values, ConfigKey.VALID_FOR, validFor);
    put(values, ConfigKey.SIGNING_KEY, signingKey);
    put(values, ConfigKey.KEY_HISTORY, keyHistory);
    put(values, ConfigKey.PLUGIN_DIRECTORY, pluginDirectory);
    put(values, ConfigKey.CHECK_PARALLELISM, checkParallelism);
    put(values, ConfigKey.CHECK_TIMEOUT, checkTimeout);
    if (!artifactDirectories.isEmpty()) {
      put(
          values,
          ConfigKey.ARTIFACT_DIRECTORIES,
          String.join(ConfigKey.PATH_LIST_SEPARATOR, artifactDirectories));
    }
    put(values, ConfigKey.CHECK_CONFIGURATION, checkConfiguration);
    return values;
  }

  private static void put(Map<ConfigKey, String> values, ConfigKey key, @Nullable String value) {
    if (value != null) {
      values.put(key, value);
    }
  }
}
