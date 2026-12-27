package org.openfitnessframework.off.engine.server;

import io.javalin.Javalin;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.Publisher;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.server.internal.ArtifactSetPublishing;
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
import org.openfitnessframework.off.engine.server.internal.ManagementServer;
import org.openfitnessframework.off.engine.server.internal.OfeMetrics;
import org.openfitnessframework.off.engine.server.internal.OpenApiDocument;
import org.openfitnessframework.off.engine.server.internal.Publications;
import org.openfitnessframework.off.engine.server.internal.ReportStore;
import org.openfitnessframework.off.engine.server.internal.ServiceRoutes;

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

  private final Javalin app;
  private final JobService jobs;
  private final ServiceSettings settings;
  private final @Nullable RemoteChecks runner;
  private final @Nullable OfeMetrics metrics;
  private final @Nullable ManagementServer management;
  private final @Nullable Publications publications;
  private final @Nullable ArtifactSetPublishing artifacts;
  private boolean closed;

  private OfeServer(
      Javalin app,
      JobService jobs,
      ServiceSettings settings,
      @Nullable RemoteChecks runner,
      @Nullable OfeMetrics metrics,
      @Nullable ManagementServer management,
      @Nullable Publications publications,
      @Nullable ArtifactSetPublishing artifacts) {
    this.publications = publications;
    this.artifacts = artifacts;
    this.app = app;
    this.jobs = jobs;
    this.settings = settings;
    this.runner = runner;
    this.metrics = metrics;
    this.management = management;
  }

  /**
   * Creates the data and job directories if possible and starts serving. With a gateway, its JWKS
   * is fetched in the background; until it arrives, job endpoints answer {@code 503}.
   *
   * <p>A directory that cannot be created does not stop the start: {@code /readyz} reports the
   * service as not ready until it is writable.
   *
   * <p>With metrics on, the management port is bound first; if it is in use, nothing starts
   * (PROJ-15 EC-4).
   *
   * @param config the bind address, port and directories
   * @param setup the settings, engine, issuer JWKS and paths
   * @return the running server
   * @throws ManagementPortUnavailableException if the management port cannot be bound
   */
  public static OfeServer start(ServerConfig config, ServiceSetup setup) {
    ServiceSettings.Gateway gateway = setup.settings().gateway();
    return start(
        config,
        setup,
        new EngineJobRunner(setup.engine()),
        UUID::randomUUID,
        gateway == null
            ? null
            : GatewayJwks.http(gateway.jwksUrl(), gateway.caCertificates(), setup.clock()));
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
    PublishSettings publish = setup.publish();
    Publications publications =
        publish == null
            ? null
            : new Publications(
                new Publisher(publish, setup.clock()), config.dataDirectory(), setup.clock());
    ArtifactSet artifactSet = setup.artifacts();
    ArtifactSetPublishing artifacts =
        publications == null || artifactSet == null
            ? null
            : new ArtifactSetPublishing(publications.publisher(), artifactSet, setup.clock());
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
                settings.jobRetention()),
            publications);
    ServiceRoutes.Authenticator auth;
    ServiceSettings.Gateway gateway = settings.gateway();
    GatewayJwks gatewayKeys = null;
    if (gateway == null) {
      auth = (authorization, forwardedFor) -> GatewayTokens.Caller.LOCAL;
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
                    gatewayKeys,
                    publications,
                    artifacts)),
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
    OfeMetrics metrics = null;
    ManagementServer management = null;
    MetricsSetup metricsSetup = setup.metrics();
    if (metricsSetup.enabled()) {
      RemoteChecks remote = setup.runner();
      metrics =
          new OfeMetrics(
              new OfeMetrics.BuildInfo(
                  metricsSetup.version(), metricsSetup.commit(), metricsSetup.registryDigest()),
              jobs::queued,
              jobs::running,
              () -> remote != null && remote.isReady(),
              publications == null ? () -> 0 : publications::pending,
              true);
      management = ManagementServer.start(config.host(), metricsSetup.port(), metrics);
      metrics.listen();
    }
    Javalin app =
        Javalin.create(cfg -> {
          cfg.startup.showJavalinBanner = false;
          cfg.startup.showOldJavalinVersionWarning = false;
          cfg.concurrency.useVirtualThreads = true;
          JettyLimits.apply(cfg, config.host(), config.port(), JettyLimits.MAX_CONNECTIONS);
          routes.register(cfg);
        });
    try {
      app.start();
    } catch (RuntimeException e) {
      if (metrics != null) {
        metrics.close();
      }
      if (management != null) {
        management.close();
      }
      if (publications != null) {
        publications.close();
      }
      throw e;
    }
    base[0] =
        settings.publicBaseUrl() != null
            ? settings.publicBaseUrl().toString()
            : "http://" + urlHost(config.host()) + ":" + app.port() + "/";
    jobs.start();
    if (publications != null && publish != null) {
      int resumed = publications.resume();
      OfeEvent.PUBLISH_CONFIGURED
          .line()
          .with("ofc", publish.baseUrl().toString())
          .with("retryForSeconds", publish.retryFor().toSeconds())
          .with("parallelism", publish.parallelism())
          .with("resumed", resumed)
          .log();
    }
    if (artifacts != null) {
      // PROJ-18 AC-7: in the background; nothing waits for it or depends on it
      artifacts.start();
    }
    OfeEvent.SERVICE_STARTED
        .line()
        .with("service", "serve")
        .with("version", setup.health().version())
        .with("host", config.host())
        .with("port", app.port())
        .with("gateway", gateway != null)
        .with("checksRunner", settings.checksRunner())
        .withNumber("metricsPort", management == null ? null : (long) management.port())
        .log();
    return new OfeServer(
        app, jobs, settings, setup.runner(), metrics, management, publications, artifacts);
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
   * The management port, when metrics are on.
   *
   * @return the port, or {@code -1} with metrics off
   */
  public int managementPort() {
    return management == null ? -1 : management.port();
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
    if (artifacts != null) {
      artifacts.close();
    }
    if (publications != null) {
      // pending publications keep their records and resume after the next start (EC-5)
      publications.close();
    }
    if (runner != null) {
      runner.close();
    }
    app.stop();
    if (management != null) {
      management.close();
    }
    if (metrics != null) {
      metrics.close();
    }
    OfeEvent.SERVICE_STOPPED.line().with("service", "serve").log();
  }
}
