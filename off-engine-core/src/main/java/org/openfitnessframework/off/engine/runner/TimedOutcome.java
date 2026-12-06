package org.openfitnessframework.off.engine.runner;

import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The raw outcome of one statement with the run time of its check (PROJ-15 AC-13, AC-14).
 *
 * @param outcome the raw outcome
 * @param runTime how long the check ran, or {@code null} when it is not known (e.g. a run time the
 *     check runner reported that is missing or not plausible, EC-5)
 */
public record TimedOutcome(LaunchOutcome outcome, @Nullable Duration runTime) {

  /** Checks the outcome and the run time. */
  public TimedOutcome {
    Objects.requireNonNull(outcome, "outcome");
    if (runTime != null && runTime.isNegative()) {
      throw new IllegalArgumentException("a run time is never negative");
    }
  }

  /**
   * An outcome without a known run time.
   *
   * @param outcome the raw outcome
   * @return the timed outcome
   */
  public static TimedOutcome untimed(LaunchOutcome outcome) {
    return new TimedOutcome(outcome, null);
  }
}
