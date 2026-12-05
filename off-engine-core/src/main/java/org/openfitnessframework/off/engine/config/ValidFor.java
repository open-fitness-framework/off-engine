package org.openfitnessframework.off.engine.config;

import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;

/**
 * A positive ISO 8601 duration such as {@code P90D}, {@code P1Y} or {@code P1DT12H}. Years, months,
 * weeks and days are calendar units in UTC; hours, minutes and seconds are exact.
 *
 * @param text the duration as configured
 * @param period the date part (years, months, days; weeks as 7 days)
 * @param time the time part
 */
public record ValidFor(String text, Period period, Duration time) {

  private static final Pattern ISO_8601 =
      Pattern.compile(
          "P(?:(\\d{1,9})Y)?(?:(\\d{1,9})M)?(?:(\\d{1,9})W)?(?:(\\d{1,9})D)?"
              + "(?:T(?:(\\d{1,9})H)?(?:(\\d{1,9})M)?(?:(\\d{1,9})(?:[.,](\\d{1,9}))?S)?)?");

  /** Checks that no component is {@code null}. */
  public ValidFor {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(period, "period");
    Objects.requireNonNull(time, "time");
  }

  /**
   * Parses a duration.
   *
   * @param text the ISO 8601 duration
   * @param source where the value came from
   * @return the duration, or {@link OfeCode#INVALID_DURATION} if it is malformed, zero or negative
   */
  public static Checked<ValidFor> parse(String text, String source) {
    Matcher m = ISO_8601.matcher(text);
    if (text.equals("P") || text.endsWith("T") || !m.matches()) {
      return Checked.failed(
          OfeCode.INVALID_DURATION,
          source,
          "validFor must be a positive ISO 8601 duration such as P90D, P1Y or PT12H");
    }
    Period period =
        Period.of(
            number(m.group(1)),
            number(m.group(2)),
            Math.addExact(Math.multiplyExact(number(m.group(3)), 7), number(m.group(4))));
    String fraction = m.group(8);
    long nanos = fraction == null ? 0 : Long.parseLong((fraction + "00000000").substring(0, 9));
    Duration time =
        Duration.ofHours(number(m.group(5)))
            .plusMinutes(number(m.group(6)))
            .plusSeconds(number(m.group(7)))
            .plusNanos(nanos);
    if (period.isZero() && time.isZero()) {
      return Checked.failed(OfeCode.INVALID_DURATION, source, "validFor must be longer than zero");
    }
    return Checked.ok(new ValidFor(text, period, time));
  }

  /**
   * Adds the duration to an instant.
   *
   * @param start the start, e.g. {@code validFrom}
   * @return the end, e.g. {@code validUntil}
   */
  public Instant addTo(Instant start) {
    return start.atOffset(ZoneOffset.UTC).plus(period).plus(time).toInstant();
  }

  private static int number(String group) {
    return group == null ? 0 : Integer.parseInt(group);
  }
}
