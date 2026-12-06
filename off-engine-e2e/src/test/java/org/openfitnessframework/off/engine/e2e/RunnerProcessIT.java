package org.openfitnessframework.off.engine.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAEvaluation;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAFixtures;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAPlugin;
import org.openfitnessframework.off.engine.order.OrderFormat;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-14 with the runnable JAR: {@code ofe serve} (checks.runner=remote, the default) and {@code
 * ofe runner} as two separate processes sharing a job directory. The service is not ready and jobs
 * fail with {@code RUNNER_UNAVAILABLE} without a runner (AC-13), becomes ready after a matching
 * {@code hello} (AC-3, AC-5), runs jobs through the runner (AC-6 to AC-8, AC-12), fails the job
 * when the runner dies (AC-14), reconnects to a restarted runner (AC-17), and stays not ready with
 * a runner that has different checks (EC-2, {@code RUNNER_MISMATCH}). Both processes run as the
 * same user here; the two-user permissions are tested with the containers of the built image
 * (ContainerRunnerE2EIT).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RunnerProcessIT {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private Path dir;
  private Path jar;
  private Path plugins;
  private Path artifacts;
  private Path jobs;
  private Path state;
  private TestHttpsServer data;
  private ArtifactRef profile;
  private int port;
  private Path serveLog;
  private @Nullable Process ofe;
  private @Nullable Process runner;
  private final List<Path> runnerLogs = new ArrayList<>();

  @BeforeAll
  void startTheService(@TempDir Path temp) throws Exception {
    dir = temp;
    jar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
    data = new TestHttpsServer();
    data.ok("/data/buildings.csv", AppendixAFixtures.resource(AppendixAFixtures.CSV));
    artifacts = Files.createDirectories(dir.resolve("artifacts"));
    for (String name :
        List.of(
            AppendixAFixtures.SCHEMA,
            AppendixAFixtures.PROFILE_098,
            AppendixAFixtures.PROFILE_0995,
            AppendixAFixtures.INDEX)) {
      Files.write(artifacts.resolve(name), AppendixAFixtures.resource(name));
    }
    profile =
        new ArtifactRef(
            AppendixAFixtures.PROFILE_ID,
            Digests.sha256(AppendixAFixtures.resource(AppendixAFixtures.PROFILE_098)));
    plugins = dir.resolve("plugins");
    AppendixAPlugin.write(plugins);
    jobs = Files.createDirectories(dir.resolve("jobs"));
    state = Files.createDirectories(dir.resolve("runner-state"));
    Path key = dir.resolve("keys/signing-key.jwk");
    Files.createDirectories(key.getParent());
    Process keys =
        new ProcessBuilder(
                java(),
                "-jar",
                jar.toString(),
                "keys",
                "generate",
                "--issuer",
                AppendixAEvaluation.ISSUER,
                "--out",
                key.toString())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("keys.log").toFile())
            .start();
    assertThat(keys.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(keys.exitValue()).isZero();

    port = freePort();
    serveLog = dir.resolve("serve.log");
    ProcessBuilder serve =
        new ProcessBuilder(java(), "-jar", jar.toString(), "serve")
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(serveLog.toFile());
    Map<String, String> env = serve.environment();
    env.put("PORT", Integer.toString(port));
    env.put("OFE_DATA_DIR", dir.resolve("data").toString());
    env.put("OFE_JOB_DIR", jobs.toString());
    env.put("OFE_ISSUER", AppendixAEvaluation.ISSUER);
    env.put("OFE_SIGNING_KEY_FILE", key.toString());
    env.put("OFE_PLUGIN_DIR", plugins.toString());
    env.put("OFE_ARTIFACT_DIRS", artifacts.toString());
    env.put("OFE_DOWNLOAD_ALLOWLIST", "localhost");
    env.put("OFE_DOWNLOAD_CA_FILE", TestTls.get().caPem().toString());
    env.put("OFE_RUNNER_WAIT", "PT3S");
    env.put("OFE_BIND", "127.0.0.1");
    ofe = serve.start();
    awaitListening();
  }

  @AfterAll
  void stopEverything() throws Exception {
    stop(runner);
    stop(ofe);
    if (data != null) {
      data.close();
    }
  }

  // ------------------------------------------------------------------------------------ tests

  @Test
  @Order(1)
  void withoutARunnerTheServiceIsNotReadyAndAJobFailsWithoutAReport() throws Exception {
    assertThat(send("GET", "/livez", null).statusCode()).isEqualTo(200);
    assertThat(send("GET", "/readyz", null).statusCode()).isEqualTo(503);
    JsonNode job = await(submit());
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("failed");
    assertThat(job.path("problem").path("code").asString()).isEqualTo("RUNNER_UNAVAILABLE");
    assertThat(job.has("report")).isFalse();
    assertJobDirectoriesGone();
  }

  @Test
  @Order(2)
  void aRunnerWithOtherChecksIsAMismatch() throws Exception {
    runner = startRunner(false); // without the plug-in: another registry digest
    awaitLog(serveLog, "runner.mismatch");
    assertThat(send("GET", "/readyz", null).statusCode()).isEqualTo(503);
    stop(runner);
  }

  @Test
  @Order(3)
  void withAMatchingRunnerJobsRunThroughIt() throws Exception {
    runner = startRunner(true);
    awaitReady();
    assertThat(probe()).isZero();

    String id = submit();
    JsonNode job = await(id);
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("succeeded");
    HttpResponse<String> report = send("GET", "/v1/jobs/" + id + "/report", null);
    assertThat(report.statusCode()).isEqualTo(200);
    HttpResponse<String> jwks = send("GET", "/.well-known/jwks.json", null);
    Validation<VerifiedReport> verified =
        AppendixAEvaluation.fromJwks(jwks.body().getBytes(UTF_8))
            .verify(report.body().getBytes(UTF_8));
    assertThat(verified.violations()).isEmpty();
    assertThat(Files.readString(serveLog)).contains("runner.job_sent", "runner.job_result");
    assertThat(Files.readString(runnerLogs.get(runnerLogs.size() - 1)))
        .contains("runner.job_started", "runner.job_finished");
    assertJobDirectoriesGone();
  }

  @Test
  @Order(4)
  void aRunnerThatDiesMakesTheServiceNotReadyAndARestartedOneIsUsedAgain() throws Exception {
    Process dying = Objects.requireNonNull(runner);
    dying.destroyForcibly();
    dying.waitFor(30, TimeUnit.SECONDS);
    awaitStatus(503);
    assertThat(probe()).isEqualTo(1);

    runner = startRunner(true);
    awaitReady();
    JsonNode job = await(submit());
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("succeeded");
  }

  // ---------------------------------------------------------------------------------- helpers

  private Process startRunner(boolean withPlugins) throws IOException {
    Path log = dir.resolve("runner-" + runnerLogs.size() + ".log");
    runnerLogs.add(log);
    ProcessBuilder builder =
        new ProcessBuilder(
                java(), "-jar", jar.toString(), "runner", "--state-dir", state.toString())
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    Map<String, String> env = builder.environment();
    env.keySet().removeIf(k -> k.startsWith("OFE_"));
    env.put("OFE_JOB_DIR", jobs.toString());
    if (withPlugins) {
      env.put("OFE_PLUGIN_DIR", plugins.toString());
    }
    env.put("OFE_ARTIFACT_DIRS", artifacts.toString());
    return builder.start();
  }

  private int probe() throws Exception {
    Process probe =
        new ProcessBuilder(
                java(),
                "-jar",
                jar.toString(),
                "runner",
                "--probe",
                "--state-dir",
                state.toString())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("probe.log").toFile())
            .start();
    assertThat(probe.waitFor(60, TimeUnit.SECONDS)).isTrue();
    return probe.exitValue();
  }

  private String order() {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"assetId\":\"https://data.city.example/buildings\","
        + "\"representationId\":\"https://data.city.example/buildings/csv\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"location\":{\"url\":\""
        + data.url("/data/buildings.csv")
        + "\"}},\"profile\":"
        + new String(Jcs.write(profile.toJson()).value(), UTF_8)
        + "}";
  }

  private String submit() {
    HttpResponse<String> response = send("POST", "/v1/jobs", order());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
    return E2EClient.JSON.readTree(response.body()).path("id").asString();
  }

  private JsonNode await(String id) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < end) {
      HttpResponse<String> response = send("GET", "/v1/jobs/" + id, null);
      JsonNode job = E2EClient.JSON.readTree(response.body());
      String status = job.path("status").asString();
      if (!status.equals("queued") && !status.equals("running")) {
        return job;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  private void assertJobDirectoriesGone() throws IOException {
    try (var left = Files.list(jobs)) {
      assertThat(left.map(p -> p.getFileName().toString()).filter(n -> !n.equals("run"))).isEmpty();
    }
  }

  private HttpResponse<String> send(String method, String path, @Nullable String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (body != null) {
      request.header("Content-Type", "application/json");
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

  private void awaitListening() throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    Process process = Objects.requireNonNull(ofe);
    while (System.nanoTime() < end) {
      if (!process.isAlive()) {
        throw new AssertionError("ofe serve exited: " + Files.readString(serveLog));
      }
      try {
        send("GET", "/livez", null);
        return;
      } catch (UncheckedIOException e) {
        Thread.sleep(200);
      }
    }
    throw new AssertionError("ofe serve did not start: " + Files.readString(serveLog));
  }

  private void awaitReady() throws Exception {
    awaitStatus(200);
  }

  private void awaitStatus(int status) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (System.nanoTime() < end) {
      if (send("GET", "/readyz", null).statusCode() == status) {
        return;
      }
      Thread.sleep(200);
    }
    throw new AssertionError(
        "/readyz did not answer "
            + status
            + ": "
            + Files.readString(serveLog)
            + (runnerLogs.isEmpty()
                ? ""
                : Files.readString(runnerLogs.get(runnerLogs.size() - 1))));
  }

  private static void awaitLog(Path log, String text) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (System.nanoTime() < end) {
      if (Files.readString(log).contains(text)) {
        return;
      }
      Thread.sleep(200);
    }
    throw new AssertionError("no " + text + " in " + Files.readString(log));
  }

  private static void stop(@Nullable Process process) throws InterruptedException {
    if (process != null && process.isAlive()) {
      process.destroy();
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    }
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static String java() {
    return Path.of(System.getProperty("java.home"), "bin", "java").toString();
  }
}
