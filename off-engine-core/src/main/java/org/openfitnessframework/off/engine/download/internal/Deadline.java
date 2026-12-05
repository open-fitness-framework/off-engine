package org.openfitnessframework.off.engine.download.internal;

import java.time.Duration;

/** The time limit of all downloads of one order, on a monotonic clock. */
public final class Deadline {

  private final long endNanos;

  private Deadline(long endNanos) {
    this.endNanos = endNanos;
  }

  /**
   * A deadline the given time from now.
   *
   * @param limit the time limit
   * @return the deadline
   */
  public static Deadline after(Duration limit) {
    long now = System.nanoTime();
    long nanos = limit.compareTo(Duration.ofDays(365)) > 0 ? Long.MAX_VALUE / 4 : limit.toNanos();
    return new Deadline(now + nanos);
  }

  /**
   * The time left, never negative.
   *
   * @return the remaining time
   */
  public Duration remaining() {
    long left = endNanos - System.nanoTime();
    return left <= 0 ? Duration.ZERO : Duration.ofNanos(left);
  }

  /**
   * Whether the deadline has passed.
   *
   * @return {@code true} if no time is left
   */
  public boolean passed() {
    return endNanos - System.nanoTime() <= 0;
  }

  /**
   * Whether the time left is shorter than an operation's own timeout, so that a timeout of the
   * operation means the deadline passed.
   *
   * @param limit the timeout of the operation
   * @return {@code true} if the deadline comes first
   */
  public boolean bounds(Duration limit) {
    return remaining().compareTo(limit) < 0;
  }

  /**
   * A socket timeout in milliseconds: the smaller of the limit and the time left, at least 1.
   *
   * @param limit the timeout of the operation
   * @return the timeout in milliseconds
   */
  public int timeoutMillis(Duration limit) {
    long left = (remaining().toNanos() + 999_999) / 1_000_000; // rounded up
    long wanted = Math.min(limit.toMillis(), left);
    return (int) Math.max(1, Math.min(Integer.MAX_VALUE, wanted));
  }
}
