package org.openfitnessframework.off.engine.publish;

import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The waits between publication attempts (PROJ-17 AC-11, AC-17): growing waits ({@link #FIRST},
 * doubled after every attempt, at most {@link #MAX}), at least the OFC's {@code Retry-After}, and
 * never past the deadline: the last attempt happens at the deadline at the latest.
 */
public final class RetryPolicy {

  /** The wait after the first failed attempt. */
  public static final Duration FIRST = Duration.ofSeconds(1);

  /** The longest wait from the policy itself. */
  public static final Duration MAX = Duration.ofMinutes(10);

  private RetryPolicy() {}

  /**
   * The wait after a failed attempt without {@code Retry-After}.
   *
   * @param attempt the number of the failed attempt, from 1
   * @return 1 s, 2 s, 4 s, … at most {@link #MAX}
   */
  public static Duration backoff(int attempt) {
    int shift = Math.max(0, Math.min(attempt - 1, 20));
    Duration wait = FIRST.multipliedBy(1L << shift);
    return wait.compareTo(MAX) > 0 ? MAX : wait;
  }

  /**
   * The wait before the next attempt.
   *
   * @param attempt the number of the failed attempt, from 1
   * @param retryAfter the OFC's {@code Retry-After}, or {@code null}
   * @param now the current time
   * @param deadline the end of the retry period
   * @return the wait, or {@code null} when the deadline has passed (give up)
   */
  public static @Nullable Duration next(
      int attempt, @Nullable Duration retryAfter, Instant now, Instant deadline) {
    Duration left = Duration.between(now, deadline);
    if (left.isNegative() || left.isZero()) {
      return null;
    }
    Duration wait = backoff(attempt);
    if (retryAfter != null && retryAfter.compareTo(wait) > 0) {
      wait = retryAfter;
    }
    return wait.compareTo(left) > 0 ? left : wait;
  }
}
