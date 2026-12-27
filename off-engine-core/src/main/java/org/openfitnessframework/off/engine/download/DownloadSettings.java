package org.openfitnessframework.off.engine.download;

import java.io.IOException;
import java.io.InputStream;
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
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * The controls of snapshot downloads (PROJ-12). TLS is always verified against the system trust
 * store plus the extra CA certificates; there is no setting to turn verification off.
 *
 * @param allowlist the destinations reachable despite the blocked ranges and the port rule
 * @param extraCertificates extra trusted CA certificates (may be empty)
 * @param maxFileBytes the largest decoded size of one file, positive
 * @param maxOrderBytes the largest decoded size of all downloads of one order, positive
 * @param connectTimeout the connect timeout (TCP and TLS handshake start), positive
 * @param idleTimeout the longest time without data, positive
 * @param totalTimeout the time limit of all downloads of one order, positive
 * @param parallelism the largest number of files of one order downloading at the same time
 * @param resolver the name lookup
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §13</a>
 */
public record DownloadSettings(
    Allowlist allowlist,
    List<X509Certificate> extraCertificates,
    long maxFileBytes,
    long maxOrderBytes,
    Duration connectTimeout,
    Duration idleTimeout,
    Duration totalTimeout,
    int parallelism,
    HostResolver resolver) {

  /** Default size limit per file: 10 GiB. */
  public static final long DEFAULT_MAX_FILE_BYTES = 10L << 30;

  /** Default size limit per order: 50 GiB. */
  public static final long DEFAULT_MAX_ORDER_BYTES = 50L << 30;

  /** Default connect timeout: 10 seconds. */
  public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);

  /** Default idle timeout: 60 seconds. */
  public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofSeconds(60);

  /** Default time limit per order: 1 hour. */
  public static final Duration DEFAULT_TOTAL_TIMEOUT = Duration.ofHours(1);

  /** Default number of parallel downloads per order. */
  public static final int DEFAULT_PARALLELISM = 4;

  /** The largest accepted parallelism. */
  public static final int MAX_PARALLELISM = 64;

  /** Upper limit for the size of the extra CA file. */
  static final long MAX_CA_FILE_BYTES = 1024 * 1024;

  /**
   * Checks the values and copies the certificates.
   *
   * @throws IllegalArgumentException if a limit or timeout is not positive or the parallelism is
   *     not 1 … {@value #MAX_PARALLELISM}
   */
  public DownloadSettings {
    Objects.requireNonNull(allowlist, "allowlist");
    extraCertificates = List.copyOf(extraCertificates);
    Objects.requireNonNull(connectTimeout, "connectTimeout");
    Objects.requireNonNull(idleTimeout, "idleTimeout");
    Objects.requireNonNull(totalTimeout, "totalTimeout");
    Objects.requireNonNull(resolver, "resolver");
    if (maxFileBytes <= 0 || maxOrderBytes <= 0) {
      throw new IllegalArgumentException("size limits must be positive");
    }
    if (!positive(connectTimeout) || !positive(idleTimeout) || !positive(totalTimeout)) {
      throw new IllegalArgumentException("timeouts must be positive");
    }
    if (parallelism < 1 || parallelism > MAX_PARALLELISM) {
      throw new IllegalArgumentException("parallelism must be 1 … " + MAX_PARALLELISM);
    }
  }

  /**
   * The defaults: empty allowlist, no extra CA, 10 GiB per file, 50 GiB per order, 10 s connect, 60
   * s idle, 1 h per order, 4 parallel downloads, system resolver.
   *
   * @return the settings
   */
  public static DownloadSettings defaults() {
    return new DownloadSettings(
        Allowlist.empty(),
        List.of(),
        DEFAULT_MAX_FILE_BYTES,
        DEFAULT_MAX_ORDER_BYTES,
        DEFAULT_CONNECT_TIMEOUT,
        DEFAULT_IDLE_TIMEOUT,
        DEFAULT_TOTAL_TIMEOUT,
        DEFAULT_PARALLELISM,
        HostResolver.SYSTEM);
  }

  /**
   * Returns these settings with another resolver (e.g. a controllable one in tests).
   *
   * @param resolver the resolver
   * @return the settings
   */
  public DownloadSettings withResolver(HostResolver resolver) {
    return new DownloadSettings(
        allowlist,
        extraCertificates,
        maxFileBytes,
        maxOrderBytes,
        connectTimeout,
        idleTimeout,
        totalTimeout,
        parallelism,
        resolver);
  }

  /**
   * Reads the download settings from the configuration; unset values take the defaults.
   *
   * @param config the merged configuration
   * @return the settings, or every invalid value ({@link OfeCode#INVALID_CONFIG})
   */
  public static Checked<DownloadSettings> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    Allowlist allowlist = Allowlist.empty();
    Setting allowSetting = config.get(ConfigKey.DOWNLOAD_ALLOWLIST);
    if (allowSetting != null) {
      try {
        allowlist =
            Allowlist.of(
                ConfigLoader.split(
                    allowSetting.value(), ConfigKey.DOWNLOAD_ALLOWLIST.listSeparator()));
      } catch (IllegalArgumentException e) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                allowSetting.source(),
                Objects.requireNonNullElse(e.getMessage(), "invalid allowlist")));
      }
    }
    List<X509Certificate> certificates = List.of();
    Setting caSetting = config.get(ConfigKey.DOWNLOAD_CA_FILE);
    if (caSetting != null) {
      certificates = certificates(Path.of(caSetting.value()), caSetting.source(), problems);
    }
    long maxFile =
        size(config, ConfigKey.DOWNLOAD_MAX_FILE_BYTES, DEFAULT_MAX_FILE_BYTES, problems);
    long maxOrder =
        size(config, ConfigKey.DOWNLOAD_MAX_ORDER_BYTES, DEFAULT_MAX_ORDER_BYTES, problems);
    Duration connect =
        duration(config, ConfigKey.DOWNLOAD_CONNECT_TIMEOUT, DEFAULT_CONNECT_TIMEOUT, problems);
    Duration idle =
        duration(config, ConfigKey.DOWNLOAD_IDLE_TIMEOUT, DEFAULT_IDLE_TIMEOUT, problems);
    Duration total =
        duration(config, ConfigKey.DOWNLOAD_TOTAL_TIMEOUT, DEFAULT_TOTAL_TIMEOUT, problems);
    int parallelism = DEFAULT_PARALLELISM;
    Setting parallelSetting = config.get(ConfigKey.DOWNLOAD_PARALLELISM);
    if (parallelSetting != null) {
      parallelism = (int) number(parallelSetting.value(), MAX_PARALLELISM);
      if (parallelism < 1) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                parallelSetting.source(),
                ConfigKey.DOWNLOAD_PARALLELISM.fileName()
                    + " must be a whole number from 1 to "
                    + MAX_PARALLELISM));
      }
    }
    if (!problems.isEmpty()) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        new DownloadSettings(
            allowlist,
            certificates,
            maxFile,
            maxOrder,
            connect,
            idle,
            total,
            parallelism,
            HostResolver.SYSTEM));
  }

  private static List<X509Certificate> certificates(
      Path file, String source, List<Problem> problems) {
    try {
      if (Files.size(file) > MAX_CA_FILE_BYTES) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "the download CA file is larger than " + MAX_CA_FILE_BYTES + " bytes"));
        return List.of();
      }
      Collection<? extends Certificate> read;
      try (InputStream in = Files.newInputStream(file)) {
        read = CertificateFactory.getInstance("X.509").generateCertificates(in);
      }
      List<X509Certificate> out = new ArrayList<>();
      for (Certificate c : read) {
        if (c instanceof X509Certificate x509) {
          out.add(x509);
        }
      }
      if (out.isEmpty()) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "the download CA file contains no X.509 certificate"));
      }
      return List.copyOf(out);
    } catch (IOException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG, source, "the download CA file " + file + " cannot be read"));
    } catch (CertificateException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              source,
              "the download CA file is not a PEM file with X.509 certificates"));
    }
    return List.of();
  }

  private static long size(
      EffectiveConfig config, ConfigKey key, long fallback, List<Problem> problems) {
    Setting setting = config.get(key);
    if (setting == null) {
      return fallback;
    }
    long value = number(setting.value(), Long.MAX_VALUE);
    if (value < 1) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              setting.source(),
              key.fileName() + " must be a positive whole number of bytes"));
      return fallback;
    }
    return value;
  }

  /** A whole number from 1 to {@code max}, or {@code -1}. */
  private static long number(String text, long max) {
    String stripped = text.strip();
    if (stripped.isEmpty() || !stripped.chars().allMatch(Character::isDigit)) {
      return -1;
    }
    try {
      long value = Long.parseLong(stripped);
      return value >= 1 && value <= max ? value : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private static Duration duration(
      EffectiveConfig config, ConfigKey key, Duration fallback, List<Problem> problems) {
    Setting setting = config.get(key);
    if (setting == null) {
      return fallback;
    }
    @Nullable Duration value;
    try {
      value = Duration.parse(setting.value().strip());
    } catch (DateTimeParseException e) {
      value = null;
    }
    if (value == null || !positive(value)) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              setting.source(),
              key.fileName() + " must be a positive ISO 8601 duration such as PT10S"));
      return fallback;
    }
    return value;
  }

  private static boolean positive(Duration d) {
    return !d.isNegative() && !d.isZero();
  }
}
