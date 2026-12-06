package org.openfitnessframework.off.engine.server;

import io.javalin.Javalin;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.server.internal.DirectoryProbe;
import org.openfitnessframework.off.engine.server.internal.EngineJobRunner;
import org.openfitnessframework.off.engine.server.internal.EvidenceFiles;
import org.openfitnessframework.off.engine.server.internal.GatewayJwks;
import org.openfitnessframework.off.engine.server.internal.GatewayTokens;
import org.openfitnessframework.off.engine.server.internal.HealthChecks;
import org.openfitnessframework.off.engine.server.internal.HealthComponents;
import org.openfitnessframework.off.engine.server.internal.HealthEndpoints;
import org.openfitnessframework.off.engine.server.internal.HealthToken;
import org.openfitnessframework.off.engine.server.internal.JettyLimits;
import org.openfitnessframework.off.engine.server.internal.JobRunner;
import org.openfitnessframework.off.engine.server.internal.JobService;
import org.openfitnessframework.off.engine.server.internal.OpenApiDocument;
import org.openfitnessframework.off.engine.server.internal.ReportStore;
import org.openfitnessframework.off.engine.server.internal.ServiceRoutes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The OFE's HTTP service ({@code ofe serve}, PROJ-13).
 *
 * <p>Endpoints (all described in {@code openapi/openapi.yaml}, served at {@code /openapi.json}):
 *
 * <ul>
 *   <li>the job API: {@code POST /v1/jobs}, {@code GET /v1/jobs}, {@code GET|DELETE /v1/jobs/{id}},
 *       {@code GET /v1/jobs/{id}/report}; with a gateway every request needs its bearer token,
 *       without one the service binds to loopback and every request runs as subject {@value
 *       ServiceSettings#LOCAL_SUBJECT};
 *   <li>the issuer's JWKS at {@code /.well-known/jwks.json} and, when the issuer lies under {@code
 *       publicBaseUrl}, at the issuer's path;
 *   <li>the evidence files at the path of {@code evidenceBaseUrl} when it lies under {@code
 *       publicBaseUrl};
 *   <li>{@code /livez}, {@code /readyz} (every critical health component up: signing key, storage
 *       and, with {@code checks.runner=remote}, the check runner), {@code /health} (every
 *       configured component, only with the health token, PROJ-3) and {@code /openapi.json}.
 * </ul>
 */
