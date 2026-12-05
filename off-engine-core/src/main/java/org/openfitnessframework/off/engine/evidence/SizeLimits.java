package org.openfitnessframework.off.engine.evidence;

import java.util.ArrayList;
import java.util.List;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * The size limits of reports, details and evidence (PROJ-8), all in bytes and positive.
 *
 * @param reportBytes the largest signed report (the compact JWS)
 * @param detailsBytes the largest {@code details} of one record, measured as JCS bytes
 * @param evidenceFileBytes the largest evidence file
 * @param evidenceBytesPerReport the largest total of the distinct evidence files of one report
 */
public record SizeLimits(
    long reportBytes, long detailsBytes, long evidenceFileBytes, long evidenceBytesPerReport) {

  /** 1 MiB per signed report. */
  public static final long DEFAULT_REPORT_BYTES = 1L << 20;

  /** 64 KiB of {@code details} per record. */
  public static final long DEFAULT_DETAILS_BYTES = 64L << 10;

  /** 16 MiB per evidence file (off-core's {@code maxArtifactBytes}). */
  public static final long DEFAULT_EVIDENCE_FILE_BYTES = 16L << 20;

  /** 256 MiB of evidence files per report (off-core's {@code maxTotalResolvedBytes}). */
  public static final long DEFAULT_EVIDENCE_BYTES_PER_REPORT = 256L << 20;

  /** Source named for limits that are not configured. */
  public static final String DEFAULT_SOURCE = "default";

  /** The largest accepted report and details limit (a Java array). */
  public static final long MAX_IN_MEMORY_LIMIT = Integer.MAX_VALUE - 8;

  /** The four limit settings, in the order {@code ofe config show} lists them. */
  public static final List<ConfigKey> KEYS =
      List.of(
          ConfigKey.MAX_REPORT_BYTES,
          ConfigKey.MAX_DETAILS_BYTES,
          ConfigKey.MAX_EVIDENCE_FILE_BYTES,
          ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT);

  /**
   * Checks the values.
   *
   * @throws IllegalArgumentException if a value is not positive, or the report or details limit is
   *     above {@link #MAX_IN_MEMORY_LIMIT}
   */
  public SizeLimits {
    if (reportBytes < 1
        || detailsBytes < 1
        || evidenceFileBytes < 1
        || evidenceBytesPerReport < 1) {
      throw new IllegalArgumentException("size limits must be positive");
    }
    if (reportBytes > MAX_IN_MEMORY_LIMIT || detailsBytes > MAX_IN_MEMORY_LIMIT) {
      throw new IllegalArgumentException(
          "the report and details limits must not exceed " + MAX_IN_MEMORY_LIMIT);
    }
  }

  /**
   * The defaults: 1 MiB, 64 KiB, 16 MiB and 256 MiB.
   *
   * @return the limits
   */
  public static SizeLimits defaults() {
    return new SizeLimits(
        DEFAULT_REPORT_BYTES,
        DEFAULT_DETAILS_BYTES,
        DEFAULT_EVIDENCE_FILE_BYTES,
        DEFAULT_EVIDENCE_BYTES_PER_REPORT);
  }

  /**
   * The effective value of every limit with its source; unset limits show their default with source
   * {@value #DEFAULT_SOURCE}.
   *
   * @param config the merged configuration
   * @return one setting per limit, in the order of {@link #KEYS}
   */
  public static List<Setting> effectiveSettings(EffectiveConfig config) {
    List<Setting> settings = new ArrayList<>();
    for (ConfigKey key : KEYS) {
      Setting setting = config.get(key);
      settings.add(
          setting != null
              ? setting
              : new Setting(key, Long.toString(defaultOf(key)), DEFAULT_SOURCE));
    }
    return settings;
  }

  /**
   * Reads the four limits; unset limits take the defaults.
   *
   * @param config the merged configuration
   * @return the limits, or every invalid value ({@link OfeCode#INVALID_CONFIG})
   */
  public static Checked<SizeLimits> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    long[] values = new long[KEYS.size()];
    for (int i = 0; i < KEYS.size(); i++) {
      ConfigKey key = KEYS.get(i);
      Setting setting = config.get(key);
      long max = i < 2 ? MAX_IN_MEMORY_LIMIT : Long.MAX_VALUE;
      if (setting == null) {
        values[i] = defaultOf(key);
        continue;
      }
      long value;
      try {
        value = Long.parseLong(setting.value().strip());
      } catch (NumberFormatException e) {
        value = 0;
      }
      if (value < 1 || value > max) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                setting.source(),
                key.fileName() + " must be a whole number of bytes from 1 to " + max));
      }
      values[i] = value;
    }
    return problems.isEmpty()
        ? Checked.ok(new SizeLimits(values[0], values[1], values[2], values[3]))
        : Checked.failed(problems);
  }

  private static long defaultOf(ConfigKey key) {
    return switch (key) {
      case MAX_REPORT_BYTES -> DEFAULT_REPORT_BYTES;
      case MAX_DETAILS_BYTES -> DEFAULT_DETAILS_BYTES;
      case MAX_EVIDENCE_FILE_BYTES -> DEFAULT_EVIDENCE_FILE_BYTES;
      default -> DEFAULT_EVIDENCE_BYTES_PER_REPORT;
    };
  }
}
