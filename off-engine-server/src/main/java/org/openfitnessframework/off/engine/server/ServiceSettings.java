package org.openfitnessframework.off.engine.server;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.server.internal.GatewayCaFile;

/**
 * The settings of the HTTP service (PROJ-13): bind address, gateway, public base URL, where checks
 * run, and the limits of the job API. Read from the configuration ({@link ConfigKey}) and checked
 * once at startup.
 *
 * @param bind the address to bind; a loopback address when there is no gateway
 * @param gateway the gateway whose tokens the job API accepts, or {@code null} without one (then
 *     every job request runs as subject {@value #LOCAL_SUBJECT} and the service binds to loopback)
 * @param publicBaseUrl the external base URL ending with {@code /}, or {@code null} without a
 *     gateway and without a configured value (then the local address is used)
 * @param checksRunner where checks run: {@value #RUNNER_REMOTE} (the check runner, PROJ-14; the
 *     default) or {@value #RUNNER_LOCAL} (in the service process, explicit opt-in)
 * @param jobQueueSize the largest number of queued jobs
 * @param jobWorkers the number of jobs running at the same time
 * @param jobsPerSubject the largest number of queued or running jobs of one subject
 * @param jobRetention how long finished jobs are kept
 * @param shutdownGracePeriod how long running jobs may finish after {@code SIGTERM}
 * @param runnerWait how long a job waits for a ready check runner before it fails with {@code
 *     RUNNER_UNAVAILABLE} (PROJ-14 AC-13)
 */
