package org.openfitnessframework.off.engine.config;

/**
 * The settings of the configuration (issuer, keys, checks, artifacts) with their names in each
 * source.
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
  /** The largest number of checks running at the same time; default the number of CPU cores. */
  CHECK_PARALLELISM("checkParallelism", "OFE_CHECK_PARALLELISM", "--check-parallelism", false),
  /** The deadline of one check, an ISO 8601 duration; default 10 minutes. */
  CHECK_TIMEOUT("checkTimeout", "OFE_CHECK_TIMEOUT", "--check-timeout", false),
  /**
   * The local directories profiles are resolved from (PROJ-7), index or content-addressed; none by
   * default. Several directories are separated by the platform path separator ({@code :} on Unix);
   * in the YAML file a list or one string.
   */
  ARTIFACT_DIRECTORIES("artifactDirectories", "OFE_ARTIFACT_DIRS", "--artifact-dir", true),
  /** The check configuration file of the instance (PROJ-7); none by default. */
  CHECK_CONFIGURATION(
      "checkConfiguration", "OFE_CHECK_CONFIGURATION_FILE", "--check-configuration", true);

  /** The separator of several paths in one value: the platform path separator. */
  public static final String PATH_LIST_SEPARATOR = java.io.File.pathSeparator;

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
   *     {@link #ARTIFACT_DIRECTORIES} and {@link #CHECK_CONFIGURATION}
   */
  public boolean isPath() {
    return path;
  }

  /**
   * Whether the value is a list of paths, separated by {@link #PATH_LIST_SEPARATOR} (in the YAML
   * file also a list).
   *
   * @return {@code true} for {@link #ARTIFACT_DIRECTORIES}
   */
  public boolean isList() {
    return this == ARTIFACT_DIRECTORIES;
  }
}
