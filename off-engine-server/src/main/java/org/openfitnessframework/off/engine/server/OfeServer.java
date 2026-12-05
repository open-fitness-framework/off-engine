package org.openfitnessframework.off.engine.server;

import io.javalin.Javalin;
import io.javalin.http.ContentType;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.engine.server.internal.DirectoryProbe;
import org.openfitnessframework.off.engine.server.internal.OpenApiDocument;

/**
 * The OFE's HTTP service ({@code ofe serve}).
 *
 * <p>Endpoints (all described in {@code openapi/openapi.yaml}):
 *
 * <ul>
 *   <li>{@code GET /livez}: 200 as long as the process serves requests;
 *   <li>{@code GET /readyz}: 200 if the data and job directories are writable, 503 otherwise,
 *       without details;
 *   <li>{@code GET /openapi.json}: the OpenAPI 3.1 document.
 * </ul>
 *
 * <p>Minimal endpoints for the CI test environment; PROJ-3 adds {@code /health} and its components,
 * PROJ-13 the job API.
 */
public final class OfeServer implements AutoCloseable {

  private static final String OK = "{\"status\":\"ok\"}";
  private static final String UNAVAILABLE = "{\"status\":\"unavailable\"}";

  private final Javalin app;

  private OfeServer(Javalin app) {
    this.app = app;
  }

  /**
   * Creates the data and job directories if possible and starts serving.
   *
   * <p>A directory that cannot be created does not stop the start: {@code /readyz} reports the
   * service as not ready until it is writable.
   *
   * @param config the configuration
   * @return the running server
   */
  public static OfeServer start(ServerConfig config) {
    Objects.requireNonNull(config, "config");
    List<DirectoryProbe> storage =
        List.of(
            DirectoryProbe.prepare(config.dataDirectory()),
            DirectoryProbe.prepare(config.jobDirectory()));
    String openApi = OpenApiDocument.json();
    Javalin app =
        Javalin.create(cfg -> {
          cfg.startup.showJavalinBanner = false;
          cfg.startup.showOldJavalinVersionWarning = false;
          cfg.jetty.host = config.host();
          cfg.jetty.port = config.port();
          cfg.routes.get("/livez", ctx -> json(ctx, HttpStatus.OK, OK));
          cfg.routes.get(
              "/readyz",
              ctx -> {
                boolean ready = storage.stream().allMatch(DirectoryProbe::isWritable);
                json(
                    ctx,
                    ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE,
                    ready ? OK : UNAVAILABLE);
              });
          cfg.routes.get("/openapi.json", ctx -> json(ctx, HttpStatus.OK, openApi));
        });
    app.start();
    return new OfeServer(app);
  }

  private static void json(Context ctx, HttpStatus status, String body) {
    ctx.status(status)
        .header("Cache-Control", "no-store")
        .contentType(ContentType.APPLICATION_JSON)
        .result(body);
  }

  /**
   * Returns the TCP port the server listens on (useful when started with port 0).
   *
   * @return the port
   */
  public int port() {
    return app.port();
  }

  /** Stops the server; requests in progress are finished first. */
  @Override
  public void close() {
    app.stop();
  }
}
