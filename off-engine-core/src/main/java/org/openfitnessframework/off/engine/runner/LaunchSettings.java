package org.openfitnessframework.off.engine.runner;

import java.util.ArrayList;
import java.util.List;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.evidence.SizeLimits;

/**
 * The resource limits of external check processes on Linux (PROJ-11 AC-16). The CPU time limit is
 * not a setting: it is the statement's deadline in seconds, rounded up. On Windows and macOS only
 * the deadline applies.
 *
 * @param maxMemoryBytes the address space limit ({@code RLIMIT_AS}) in bytes, at least 1 MiB
 * @param maxProcesses the number of processes and threads the check may start ({@code
 *     RLIMIT_NPROC}, counted on top of the tasks its user already runs), at least 1
 * @param maxFileBytes the largest file the check may write ({@code RLIMIT_FSIZE}): the configured
 *     per-file evidence limit, at least 1
 */
public record LaunchSettings(long maxMemoryBytes, int maxProcesses, long maxFileBytes) {

  /** The default address space limit: 2 GiB. */
  public static final long DEFAULT_MAX_MEMORY_BYTES = 2L << 30;

  /** The default number of processes: 64. */
  public static final int DEFAULT_MAX_PROCESSES = 64;

  /** The smallest accepted address space limit: 1 MiB. */
  public static final long MIN_MEMORY_BYTES = 1L << 20;

  /** The largest accepted process limit. */
  public static final int MAX_PROCESSES = 65_536;

  /**
   * Checks the values.
   *
   * @throws IllegalArgumentException if a value is out of range
   */
  public LaunchSettings {
    if (maxMemoryBytes < MIN_MEMORY_BYTES) {
      throw new IllegalArgumentException("maxMemoryBytes must be at least " + MIN_MEMORY_BYTES);
    }
    if (maxProcesses < 1 || maxProcesses > MAX_PROCESSES) {
      throw new IllegalArgumentException("maxProcesses must be 1 … " + MAX_PROCESSES);
    }
    if (maxFileBytes < 1) {
      throw new IllegalArgumentException("maxFileBytes must be positive");
    }
  }

  /**
   * The defaults: 2 GiB, 64 processes and the default per-file evidence limit (16 MiB).
   *
   * @return the settings
   */
  public static LaunchSettings defaults() {
    return new LaunchSettings(
        DEFAULT_MAX_MEMORY_BYTES, DEFAULT_MAX_PROCESSES, SizeLimits.DEFAULT_EVIDENCE_FILE_BYTES);
  }

  /**
   * Reads {@code externalCheckMaxMemoryBytes}, {@code externalCheckMaxProcesses} and {@code
   * maxEvidenceFileBytes}; unset values take the defaults.
   *
   * @param config the merged configuration
   * @return the settings, or every invalid value ({@link OfeCode#INVALID_CONFIG})
   */
  public static Checked<LaunchSettings> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    long memory =
        number(
            config,
            ConfigKey.EXTERNAL_CHECK_MAX_MEMORY_BYTES,
            DEFAULT_MAX_MEMORY_BYTES,
            MIN_MEMORY_BYTES,
            Long.MAX_VALUE,
            problems);
    long processes =
        number(
            config,
            ConfigKey.EXTERNAL_CHECK_MAX_PROCESSES,
            DEFAULT_MAX_PROCESSES,
            1,
            MAX_PROCESSES,
            problems);
    Checked<SizeLimits> limits = SizeLimits.from(config);
    problems.addAll(limits.problems());
    return problems.isEmpty()
        ? Checked.ok(
            new LaunchSettings(memory, (int) processes, limits.value().evidenceFileBytes()))
        : Checked.failed(problems);
  }

  private static long number(
      EffectiveConfig config,
      ConfigKey key,
      long fallback,
      long min,
      long max,
      List<Problem> problems) {
    Setting setting = config.get(key);
    if (setting == null) {
      return fallback;
    }
    long value;
    try {
      value = Long.parseLong(setting.value().strip());
    } catch (NumberFormatException e) {
      value = min - 1;
    }
    if (value < min || value > max) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              setting.source(),
              key.fileName() + " must be a whole number from " + min + " to " + max));
      return fallback;
    }
    return value;
  }
}
