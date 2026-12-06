package org.openfitnessframework.off.engine.server.internal;

import io.javalin.http.Context;
import io.javalin.router.Endpoint;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.slf4j.MDC;

/**
 * Request ids and {@code http.request} (PROJ-15 AC-5, AC-6, EC-1): a valid {@code X-Request-Id} (1
 * to 128 characters of {@code [A-Za-z0-9._-]}) is used, otherwise a new id is generated; the id is
 * on every log line of the request and is returned in the response's {@code X-Request-Id}.
 */
public final class RequestIds {

  /** The route of a request that matched no endpoint. */
  public static final String UNMATCHED = "(unmatched)";

  private static final String ATTRIBUTE = "ofe.requestId";

  private RequestIds() {}

  /**
   * Starts a request: picks its id, puts it into the log context and the response.
   *
   * @param ctx the request
   */
  public static void begin(Context ctx) {
    String given = ctx.header(LogContext.HEADER);
    String id =
        LogContext.isValidRequestId(given) && given != null ? given : LogContext.newRequestId();
    ctx.attribute(ATTRIBUTE, id);
    ctx.header(LogContext.HEADER, id);
    MDC.put(LogContext.REQUEST_ID, id);
  }

  /**
   * The id of a request.
   *
   * @param ctx the request
   * @return the id, or {@code null} before {@link #begin(Context)}
   */
  public static @Nullable String of(Context ctx) {
    return ctx.attribute(ATTRIBUTE);
  }

  /**
   * Ends a request: writes {@code http.request} (method, route template, status, duration) and
   * clears the log context.
   *
   * @param ctx the request
   * @param millis the duration in milliseconds, as Javalin measured it
   */
  public static void finished(Context ctx, @Nullable Float millis) {
    String id = of(ctx);
    if (id != null) {
      MDC.put(LogContext.REQUEST_ID, id);
    }
    try {
      OfeEvent.HTTP_REQUEST
          .line()
          .with("method", ctx.method().name())
          .with("route", route(ctx))
          .with("status", ctx.statusCode())
          .with("durationMs", millis == null ? 0 : Math.round(millis))
          .log();
    } finally {
      MDC.remove(LogContext.REQUEST_ID);
    }
  }

  /**
   * The route template of a request ({@code /v1/jobs/{id}}), never the concrete path.
   *
   * @param ctx the request
   * @return the template, or {@value #UNMATCHED}
   */
  public static String route(Context ctx) {
    try {
      Endpoint endpoint = ctx.endpoints().matchedHttpEndpoint();
      return endpoint == null ? UNMATCHED : endpoint.path;
    } catch (RuntimeException e) {
      return UNMATCHED;
    }
  }
}
