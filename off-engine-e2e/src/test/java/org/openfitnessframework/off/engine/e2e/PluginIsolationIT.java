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
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestManifests;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-19 with the runnable JAR: a canary plug-in whose every method (static initializer,
 * constructor, {@code id}, {@code execute}, its {@code DefinitionPlugin}'s {@code checkRecord} …)
 * records a marker file named {@code <method>-<process id>}. {@code ofe serve} (runner mode) and
 * {@code ofe runner} run as two processes; after a job no marker carries the process id of {@code
 * ofe serve}, while {@code execute} and {@code checkRecord} ran in the runner's check workers,
 * never in the runner process itself (AC-6, AC-10; PROJ-20 AC-1, AC-3). {@code ofe checks list}
 * runs no plug-in code (AC-16). A runner with a JAR whose classes contradict its manifest refuses
 * to start with exit code 2 and {@code PLUGIN_MANIFEST_MISMATCH}, so the service stays not ready
 * (AC-8).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PluginIsolationIT {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final String ISSUER = "https://ofe.example.org";
  private static final String CHECK_ID = "https://example.org/checks/canary";
  private static final String CLASS_NAME = "org.example.canary.Canary";
  private static final String RESOURCE = "canary/definition.json";
  private static final Definition D = TestDefinitions.test("https://defs.example.org/off/canary");

  private Path dir;
  private Path jar;
  private Path plugins;
  private Path markers;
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
    dir = temp.toRealPath();
    jar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
    data = new TestHttpsServer();
    data.ok("/data/buildings.csv", "id\n1\n".getBytes(UTF_8));
    markers = Files.createDirectories(dir.resolve("markers"));
    plugins = dir.resolve("plugins");
    canary(plugins, "1.0.0");
    artifacts = Files.createDirectories(dir.resolve("artifacts"));
    byte[] profileBytes = profile();
    profile = new ArtifactRef("https://profiles.example.org/canary", Digests.sha256(profileBytes));
    Path addressed = artifacts.resolve("sha-256").resolve(profile.digest().value());
    Files.createDirectories(addressed.getParent());
    Files.write(addressed, profileBytes);
    jobs = Files.createDirectories(dir.resolve("jobs"));
    state = Files.createDirectories(dir.resolve("runner-state"));
    Path key = dir.resolve("keys/signing-key.jwk");
    Files.createDirectories(key.getParent());
    assertThat(
            ofe(
                "keys.log",
                Map.of(),
                "keys",
                "generate",
                "--issuer",
                ISSUER,
                "--out",
                key.toString()))
        .isZero();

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
    env.put("OFE_ISSUER", ISSUER);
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
  void theServiceRegisteredThePluginWithoutRunningItsCode() throws Exception {
    // AC-5: the service is up with the plug-in registered from its manifest, nothing of it ran
    assertThat(Files.readString(serveLog)).doesNotContain("PLUGIN_");
    assertThat(markers()).isEmpty();
  }

  @Test
  @Order(2)
  void checksListRunsNoPluginCode() throws Exception {
    // AC-16
    assertThat(ofe("list.log", Map.of(), "checks", "list", "--plugin-dir", plugins.toString()))
        .isZero();
    assertThat(Files.readString(dir.resolve("list.log")))
        .contains(CHECK_ID + " 1.0.0", "[plug-in canary.jar sha-256:");
    assertThat(markers()).isEmpty();
  }

  @Test
  @Order(3)
  void pluginCodeRunsOnlyInTheRunner() throws Exception {
    // AC-6, AC-10
    runner = startRunner(plugins, state);
    awaitStatus(200);
    long servePid = Objects.requireNonNull(ofe).pid();
    long runnerPid = Objects.requireNonNull(runner).pid();

    String id = submit();
    JsonNode job = await(id);
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("succeeded");
    HttpResponse<String> report = send("GET", "/v1/jobs/" + id + "/report", null);
    assertThat(report.statusCode()).isEqualTo(200);

    List<String> found = markers();
    assertThat(found).noneMatch(name -> name.endsWith("-" + servePid));
    // PROJ-20 AC-1, AC-3: plug-in code ran in worker processes, not in the runner process
    assertThat(found).noneMatch(name -> name.endsWith("-" + runnerPid));
    assertThat(found)
        .anyMatch(name -> name.startsWith("execute-"))
        .anyMatch(name -> name.startsWith("checkRecord-"))
        .anyMatch(name -> name.startsWith("static-"));
    assertThat(Files.readString(runnerLogs.get(runnerLogs.size() - 1)))
        .contains("runner.plugins_verified", "runner.worker_started", "plug-in canary.jar");
    assertThat(Files.readString(serveLog))
        .contains("runner.validate_sent", "runner.validated")
        .doesNotContain("checks.plugins_in_process");
  }

  @Test
  @Order(4)
  void aRunnerWithAMismatchedPluginRefusesToStart() throws Exception {
    // AC-8: the classes say 2.0.0, the manifest 1.0.0
    stop(runner);
    awaitStatus(503);
    Path mismatched = dir.resolve("mismatched");
    canary(mismatched, "2.0.0");
    Process refused = startRunner(mismatched, state);
    assertThat(refused.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(refused.exitValue()).isEqualTo(2);
    assertThat(Files.readString(runnerLogs.get(runnerLogs.size() - 1)))
        .contains("PLUGIN_MANIFEST_MISMATCH", "canary.jar");
    assertThat(send("GET", "/readyz", null).statusCode()).isEqualTo(503);
  }

  @Test
  @Order(5)
  void aRunnerWhoseAllowlistRefusesTheJarDoesNotStart() throws Exception {
    // PROJ-21 EC-7, AC-11: the OFE accepts the JAR, the runner's allowlist does not
    String entry =
        "sha-256:" + Digests.sha256(Files.readAllBytes(plugins.resolve("canary.jar"))).value();
    Process refused = startRunner(plugins, state, "sha-256:" + "0".repeat(64));
    assertThat(refused.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(refused.exitValue()).isEqualTo(2);
    assertThat(Files.readString(runnerLogs.get(runnerLogs.size() - 1)))
        .contains("PLUGIN_NOT_ALLOWED", "canary.jar", entry);
    assertThat(markers()).noneMatch(name -> name.endsWith("-" + refused.pid()));
    assertThat(send("GET", "/readyz", null).statusCode()).isEqualTo(503);
    // the first runner had no allowlist and warned once (AC-4); the OFE too
    assertThat(Files.readString(runnerLogs.get(0)).split("checks.allowlist_missing", -1))
        .hasSize(2);
    assertThat(Files.readString(serveLog)).contains("checks.allowlist_missing");
  }

  @Test
  @Order(6)
  void aRunnerWithAnAllowlistMatchesAndKeepsTheCheckedBytesAfterASwap() throws Exception {
    // PROJ-21 AC-7 (different allowlists, same JARs: hello matches), AC-12, AC-13
    Path canary = plugins.resolve("canary.jar");
    String entry = "sha-256:" + Digests.sha256(Files.readAllBytes(canary)).value();
    runner = startRunner(plugins, state, entry);
    awaitStatus(200);
    long runnerPid = Objects.requireNonNull(runner).pid();
    String runnerLog = Files.readString(runnerLogs.get(runnerLogs.size() - 1));
    assertThat(runnerLog).contains("allowlistEntries").doesNotContain("checks.allowlist_missing");
    // another build overwrites the JAR in place after startup
    Files.write(canary, Files.readAllBytes(dir.resolve("mismatched").resolve("canary.jar")));
    assertThat(Digests.sha256(Files.readAllBytes(canary)).value()).isNotEqualTo(entry.substring(8));

    List<String> before = markers();
    String id = submit();
    JsonNode job = await(id);
    assertThat(job.path("status").asString()).as(job.toString()).isEqualTo("succeeded");
    List<String> added = new ArrayList<>(markers());
    added.removeAll(before);
    // the workers ran the checked bytes (PROJ-21 AC-13, PROJ-20 AC-4), never the runner itself
    assertThat(added)
        .anyMatch(name -> name.startsWith("execute-"))
        .anyMatch(name -> name.startsWith("checkRecord-"))
        .noneMatch(name -> name.endsWith("-" + runnerPid));
    assertThat(Files.readString(runnerLogs.get(runnerLogs.size() - 1))).doesNotContain("PLUGIN_");
  }

  // ---------------------------------------------------------------------------------- helpers

  /** Writes the canary JAR; its classes report {@code classVersion}, its manifest 1.0.0. */
  private void canary(Path directory, String classVersion) throws IOException {
    String markBody =
        "try {\n"
            + "  java.nio.file.Files.writeString(java.nio.file.Path.of(\""
            + markers
            + "\", what + \"-\" + ProcessHandle.current().pid()), \"\");\n"
            + "} catch (java.io.IOException e) {\n"
            + "  throw new java.io.UncheckedIOException(e);\n"
            + "}";
    TestJars.jar(
        directory,
        "canary.jar",
        Map.of(
            CLASS_NAME,
            TestJars.checkSource(
                CLASS_NAME,
                CHECK_ID,
                classVersion,
                D.ref(),
                RESOURCE,
                "return List.of();",
                markBody)),
        Map.of(RESOURCE, D.bytes()),
        List.of(CLASS_NAME),
        TestManifests.manifest(
            List.of(
                new TestManifests.Entry(
                    CHECK_ID, "1.0.0", List.of(new TestManifests.Def(D.ref(), RESOURCE, true))))));
  }

  private static byte[] profile() {
    String definition = new String(Jcs.write(D.ref().toJson()).value(), UTF_8);
    return ("{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\","
            + "\"id\":\"https://profiles.example.org/canary\",\"version\":\"1.0.0\","
            + "\"name\":\"Canary\",\"purpose\":{\"id\":\"https://purposes.example.org/canary\","
            + "\"description\":\"Shows where plug-in code runs.\"},"
            + "\"requirements\":[{\"id\":\"canary\",\"description\":\"The canary passes.\","
            + "\"statement\":{\"definition\":"
            + definition
            + ",\"parameters\":{\"layer\":\"buildings\"}},"
            + "\"condition\":{\"operator\":\"eq\","
            + "\"expected\":{\"type\":\"boolean\",\"value\":true}}}]}")
        .getBytes(UTF_8);
  }

  private List<String> markers() throws IOException {
    try (Stream<Path> files = Files.list(markers)) {
      return files.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  private int ofe(String log, Map<String, String> extra, String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of(java(), "-jar", jar.toString()));
    command.addAll(List.of(args));
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve(log).toFile());
    builder.environment().keySet().removeIf(k -> k.startsWith("OFE_"));
    builder.environment().putAll(extra);
    Process process = builder.start();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
    return process.exitValue();
  }

  private Process startRunner(Path pluginDir, Path stateDir) throws IOException {
    return startRunner(pluginDir, stateDir, null);
  }

  private Process startRunner(Path pluginDir, Path stateDir, @Nullable String allowlist)
      throws IOException {
    Path log = dir.resolve("runner-" + runnerLogs.size() + ".log");
    runnerLogs.add(log);
    ProcessBuilder builder =
        new ProcessBuilder(
                java(), "-jar", jar.toString(), "runner", "--state-dir", stateDir.toString())
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    Map<String, String> env = builder.environment();
    env.keySet().removeIf(k -> k.startsWith("OFE_"));
    env.put("OFE_JOB_DIR", jobs.toString());
    env.put("OFE_PLUGIN_DIR", pluginDir.toString());
    env.put("OFE_ARTIFACT_DIRS", artifacts.toString());
    if (allowlist != null) {
      env.put("OFE_PLUGIN_ALLOWLIST", allowlist);
    }
    return builder.start();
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
