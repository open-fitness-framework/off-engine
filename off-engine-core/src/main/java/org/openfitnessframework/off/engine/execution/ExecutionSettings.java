package org.openfitnessframework.off.engine.execution;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * How checks are executed.
 *
 * @param parallelism the largest number of checks running at the same time, at least 1
 * @param timeout the deadline of one statement after its check starts, positive
 */
public record ExecutionSettings(int parallelism, Duration timeout) {

  /** The default deadline of one statement: 10 minutes. */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);

  /** The largest accepted parallelism. */
  public static final int MAX_PARALLELISM = 1024;

  /**
   * Checks the values.
   *
   * @throws IllegalArgumentException if {@code parallelism} is not 1 … {@value #MAX_PARALLELISM} or
   *     {@code timeout} is not positive
   */
  public ExecutionSettings {
    Objects.requireNonNull(timeout, "timeout");
    if (parallelism < 1 || parallelism > MAX_PARALLELISM) {
      throw new IllegalArgumentException("parallelism must be 1 … " + MAX_PARALLELISM);
    }
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("timeout must be positive");
    }
  }

  /**
   * The defaults: the number of CPU cores (at least 1) and 10 minutes.
   *
   * @return the settings
   */
  public static ExecutionSettings defaults() {
    return new ExecutionSettings(defaultParallelism(), DEFAULT_TIMEOUT);
  }

  private static int defaultParallelism() {
    return Math.min(MAX_PARALLELISM, Math.max(1, Runtime.getRuntime().availableProcessors()));
  }

  /**
   * Reads {@code checkParallelism} and {@code checkTimeout} (an ISO 8601 duration such as {@code
   * PT10M}) from the configuration; unset values take the defaults.
   *
   * @param config the merged configuration
   * @return the settings, or every invalid value ({@link OfeCode#INVALID_CONFIG})
   */
  public static Checked<ExecutionSettings> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    int parallelism = defaultParallelism();
    Duration timeout = DEFAULT_TIMEOUT;
    Setting parallelismSetting = config.get(ConfigKey.CHECK_PARALLELISM);
    if (parallelismSetting != null) {
      try {
        parallelism = Integer.parseInt(parallelismSetting.value().strip());
      } catch (NumberFormatException e) {
        parallelism = 0;
      }
      if (parallelism < 1 || parallelism > MAX_PARALLELISM) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                parallelismSetting.source(),
                ConfigKey.CHECK_PARALLELISM.fileName()
                    + " must be a whole number from 1 to "
                    + MAX_PARALLELISM));
      }
    }
    Setting timeoutSetting = config.get(ConfigKey.CHECK_TIMEOUT);
    if (timeoutSetting != null) {
      try {
        timeout = Duration.parse(timeoutSetting.value().strip());
      } catch (DateTimeParseException e) {
        timeout = Duration.ZERO;
      }
      if (timeout.isNegative() || timeout.isZero()) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                timeoutSetting.source(),
                ConfigKey.CHECK_TIMEOUT.fileName()
                    + " must be a positive ISO 8601 duration such as PT10M"));
      }
    }
    return problems.isEmpty()
        ? Checked.ok(new ExecutionSettings(parallelism, timeout))
        : Checked.failed(problems);
  }
}
