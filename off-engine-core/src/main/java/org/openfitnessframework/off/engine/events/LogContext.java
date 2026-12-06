package org.openfitnessframework.off.engine.events;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * The context fields of the current request or job (PROJ-15 AC-5): {@value #REQUEST_ID} and {@value
 * #JOB_ID}. Every line written while a context is open carries them; {@link #wrap(Runnable)}
 * carries them into the threads a job starts (downloads, checks, output readers).
 */
public final class LogContext {

  /** The context field with the request id. */
  public static final String REQUEST_ID = "requestId";

  /** The context field with the job id. */
  public static final String JOB_ID = "jobId";

  /** The HTTP header with the request id. */
  public static final String HEADER = "X-Request-Id";

  /** The largest request id taken from a header. */
  public static final int MAX_REQUEST_ID_LENGTH = 128;

  private static final Pattern REQUEST_ID_SHAPE =
      Pattern.compile("[A-Za-z0-9._-]{1," + MAX_REQUEST_ID_LENGTH + "}");

  private LogContext() {}

  /**
   * Whether a value may be used as request id: 1 to 128 characters of {@code [A-Za-z0-9._-]}.
   *
   * @param value the value, e.g. an {@code X-Request-Id} header
   * @return {@code true} if it may be used
   */
  public static boolean isValidRequestId(@Nullable String value) {
    return value != null && REQUEST_ID_SHAPE.matcher(value).matches();
  }

  /**
   * A new request id (a random UUID).
   *
   * @return the id
   */
  public static String newRequestId() {
    return UUID.randomUUID().toString();
  }

  /**
   * The request id of the current context.
   *
   * @return the id, or {@code null} outside a request
   */
  public static @Nullable String requestId() {
    return MDC.get(REQUEST_ID);
  }

  /**
   * The job id of the current context.
   *
   * @return the id, or {@code null} outside a job
   */
  public static @Nullable String jobId() {
    return MDC.get(JOB_ID);
  }

  /**
   * Opens a context on this thread; {@link Scope#close()} restores the previous one. A {@code null}
   * value leaves that field as it is.
   *
   * @param requestId the request id, or {@code null}
   * @param jobId the job id, or {@code null}
   * @return the scope to close
   */
  public static Scope open(@Nullable String requestId, @Nullable String jobId) {
    Map<String, String> previous = MDC.getCopyOfContextMap();
    if (requestId != null) {
      MDC.put(REQUEST_ID, requestId);
    }
    if (jobId != null) {
      MDC.put(JOB_ID, jobId);
    }
    return new Scope(previous);
  }

  /**
   * Runs a task in a context on this thread and restores the previous context afterwards.
   *
   * @param requestId the request id, or {@code null} to keep the current one
   * @param jobId the job id, or {@code null} to keep the current one
   * @param task the task
   */
  public static void within(@Nullable String requestId, @Nullable String jobId, Runnable task) {
    Scope scope = open(requestId, jobId);
    try {
      task.run();
    } finally {
      scope.close();
    }
  }

  /**
   * Carries the current context into a task run on another thread.
   *
   * @param task the task
   * @return the task running with this thread's context
   */
  public static Runnable wrap(Runnable task) {
    Map<String, String> context = MDC.getCopyOfContextMap();
    return () -> {
      Map<String, String> previous = MDC.getCopyOfContextMap();
      set(context);
      try {
        task.run();
      } finally {
        set(previous);
      }
    };
  }

  /**
   * Carries the current context into a task run on another thread.
   *
   * @param task the task
   * @param <T> the result type
   * @return the task running with this thread's context
   */
  public static <T> Callable<T> wrap(Callable<T> task) {
    Map<String, String> context = MDC.getCopyOfContextMap();
    return () -> {
      Map<String, String> previous = MDC.getCopyOfContextMap();
      set(context);
      try {
        return task.call();
      } finally {
        set(previous);
      }
    };
  }

  private static void set(@Nullable Map<String, String> context) {
    if (context == null) {
      MDC.clear();
    } else {
      MDC.setContextMap(context);
    }
  }

  /** An open context; closing it restores the previous one. */
  public static final class Scope implements AutoCloseable {

    private final @Nullable Map<String, String> previous;

    private Scope(@Nullable Map<String, String> previous) {
      this.previous = previous;
    }

    @Override
    public void close() {
      set(previous);
    }
  }
}
