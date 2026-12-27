package org.openfitnessframework.off.engine.publish;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.keys.SecretFile;

/**
 * The settings of publishing to the OFF Catalogue (PROJ-17), read from the configuration ({@link
 * ConfigKey#OFC_BASE_URL} and the other {@code ofc.*} settings) and checked once at startup.
 *
 * <p>{@link #toString()} shows no token (the settings never hold it; it is read from {@link
 * #tokenFile()} before every attempt with {@link #readToken()}).
 *
 * @param baseUrl the OFC's base URL: HTTPS, ending with {@code /}, without user info, query or
 *     fragment
 * @param tokenFile the file with the OFE's bearer token for the OFC
 * @param caCertificates extra CA certificates trusted for OFC requests besides the JDK's
 * @param retryFor how long transient failures are retried
 * @param parallelism the largest number of publications of {@code serve} running at once
 */
public record PublishSettings(
    URI baseUrl,
    Path tokenFile,
    List<X509Certificate> caCertificates,
    Duration retryFor,
    int parallelism) {

  /** The environment variable that is refused: the token is read only from a file. */
  public static final String ENV_TOKEN = "OFE_OFC_PUBLISH_TOKEN";

  /** Default retry period of {@code serve}, counted from the job's success. */
  public static final Duration SERVE_RETRY_FOR = Duration.ofHours(24);

  /** Default retry period of {@code ofe publish}. */
  public static final Duration PUBLISH_RETRY_FOR = Duration.ofMinutes(2);

  /** Default number of publications of {@code serve} running at once. */
  public static final int DEFAULT_PARALLELISM = 2;

  /** The largest allowed {@code ofc.parallelism}. */
  public static final int MAX_PARALLELISM = 64;

  /** The path below the base URL where the OFC serves artifact bytes by SHA-256. */
  public static final String ARTIFACTS_PATH = "artifacts/sha256/";

  static final long MAX_CA_FILE_BYTES = 1024 * 1024;

  private static final String TOKEN_FILE = "OFC token file";

  /** Checks and copies the components. */
  public PublishSettings {
    Objects.requireNonNull(baseUrl, "baseUrl");
    Objects.requireNonNull(tokenFile, "tokenFile");
    Objects.requireNonNull(retryFor, "retryFor");
    caCertificates = List.copyOf(caCertificates);
    if (retryFor.isNegative() || retryFor.isZero()) {
      throw new IllegalArgumentException("retryFor must be positive");
    }
    if (parallelism < 1 || parallelism > MAX_PARALLELISM) {
      throw new IllegalArgumentException("parallelism must be from 1 to " + MAX_PARALLELISM);
    }
    String problem = baseUrlProblem(baseUrl);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
  }

  /**
   * The problem of a set {@value #ENV_TOKEN} variable (AC-3).
   *
   * @param env the environment
   * @return {@link OfeCode#OFC_TOKEN_IN_ENVIRONMENT}, or {@code null} when the variable is not set
   */
  public static @Nullable Problem tokenVariableProblem(Map<String, String> env) {
    if (env.get(ENV_TOKEN) == null) {
      return null;
    }
    return new Problem(
        OfeCode.OFC_TOKEN_IN_ENVIRONMENT,
        "environment " + ENV_TOKEN,
        "the OFC token is never read from an environment variable: remove "
            + ENV_TOKEN
            + " and put the token into a file (mode 0600) named by "
            + ConfigKey.OFC_TOKEN_FILE.environmentName()
            + " (or ofc.tokenFile)");
  }

  /**
   * Reads and checks the settings. Without {@code ofc.baseUrl} publishing is off (empty).
   *
   * <p>Problems: {@link OfeCode#INVALID_OFC_BASE_URL}, {@link OfeCode#OFC_TOKEN_FILE_INVALID} (not
   * set, missing, unreadable or empty), {@link OfeCode#KEY_FILE_PERMISSIONS} (readable by group or
   * others), {@link OfeCode#INVALID_CONFIG} (CA file, parallelism), {@link
   * OfeCode#INVALID_DURATION} (retry period).
   *
   * @param config the merged configuration
   * @param defaultRetryFor the retry period when {@code ofc.retryFor} is not set ({@link
   *     #SERVE_RETRY_FOR} or {@link #PUBLISH_RETRY_FOR})
   * @return the settings, empty when publishing is not configured, or every problem
   */
  public static Checked<Optional<PublishSettings>> from(
      EffectiveConfig config, Duration defaultRetryFor) {
    Setting base = config.get(ConfigKey.OFC_BASE_URL);
    if (base == null || base.value().isBlank()) {
      return Checked.ok(Optional.empty());
    }
    List<Problem> problems = new ArrayList<>();
    URI baseUrl = parse(base.value().strip());
    String problem = baseUrl == null ? "ofc.baseUrl must be an absolute https URL" : null;
    if (baseUrl != null) {
      problem = baseUrlProblem(baseUrl);
    }
    if (problem != null) {
      problems.add(new Problem(OfeCode.INVALID_OFC_BASE_URL, base.source(), problem));
    }
    Path tokenFile = tokenFile(config, problems);
    List<X509Certificate> certificates = List.of();
    Setting ca = config.get(ConfigKey.OFC_CA_FILE);
    if (ca != null && !ca.value().isBlank()) {
      certificates = certificates(Path.of(ca.value().strip()), ca.source(), problems);
    }
    Duration retryFor = retryFor(config, defaultRetryFor, problems);
    int parallelism = parallelism(config, problems);
    if (!problems.isEmpty() || baseUrl == null || tokenFile == null) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        Optional.of(new PublishSettings(baseUrl, tokenFile, certificates, retryFor, parallelism)));
  }

  /**
   * The location of the OFC's artifact bytes, {@code <baseUrl>artifacts/sha256/}; evidence links
   * should point there (AC-5).
   *
   * @return the URL
   */
  public String artifactBase() {
    return baseUrl + ARTIFACTS_PATH;
  }

  /**
   * Reads the token for one attempt or health check (AC-2, EC-3): the file with the PROJ-5 rules,
   * surrounding whitespace removed.
   *
   * @return the token, or empty when the file is missing, unreadable, too open or empty right now
   */
  public Optional<String> readToken() {
    Checked<Optional<String>> read = SecretFile.read(tokenFile, TOKEN_FILE);
    return read.isOk() ? read.value() : Optional.empty();
  }

  @Override
  public String toString() {
    return "PublishSettings[baseUrl="
        + baseUrl
        + ", tokenFile="
        + tokenFile
        + ", caCertificates="
        + caCertificates.size()
        + ", retryFor="
        + retryFor
        + ", parallelism="
        + parallelism
        + "]";
  }

  /**
   * Why a URL is not a valid OFC base URL.
   *
   * @param url the URL
   * @return the problem, or {@code null}
   */
  static @Nullable String baseUrlProblem(URI url) {
    if (!url.isAbsolute() || url.isOpaque() || url.getHost() == null) {
      return "ofc.baseUrl must be an absolute https URL";
    }
    if (!"https".equals(url.getScheme().toLowerCase(Locale.ROOT))) {
      return "ofc.baseUrl must be an https URL";
    }
    if (url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null) {
      return "ofc.baseUrl must not contain user info, a query or a fragment";
    }
    if (url.getRawPath() == null || !url.getRawPath().endsWith("/")) {
      return "ofc.baseUrl must end with /";
    }
    return null;
  }

  private static @Nullable URI parse(String value) {
    try {
      return new URI(value);
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static @Nullable Path tokenFile(EffectiveConfig config, List<Problem> problems) {
    Setting setting = config.get(ConfigKey.OFC_TOKEN_FILE);
    if (setting == null || setting.value().isBlank()) {
      problems.add(
          new Problem(
              OfeCode.OFC_TOKEN_FILE_INVALID,
              "configuration",
              "publishing needs the OFC token file: set ofc.tokenFile ("
                  + ConfigKey.OFC_TOKEN_FILE.environmentName()
                  + ", --token-file)"));
      return null;
    }
    Path file = Path.of(setting.value().strip());
    Checked<Optional<String>> read = SecretFile.read(file, TOKEN_FILE);
    if (!read.isOk()) {
      for (Problem p : read.problems()) {
        problems.add(
            p.code() == OfeCode.KEY_FILE_PERMISSIONS
                ? p
                : new Problem(OfeCode.OFC_TOKEN_FILE_INVALID, p.source(), p.message()));
      }
      return null;
    }
    if (read.value().isEmpty()) {
      problems.add(
          new Problem(
              OfeCode.OFC_TOKEN_FILE_INVALID, "file " + file, "the " + TOKEN_FILE + " is empty"));
      return null;
    }
    return file;
  }

  private static List<X509Certificate> certificates(
      Path file, String source, List<Problem> problems) {
    byte[] bytes;
    try {
      if (!Files.isRegularFile(file) || Files.size(file) > MAX_CA_FILE_BYTES) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "the OFC CA file "
                    + file
                    + " does not exist, is not a regular file or is larger than "
                    + MAX_CA_FILE_BYTES
                    + " bytes"));
        return List.of();
      }
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG, source, "the OFC CA file " + file + " cannot be read"));
      return List.of();
    }
    if (new String(bytes, StandardCharsets.ISO_8859_1).contains("PRIVATE KEY")) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              source,
              "the OFC CA file contains private key material; it must hold CA certificates only"));
      return List.of();
    }
    List<X509Certificate> out = new ArrayList<>();
    try (InputStream in = new java.io.ByteArrayInputStream(bytes)) {
      Collection<? extends Certificate> read =
          CertificateFactory.getInstance("X.509").generateCertificates(in);
      for (Certificate c : read) {
        if (c instanceof X509Certificate x509) {
          out.add(x509);
        }
      }
    } catch (CertificateException | IOException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              source,
              "the OFC CA file is not a PEM file with X.509 certificates"));
      return List.of();
    }
    if (out.isEmpty()) {
      problems.add(
          new Problem(OfeCode.INVALID_CONFIG, source, "the OFC CA file contains no certificate"));
    }
    return List.copyOf(out);
  }

  private static Duration retryFor(
      EffectiveConfig config, Duration fallback, List<Problem> problems) {
    Setting setting = config.get(ConfigKey.OFC_RETRY_FOR);
    if (setting == null || setting.value().isBlank()) {
      return fallback;
    }
    try {
      Duration d = Duration.parse(setting.value().strip());
      if (!d.isNegative() && !d.isZero()) {
        return d;
      }
    } catch (DateTimeParseException e) {
      // reported below
    }
    problems.add(
        new Problem(
            OfeCode.INVALID_DURATION,
            setting.source(),
            "ofc.retryFor must be a positive ISO 8601 duration such as PT2M"));
    return fallback;
  }

  private static int parallelism(EffectiveConfig config, List<Problem> problems) {
    Setting setting = config.get(ConfigKey.OFC_PARALLELISM);
    if (setting == null || setting.value().isBlank()) {
      return DEFAULT_PARALLELISM;
    }
    try {
      int n = Integer.parseInt(setting.value().strip());
      if (n >= 1 && n <= MAX_PARALLELISM) {
        return n;
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    problems.add(
        new Problem(
            OfeCode.INVALID_CONFIG,
            setting.source(),
            "ofc.parallelism must be a whole number from 1 to " + MAX_PARALLELISM));
    return DEFAULT_PARALLELISM;
  }
}
