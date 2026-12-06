package org.openfitnessframework.off.engine.server.internal;

import io.javalin.Javalin;
import io.javalin.http.HttpStatus;
import java.util.Objects;
import org.openfitnessframework.off.engine.server.ManagementPortUnavailableException;

/**
 * The management port (PROJ-15 AC-9): a second, small Javalin instance that serves only {@code GET
 * /metrics} in the Prometheus text format. It is started only when metrics are on.
 */
public final class ManagementServer implements AutoCloseable {

  /** The path of the metrics. */
  public static final String PATH = "/metrics";

  /** Open connections the management port accepts. */
  static final int MAX_CONNECTIONS = 16;

  private final Javalin app;

  private ManagementServer(Javalin app) {
    this.app = app;
  }

  /**
   * Starts serving the metrics.
   *
   * @param host the address to bind
   * @param port the port, {@code 0} for any free port (tests)
   * @param metrics the metrics
   * @return the running server
   * @throws ManagementPortUnavailableException if the port cannot be bound, e.g. because it is in
   *     use (EC-4)
   */
  public static ManagementServer start(String host, int port, OfeMetrics metrics) {
    Objects.requireNonNull(metrics, "metrics");
    Javalin app =
        Javalin.create(cfg -> {
          cfg.startup.showJavalinBanner = false;
          cfg.startup.showOldJavalinVersionWarning = false;
          cfg.concurrency.useVirtualThreads = true;
          JettyLimits.apply(cfg, host, port, MAX_CONNECTIONS);
          cfg.http.prefer405over404 = true;
          cfg.routes.get(
              PATH,
              ctx ->
                  ctx.status(HttpStatus.OK)
                      .header("Cache-Control", "no-store")
                      .header("X-Content-Type-Options", "nosniff")
                      .contentType(OfeMetrics.CONTENT_TYPE)
                      .result(metrics.scrape()));
        });
    try {
      app.start();
    } catch (RuntimeException e) {
      try {
        app.stop();
      } catch (RuntimeException ignored) {
        // nothing was started
      }
      throw new ManagementPortUnavailableException(
          "the management port "
              + port
              + " on "
              + host
              + " cannot be bound (in use?); set metrics.port (OFE_METRICS_PORT) to a free port"
              + " or turn metrics off",
          e);
    }
    return new ManagementServer(app);
  }

  /**
   * The port the management server listens on.
   *
   * @return the port
   */
  public int port() {
    return app.port();
  }

  @Override
  public void close() {
    app.stop();
  }
}
