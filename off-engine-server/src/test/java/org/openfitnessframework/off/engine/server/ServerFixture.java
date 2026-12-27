package org.openfitnessframework.off.engine.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA_CHECK;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.server.internal.EngineJobRunner;
import org.openfitnessframework.off.engine.server.internal.GatewayJwks;
import org.openfitnessframework.off.engine.server.internal.JobRunner;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A service with a real engine for tests: the issuer and signing key of {@link AssessFixture}
 * (generated at test time), one test check for the schema definition whose run can be held with
 * {@link #hold()}, and an HTTPS server with the data (test CA generated at test time).
 */
final class ServerFixture implements AutoCloseable {

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final byte[] BUILDINGS = "id,height\n1,10\n".getBytes(UTF_8);
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  final Path root;
  final AssessFixture assess;
  final TestHttpsServer data;
  final AtomicInteger checkRuns = new AtomicInteger();
  final AtomicInteger interrupted = new AtomicInteger();
  private volatile @Nullable CountDownLatch gate;
  private volatile @Nullable CountDownLatch started;
  private @Nullable OfeServer server;

  /** The health setup of the next start (PROJ-3); none means no token. */
  @Nullable HealthSetup health;

  /** The metrics setup of the next start (PROJ-15); none means metrics off. */
  @Nullable MetricsSetup metrics;

  /** The publishing setup of the next start (PROJ-17); none means publishing off. */
  @Nullable PublishSettings publish;

  @Nullable ArtifactSet artifacts;

  ServerFixture(Path root) throws IOException {
    this.root = root;
    this.assess = new AssessFixture(Files.createDirectories(root.resolve("fixture")));
    this.data = new TestHttpsServer();
    data.ok("/data/buildings.csv", BUILDINGS);
  }

  /** Holds every check run until {@link #release()}; returns a latch that opens when one runs. */
  CountDownLatch hold() {
    gate = new CountDownLatch(1);
    CountDownLatch running = new CountDownLatch(1);
    started = running;
    return running;
  }

  void release() {
    CountDownLatch g = gate;
    if (g != null) {
      g.countDown();
    }
  }

  TestCheck check() {
    return new TestCheck(
        SCHEMA_CHECK,
        "1.0.0",
        c -> {
          checkRuns.incrementAndGet();
          CountDownLatch s = started;
          if (s != null) {
            s.countDown();
          }
          CountDownLatch g = gate;
          if (g != null) {
            try {
              g.await();
            } catch (InterruptedException e) {
              interrupted.incrementAndGet();
              throw e;
            }
          }
          return CheckResult.test(Outcome.PASSED);
        },
        SCHEMA);
  }

  Map<ConfigKey, String> downloadConfig() {
    Map<ConfigKey, String> config = new EnumMap<>(ConfigKey.class);
    config.put(ConfigKey.DOWNLOAD_ALLOWLIST, "localhost");
    config.put(ConfigKey.DOWNLOAD_CA_FILE, TestTls.get().caPem().toString());
    return config;
  }

  OffEngine engine() {
    return assess.engine(List.of(check()), downloadConfig());
  }

  /** The {@code kid} of the fixture's signing key. */
  String kid() {
    IssuerConfig issuer = IssuerConfig.from(assess.config(Map.of())).value();
    return KeyStore.create().load(issuer).value().current().kid();
  }

  String issuerJwks() {
    IssuerConfig issuer = IssuerConfig.from(assess.config(Map.of())).value();
    return new String(KeyStore.create().load(issuer).value().jwksBytes(), UTF_8);
  }

  ServiceSetup setup(ServiceSettings settings, ServicePaths paths) {
    return new ServiceSetup(
        settings,
        engine(),
        AssessFixture.ISSUER,
        issuerJwks(),
        paths,
        Clock.systemUTC(),
        null,
        health == null ? HealthSetup.withoutToken() : health,
        metrics == null ? MetricsSetup.off() : metrics,
        publish,
        artifacts);
  }

  ServerConfig config() {
    return new ServerConfig("127.0.0.1", 0, root.resolve("data"), root.resolve("jobs"));
  }

  OfeServer start(ServiceSettings settings) {
    return start(settings, new ServicePaths(null, null), null, UUID::randomUUID);
  }

  OfeServer start(
      ServiceSettings settings,
      ServicePaths paths,
      @Nullable GatewayJwks jwks,
      Supplier<UUID> ids) {
    ServiceSetup setup = setup(settings, paths);
    JobRunner runner = new EngineJobRunner(setup.engine());
    server = OfeServer.start(config(), setup, runner, ids, jwks);
    return server;
  }

  /** Starts the service as {@code ofe serve} does, with the HTTP client for the gateway's JWKS. */
  OfeServer startWithGatewayClient(ServiceSettings settings) {
    server = OfeServer.start(config(), setup(settings, new ServicePaths(null, null)));
    return server;
  }

  /** The assessment setup of {@link #engine()} (registry, execution settings, …). */
  AssessmentSetup assessmentSetup() {
    return assess.setup(List.of(check()), downloadConfig());
  }

  /** Starts the service with checks in the check runner (PROJ-14) through {@code remote}. */
  OfeServer startRemote(ServiceSettings settings, AssessmentSetup setup, RemoteChecks remote) {
    ServiceSetup service =
        new ServiceSetup(
            settings,
            OffEngine.create(setup, remote),
            AssessFixture.ISSUER,
            issuerJwks(),
            new ServicePaths(null, null),
            Clock.systemUTC(),
            remote,
            health == null ? HealthSetup.withoutToken() : health,
            metrics == null ? MetricsSetup.off() : metrics);
    server =
        OfeServer.start(
            config(), service, new EngineJobRunner(service.engine()), UUID::randomUUID, null);
    return server;
  }

  OfeServer server() {
    if (server == null) {
      throw new IllegalStateException("not started");
    }
    return server;
  }

  /** An order for the test check with the data at the HTTPS test server. */
  String order() {
    return order(data.url("/data/buildings.csv"));
  }

  String order(String url) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"assetId\":\"https://data.example.org/a\",\"representationId\":"
        + "\"https://data.example.org/a/csv\",\"snapshotId\":\"https://data.example.org/a/s1\","
        + "\"location\":{\"url\":\""
        + url
        + "\"}},\"statements\":[{\"id\":\"schema\",\"definition\":"
        + new String(Jcs.write(SCHEMA.ref().toJson()).value(), UTF_8)
        + ",\"parameters\":{\"schema\":"
        + new String(Jcs.write(SCHEMA.ref().toJson()).value(), UTF_8)
        + "}}]}";
  }

  // ------------------------------------------------------------------------------------ HTTP

  HttpResponse<String> get(String path, String... headers) {
    return send("GET", path, null, headers);
  }

  HttpResponse<String> post(String body, String... headers) {
    String[] all = new String[headers.length + 2];
    all[0] = "Content-Type";
    all[1] = "application/json";
    System.arraycopy(headers, 0, all, 2, headers.length);
    return send("POST", "/v1/jobs", body, all);
  }

  HttpResponse<String> delete(String path, String... headers) {
    return send("DELETE", path, null, headers);
  }

  HttpResponse<String> send(String method, String path, @Nullable String body, String... headers) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server().port() + path))
            .timeout(Duration.ofSeconds(30))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    for (int i = 0; i + 1 < headers.length; i += 2) {
      request.header(headers[i], headers[i + 1]);
    }
    try {
      return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  static JsonNode json(HttpResponse<String> response) {
    return JSON.readTree(response.body());
  }

  /**
   * Waits until held checks have counted at least {@code count} interrupts (at most 30 s). A check
   * thread counts its interrupt on its own schedule, possibly after the cancel or shutdown that
   * caused it has returned.
   *
   * @return the number of interrupts counted
   */
  int awaitInterrupted(int count) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (interrupted.get() < count && System.nanoTime() < end) {
      Thread.sleep(20);
    }
    return interrupted.get();
  }

  /** Polls a job until it has the status (at most 30 s). */
  JsonNode await(String id, String status, String... headers) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    JsonNode job = null;
    while (System.nanoTime() < end) {
      job = json(get("/v1/jobs/" + id, headers));
      if (status.equals(job.path("status").asString())) {
        return job;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("job " + id + " did not become " + status + ": " + job);
  }

  @Override
  public void close() throws IOException {
    release();
    if (server != null) {
      server.close();
    }
    data.close();
  }
}
