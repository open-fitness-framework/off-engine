package org.openfitnessframework.off.engine.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * The metrics settings of {@code serve} (PROJ-15 AC-9, AC-10): off by default; when on, {@code
 * /metrics} is served on the management port, never on the API port.
 *
 * @param enabled whether metrics are served ({@code metrics.enabled})
 * @param port the management port ({@code metrics.port}, default {@value #DEFAULT_PORT}; {@code 0}
 *     for any free port in tests)
 * @param version the OFE's version for {@code ofe_build_info}
 * @param commit the Git commit for {@code ofe_build_info}
 * @param registryDigest the check registry's digest for {@code ofe_build_info}
 */
public record MetricsSetup(
    boolean enabled, int port, String version, String commit, String registryDigest) {

  /** The default management port. */
  public static final int DEFAULT_PORT = 9464;

  /** Checks the values. */
  public MetricsSetup {
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(commit, "commit");
    Objects.requireNonNull(registryDigest, "registryDigest");
    if (port < 0 || port > 65535) {
      throw new IllegalArgumentException("port must be from 0 to 65535");
    }
  }

  /**
   * Metrics off.
   *
   * @return the setup
   */
  public static MetricsSetup off() {
    return new MetricsSetup(false, DEFAULT_PORT, "dev", "unknown", "unknown");
  }

  /**
   * Reads {@code metrics.enabled} and {@code metrics.port}.
   *
   * @param config the merged configuration
   * @param apiPort the API port; the management port must differ from it
   * @param version the OFE's version
   * @param commit the Git commit
   * @param registryDigest the check registry's digest
   * @return the setup, or the problems ({@link OfeCode#INVALID_CONFIG})
   */
  public static Checked<MetricsSetup> from(
      EffectiveConfig config, int apiPort, String version, String commit, String registryDigest) {
    List<Problem> problems = new ArrayList<>();
    boolean enabled = false;
    Setting on = config.get(ConfigKey.METRICS_ENABLED);
    if (on != null && !on.value().isBlank()) {
      String value = on.value().strip().toLowerCase(Locale.ROOT);
      if (value.equals("true")) {
        enabled = true;
      } else if (!value.equals("false")) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG, on.source(), "metrics.enabled must be true or false"));
      }
    }
    int port = DEFAULT_PORT;
    Setting portSetting = config.get(ConfigKey.METRICS_PORT);
    if (portSetting != null && !portSetting.value().isBlank()) {
      try {
        port = Integer.parseInt(portSetting.value().strip());
      } catch (NumberFormatException e) {
        port = -1;
      }
      if (port < 1 || port > 65535) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                portSetting.source(),
                "metrics.port must be a whole number from 1 to 65535"));
        port = DEFAULT_PORT;
      }
    }
    if (enabled && port == apiPort) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              portSetting == null ? "configuration" : portSetting.source(),
              "metrics.port must differ from the API port " + apiPort));
    }
    if (!problems.isEmpty()) {
      return Checked.failed(problems);
    }
    return Checked.ok(new MetricsSetup(enabled, port, version, commit, registryDigest));
  }
}
