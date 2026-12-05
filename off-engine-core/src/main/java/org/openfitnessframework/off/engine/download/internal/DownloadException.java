package org.openfitnessframework.off.engine.download.internal;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;

/**
 * A failed download step. The message names the URL only as scheme, host and path and never
 * contains a response body or a resolved address.
 */
public final class DownloadException extends Exception {

  private static final long serialVersionUID = 1L;

  /** The code the order is rejected with. */
  private final OfeCode code;

  /** Whether the request may be tried again. */
  private final boolean retryable;

  /** The delay the server asked for, or {@code null}. */
  private final transient @Nullable Duration retryAfter;

  /**
   * Creates the exception.
   *
   * @param code the code the order is rejected with
   * @param message the safe message
   * @param retryable whether the request may be tried again
   * @param retryAfter the delay the server asked for, or {@code null}
   */
  public DownloadException(
      OfeCode code, String message, boolean retryable, @Nullable Duration retryAfter) {
    super(message, null, false, false);
    this.code = code;
    this.retryable = retryable;
    this.retryAfter = retryAfter;
  }

  /**
   * A failure that is not retried.
   *
   * @param code the code
   * @param message the safe message
   * @return the exception
   */
  public static DownloadException of(OfeCode code, String message) {
    return new DownloadException(code, message, false, null);
  }

  /**
   * The code the order is rejected with.
   *
   * @return the code
   */
  public OfeCode code() {
    return code;
  }

  /**
   * Whether the request may be tried again.
   *
   * @return {@code true} for connection errors, timeouts and HTTP 502, 503, 504
   */
  public boolean retryable() {
    return retryable;
  }

  /**
   * The delay the server asked for ({@code Retry-After}).
   *
   * @return the delay, or {@code null}
   */
  public @Nullable Duration retryAfter() {
    return retryAfter;
  }

  @Override
  public String getMessage() {
    String message = super.getMessage();
    return message == null ? "" : message;
  }
}