public record ServiceSettings(
    String bind,
    @Nullable Gateway gateway,
    @Nullable URI publicBaseUrl,
    String checksRunner,
    int jobQueueSize,
    int jobWorkers,
    int jobsPerSubject,
    Duration jobRetention,
    Duration shutdownGracePeriod,
    Duration runnerWait) {

  /** The subject of job requests without a gateway. */
  public static final String LOCAL_SUBJECT = "local";

  /** {@code checks.runner} value: checks run in the service process (explicit opt-in). */
  public static final String RUNNER_LOCAL = "local";

  /** {@code checks.runner} value: checks run in the check runner (PROJ-14; the default). */
  public static final String RUNNER_REMOTE = "remote";

  /** Bind address with a gateway. */
  public static final String DEFAULT_BIND = "0.0.0.0";

  /** Bind address without a gateway. */
  public static final String LOOPBACK_BIND = "127.0.0.1";

  /** Default role claim. */
  public static final String DEFAULT_ROLE_CLAIM = "roles";

  /** Default role value that allows submitting jobs. */
  public static final String DEFAULT_ROLE_VALUE = "ofe:submit";

  /** Default largest number of queued jobs. */
  public static final int DEFAULT_QUEUE_SIZE = 100;

  /** Default number of jobs running at the same time. */
  public static final int DEFAULT_WORKERS = 2;

  /** Default largest number of queued or running jobs of one subject. */
  public static final int DEFAULT_JOBS_PER_SUBJECT = 10;

  /** Default retention of finished jobs. */
  public static final Duration DEFAULT_RETENTION = Duration.ofHours(24);

  /** Default grace period of running jobs after {@code SIGTERM}. */
  public static final Duration DEFAULT_GRACE_PERIOD = Duration.ofSeconds(30);

  /** Default time a job waits for a ready check runner (PROJ-14 AC-13). */
  public static final Duration DEFAULT_RUNNER_WAIT = Duration.ofMinutes(5);

  private static final int MAX_QUEUE_SIZE = 100_000;
  private static final int MAX_WORKERS = 256;
  private static final Pattern IPV4_LOOPBACK =
      Pattern.compile("127\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){2}");

  /**
   * The gateway in front of the OFE.
   *
   * @param issuer the {@code iss} its tokens carry
   * @param audience the {@code aud} its tokens must name
   * @param jwksUrl the URL of its JWKS
   * @param roleClaim the claim that must contain {@code roleValue} for submitting jobs
   * @param roleValue the role value that allows submitting jobs
   * @param caCertificates extra CA certificates trusted for the JWKS fetch besides the JDK's
   *     (PROJ-28)
   */
  public record Gateway(
      String issuer,
      String audience,
      URI jwksUrl,
      String roleClaim,
      String roleValue,
      List<X509Certificate> caCertificates) {

    /** Checks that no component is {@code null} and copies the certificates. */
    public Gateway {
      Objects.requireNonNull(issuer, "issuer");
      Objects.requireNonNull(audience, "audience");
      Objects.requireNonNull(jwksUrl, "jwksUrl");
      Objects.requireNonNull(roleClaim, "roleClaim");
      Objects.requireNonNull(roleValue, "roleValue");
      caCertificates = List.copyOf(caCertificates);
    }

    /**
     * A gateway whose JWKS is fetched with the JDK's CAs only.
     *
     * @param issuer the {@code iss} its tokens carry
     * @param audience the {@code aud} its tokens must name
     * @param jwksUrl the URL of its JWKS
     * @param roleClaim the claim that must contain {@code roleValue} for submitting jobs
     * @param roleValue the role value that allows submitting jobs
     */
    public Gateway(
        String issuer, String audience, URI jwksUrl, String roleClaim, String roleValue) {
      this(issuer, audience, jwksUrl, roleClaim, roleValue, List.of());
    }
  }

  /**
   * Checks the components.
   *
   * @throws IllegalArgumentException if a number or duration is out of range
   */
  public ServiceSettings {
    Objects.requireNonNull(bind, "bind");
    Objects.requireNonNull(checksRunner, "checksRunner");
    Objects.requireNonNull(jobRetention, "jobRetention");
    Objects.requireNonNull(shutdownGracePeriod, "shutdownGracePeriod");
    Objects.requireNonNull(runnerWait, "runnerWait");
    if (runnerWait.isNegative()) {
      throw new IllegalArgumentException("runnerWait must not be negative");
    }
    if (jobQueueSize < 1 || jobWorkers < 1 || jobsPerSubject < 1) {
      throw new IllegalArgumentException("queue size, workers and jobs per subject must be >= 1");
    }
    if (jobRetention.isNegative() || jobRetention.isZero() || shutdownGracePeriod.isNegative()) {
      throw new IllegalArgumentException("retention must be positive, grace period not negative");
    }
  }

  /**
   * Settings for a service without a gateway on loopback, with the default limits and {@code
   * checks.runner=local}.
   *
   * @return the settings
   */
  public static ServiceSettings localDefaults() {
    return new ServiceSettings(
        LOOPBACK_BIND,
        null,
        null,
        RUNNER_LOCAL,
        DEFAULT_QUEUE_SIZE,
        DEFAULT_WORKERS,
        DEFAULT_JOBS_PER_SUBJECT,
        DEFAULT_RETENTION,
        DEFAULT_GRACE_PERIOD,
        DEFAULT_RUNNER_WAIT);
  }

  /**
   * Reads and checks the settings.
   *
   * <p>Problems: {@link OfeCode#INVALID_CONFIG} (an incomplete gateway, a JWKS URL that is not
   * HTTPS outside loopback, an unusable {@code gatewayCaFile}, a missing or invalid {@code
   * publicBaseUrl}, a number or duration out of range, an unknown {@code checks.runner}), {@link
   * OfeCode#BIND_NOT_ALLOWED} (a non-loopback {@code bind} without a gateway).
   *
   * @param config the merged configuration
   * @return the settings, or every problem
   */
  public static Checked<ServiceSettings> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    // decided from what is set, not from what is valid: an unusable gateway setting must not hide
    // other problems or be reported as "no gateway"
    boolean gatewayConfigured = gatewayConfigured(config);
    Gateway gateway = gatewayConfigured ? gateway(config, problems) : null;

    String bind = text(config, ConfigKey.BIND);
    if (bind == null) {
      bind = gatewayConfigured ? DEFAULT_BIND : LOOPBACK_BIND;
    } else if (!gatewayConfigured && !isLoopback(bind)) {
      problems.add(
          problem(
              OfeCode.BIND_NOT_ALLOWED,
              config,
              ConfigKey.BIND,
              "without a gateway (gatewayIssuer, gatewayAudience, gatewayJwksUrl) the job API"
                  + " accepts requests without a token, so the service binds to a loopback address"
                  + " only, not "
                  + bind));
    }

    URI publicBaseUrl = publicBaseUrl(config, gatewayConfigured, problems);

    String runner = text(config, ConfigKey.CHECKS_RUNNER);
    if (runner == null) {
      runner = RUNNER_REMOTE;
    }
    if (!runner.equals(RUNNER_REMOTE) && !runner.equals(RUNNER_LOCAL)) {
      problems.add(
          problem(
              OfeCode.INVALID_CONFIG,
              config,
              ConfigKey.CHECKS_RUNNER,
              "checks.runner must be local or remote"));
    }

    int queue =
        number(config, ConfigKey.JOB_QUEUE_SIZE, DEFAULT_QUEUE_SIZE, MAX_QUEUE_SIZE, problems);
    int workers = number(config, ConfigKey.JOB_WORKERS, DEFAULT_WORKERS, MAX_WORKERS, problems);
    int perSubject =
        number(
            config, ConfigKey.JOBS_PER_SUBJECT, DEFAULT_JOBS_PER_SUBJECT, MAX_QUEUE_SIZE, problems);
    Duration retention =
        duration(config, ConfigKey.JOB_RETENTION, DEFAULT_RETENTION, false, problems);
    Duration grace =
        duration(config, ConfigKey.SHUTDOWN_GRACE_PERIOD, DEFAULT_GRACE_PERIOD, true, problems);
    Duration runnerWait =
        duration(config, ConfigKey.RUNNER_WAIT, DEFAULT_RUNNER_WAIT, true, problems);

    if (!problems.isEmpty()) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        new ServiceSettings(
            bind,
            gateway,
            publicBaseUrl,
            runner,
            queue,
            workers,
            perSubject,
            retention,
            grace,
            runnerWait));
  }

  /**
   * Whether an address is a loopback address, decided from its text only (no name lookup): {@code
   * localhost}, {@code 127.x.x.x} and {@code ::1}.
   *
   * @param address the address
   * @return {@code true} for a loopback address
   */
  public static boolean isLoopback(String address) {
    String a = address.strip().toLowerCase(Locale.ROOT);
    if (a.startsWith("[") && a.endsWith("]")) {
      a = a.substring(1, a.length() - 1);
    }
    return a.equals("localhost")
        || a.equals("::1")
        || a.equals("0:0:0:0:0:0:0:1")
        || IPV4_LOOPBACK.matcher(a).matches();
  }

  /** Whether any of the three settings that make up a gateway is set. */
  private static boolean gatewayConfigured(EffectiveConfig config) {
    return text(config, ConfigKey.GATEWAY_ISSUER) != null
        || text(config, ConfigKey.GATEWAY_AUDIENCE) != null
        || text(config, ConfigKey.GATEWAY_JWKS_URL) != null;
  }

  /** The configured gateway, or {@code null} after adding the problems that make it unusable. */
  private static @Nullable Gateway gateway(EffectiveConfig config, List<Problem> problems) {
    String issuer = text(config, ConfigKey.GATEWAY_ISSUER);
    String audience = text(config, ConfigKey.GATEWAY_AUDIENCE);
    String jwks = text(config, ConfigKey.GATEWAY_JWKS_URL);
    List<X509Certificate> caCertificates = List.of();
    Setting caFile = config.get(ConfigKey.GATEWAY_CA_FILE);
    if (caFile != null && !caFile.value().isBlank()) {
      Checked<List<X509Certificate>> read = GatewayCaFile.read(caFile);
      if (read.isOk()) {
        caCertificates = read.value();
      } else {
        problems.addAll(read.problems());
      }
    }
    if (issuer == null || audience == null || jwks == null) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              "configuration",
              "gatewayIssuer, gatewayAudience and gatewayJwksUrl are needed together"
                  + " (OFE_GATEWAY_ISSUER, OFE_GATEWAY_AUDIENCE, OFE_GATEWAY_JWKS_URL)"));
      return null;
    }
    URI jwksUrl = jwksUrl(config, jwks, problems);
    String claim = text(config, ConfigKey.GATEWAY_ROLE_CLAIM);
    String value = text(config, ConfigKey.GATEWAY_ROLE_VALUE);
    if (jwksUrl == null) {
      return null;
    }
    return new Gateway(
        issuer,
        audience,
        jwksUrl,
        claim == null ? DEFAULT_ROLE_CLAIM : claim,
        value == null ? DEFAULT_ROLE_VALUE : value,
        caCertificates);
  }

  private static @Nullable URI jwksUrl(
      EffectiveConfig config, String value, List<Problem> problems) {
    URI uri = absoluteUri(value);
    String problem = null;
    if (uri == null || uri.getHost() == null) {
      problem = "gatewayJwksUrl must be an absolute URL";
    } else if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
      problem = "gatewayJwksUrl must not contain user info or a fragment";
    } else if (!"https".equalsIgnoreCase(uri.getScheme())
        && !("http".equalsIgnoreCase(uri.getScheme()) && isLoopback(uri.getHost()))) {
      problem = "gatewayJwksUrl must be an https URL (plain http only for a loopback host)";
    }
    if (problem != null) {
      problems.add(problem(OfeCode.INVALID_CONFIG, config, ConfigKey.GATEWAY_JWKS_URL, problem));
      return null;
    }
    return uri;
  }

  private static @Nullable URI publicBaseUrl(
      EffectiveConfig config, boolean required, List<Problem> problems) {
    String value = text(config, ConfigKey.PUBLIC_BASE_URL);
    if (value == null) {
      if (required) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                "configuration",
                "publicBaseUrl (OFE_PUBLIC_BASE_URL) is required with a gateway: every Location"
                    + " header and link is built from it"));
      }
      return null;
    }
    URI uri = absoluteUri(value);
    String problem = null;
    if (uri == null || uri.getHost() == null) {
      problem = "publicBaseUrl must be an absolute https URL";
    } else if (!"https".equalsIgnoreCase(uri.getScheme())
        && !(!required && "http".equalsIgnoreCase(uri.getScheme()) && isLoopback(uri.getHost()))) {
      problem = "publicBaseUrl must be an https URL";
    } else if (uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      problem = "publicBaseUrl must not contain user info, a query or a fragment";
    } else if (uri.getRawPath() == null || !uri.getRawPath().endsWith("/")) {
      problem = "publicBaseUrl must end with /";
    }
    if (problem != null) {
      problems.add(problem(OfeCode.INVALID_CONFIG, config, ConfigKey.PUBLIC_BASE_URL, problem));
      return null;
    }
    return uri;
  }

  private static @Nullable URI absoluteUri(String value) {
    try {
      URI uri = new URI(value);
      return uri.isAbsolute() && !uri.isOpaque() ? uri : null;
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static int number(
      EffectiveConfig config, ConfigKey key, int fallback, int max, List<Problem> problems) {
    String value = text(config, key);
    if (value == null) {
      return fallback;
    }
    try {
      int n = Integer.parseInt(value);
      if (n >= 1 && n <= max) {
        return n;
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    problems.add(
        problem(
            OfeCode.INVALID_CONFIG,
            config,
            key,
            key.fileName() + " must be a whole number from 1 to " + max));
    return fallback;
  }

  private static Duration duration(
      EffectiveConfig config,
      ConfigKey key,
      Duration fallback,
      boolean zeroAllowed,
      List<Problem> problems) {
    String value = text(config, key);
    if (value == null) {
      return fallback;
    }
    try {
      Duration d = Duration.parse(value);
      if (!d.isNegative() && (zeroAllowed || !d.isZero())) {
        return d;
      }
    } catch (DateTimeParseException e) {
      // reported below
    }
    problems.add(
        problem(
            OfeCode.INVALID_DURATION,
            config,
            key,
            key.fileName()
                + " must be an ISO 8601 duration such as PT30S"
                + (zeroAllowed ? "" : ", greater than zero")));
    return fallback;
  }

  private static @Nullable String text(EffectiveConfig config, ConfigKey key) {
    Setting setting = config.get(key);
    if (setting == null || setting.value().isBlank()) {
      return null;
    }
    return setting.value().strip();
  }

  private static Problem problem(
      OfeCode code, EffectiveConfig config, ConfigKey key, String message) {
    Setting setting = config.get(key);
    return new Problem(code, setting == null ? "configuration" : setting.source(), message);
  }
}