public final class OfeServer implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(OfeServer.class);

  private final Javalin app;
  private final JobService jobs;
  private final ServiceSettings settings;
  private final @Nullable RemoteChecks runner;
  private boolean closed;

  private OfeServer(
      Javalin app, JobService jobs, ServiceSettings settings, @Nullable RemoteChecks runner) {
    this.app = app;
    this.jobs = jobs;
    this.settings = settings;
    this.runner = runner;
  }

  /**
   * Creates the data and job directories if possible and starts serving. With a gateway, its JWKS
   * is fetched in the background; until it arrives, job endpoints answer {@code 503}.
   *
   * <p>A directory that cannot be created does not stop the start: {@code /readyz} reports the
   * service as not ready until it is writable.
   *
   * @param config the bind address, port and directories
   * @param setup the settings, engine, issuer JWKS and paths
   * @return the running server
   */
  public static OfeServer start(ServerConfig config, ServiceSetup setup) {
    ServiceSettings.Gateway gateway = setup.settings().gateway();
    return start(
        config,
        setup,
        new EngineJobRunner(setup.engine()),
        UUID::randomUUID,
        gateway == null ? null : GatewayJwks.http(gateway.jwksUrl(), setup.clock()));
  }

  /**
   * Starts the service with the given engine calls, job ids and gateway JWKS (for tests).
   *
   * @param config the bind address, port and directories
   * @param setup the settings, issuer JWKS and paths
   * @param runner the engine calls
   * @param ids the job id generator
   * @param jwks the gateway JWKS cache; required with a gateway
   * @return the running server
   */
  static OfeServer start(
      ServerConfig config,
      ServiceSetup setup,
      JobRunner runner,
      Supplier<UUID> ids,
      @Nullable GatewayJwks jwks) {
    Objects.requireNonNull(config, "config");
    Objects.requireNonNull(setup, "setup");
    ServiceSettings settings = setup.settings();
    List<DirectoryProbe> storage =
        List.of(
            DirectoryProbe.prepare(config.dataDirectory()),
            DirectoryProbe.prepare(config.jobDirectory()));
    JobService jobs =
        new JobService(
            runner,
            new ReportStore(config.dataDirectory()),
            config.jobDirectory(),
            setup.clock(),
            ids,
            new JobService.Limits(
                settings.jobQueueSize(),
                settings.jobWorkers(),
                settings.jobsPerSubject(),
                settings.jobRetention()));
    ServiceRoutes.Authenticator auth;
    ServiceSettings.Gateway gateway = settings.gateway();
    GatewayJwks gatewayKeys = null;
    if (gateway == null) {
      auth = authorization -> GatewayTokens.Caller.LOCAL;
    } else {
      GatewayJwks keys = Objects.requireNonNull(jwks, "jwks");
      gatewayKeys = keys;
      keys.refreshInBackground();
      auth = new GatewayTokens(gateway, keys, setup.clock())::authenticate;
    }
    HealthSetup health = setup.health();
    HealthEndpoints healthEndpoints =
        new HealthEndpoints(
            new HealthChecks(
                HealthComponents.of(
                    setup.health().signingKey(),
                    setup.issuerJwks(),
                    storage.get(0),
                    storage.get(1),
                    setup.runner(),
                    gatewayKeys)),
            new HealthToken(health.token()),
            health.version(),
            health.commit(),
            settings.checksRunner());
    String[] base = new String[1];
    ServiceRoutes routes =
        new ServiceRoutes(
            jobs,
            auth,
            () -> base[0],
            setup.paths(),
            setup.issuerJwks().getBytes(java.nio.charset.StandardCharsets.UTF_8),
            OpenApiDocument.json(),
            healthEndpoints,
            new EvidenceFiles(EvidenceStore.inDataDirectory(config.dataDirectory()).directory()),
            config.jobDirectory());
    Javalin app =
        Javalin.create(cfg -> {
          cfg.startup.showJavalinBanner = false;
          cfg.startup.showOldJavalinVersionWarning = false;
          cfg.concurrency.useVirtualThreads = true;
          JettyLimits.apply(cfg, config.host(), config.port(), JettyLimits.MAX_CONNECTIONS);
          routes.register(cfg);
        });
    app.start();
    base[0] =
        settings.publicBaseUrl() != null
            ? settings.publicBaseUrl().toString()
            : "http://" + urlHost(config.host()) + ":" + app.port() + "/";
    jobs.start();
    LOG.info(
        "service.started: {}:{}, {}, public base {}",
        config.host(),
        app.port(),
        gateway == null ? "no gateway (subject local)" : "gateway " + gateway.issuer(),
        base[0]);
    return new OfeServer(app, jobs, settings, setup.runner());
  }

  private static String urlHost(String host) {
    return host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
  }

  /**
   * Returns the TCP port the server listens on (useful when started with port 0).
   *
   * @return the port
   */
  public int port() {
    return app.port();
  }

  /**
   * The routes Javalin registered, as {@code METHOD path} (for the OpenAPI test).
   *
   * @return the routes
   */
  List<String> routes() {
    return app.unsafe.internalRouter.allHttpHandlers().stream()
        .map(p -> p.endpoint)
        .filter(e -> e.method.isHttpMethod())
        .map(e -> e.method.name() + " " + e.path)
        .toList();
  }

  /**
   * Stops the service gracefully: new jobs are refused with {@code 503}, queued jobs are cancelled,
   * running jobs get the grace period ({@link ServiceSettings#shutdownGracePeriod()}), the rest are
   * cancelled; then the HTTP server stops.
   */
  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    jobs.shutdown(settings.shutdownGracePeriod());
    if (runner != null) {
      runner.close();
    }
    app.stop();
    LOG.info("service.stopped");
  }
}
