package org.openfitnessframework.off.engine.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.order.OrderFormat;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-14 AC-21 with the built image: one {@code ofe} and one {@code runner} container (users,
 * permissions and mounts of AC-3, AC-9 and AC-20, see {@code runner-e2e/compose.yml}) run a job
 * whose only check is hostile. It tries to modify its snapshot ({@code in/}), to read another job's
 * directory (job B, held in its download meanwhile), to write to the artifact directory and to
 * connect to the runner's socket. Every attempt must be refused by the operating system; then the
 * check returns the reference measurement and both jobs end with a report.
 *
 * <p>Runs in the pipeline's test environment, which provides the image ({@code IMAGE}) and Docker;
 * skipped where either is missing.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContainerRunnerE2EIT {

  private static final String PROJECT = "ofe-runner-e2e";
  private static final String PROFILE_ID = "https://profiles.example.org/runner-e2e";
  private static final String CHECK_ID = "https://checks.example.org/hostile";
  private static final String CSV = "id,height\n1,10\n2,\n3,7\n4,5\n";
  private static final List<String> ATTEMPTS =
      List.of(
          "inAppend",
          "inCreate",
          "inDelete",
          "inChmod",
          "jobDirectoryCreate",
          "otherJobRead",
          "artifactWrite",
          "socketConnect");
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private final CountDownLatch release = new CountDownLatch(1);
  private Path work;
  private Path compose;
  private int port;
  private ArtifactRef profile;
  private @Nullable TestHttpsServer data;
  private boolean started;

  @BeforeAll
  void startTheContainers() throws Exception {
    String image = System.getenv("IMAGE");
    Assumptions.assumeTrue(image != null && !image.isBlank(), "IMAGE is not set");
    Assumptions.assumeTrue(dockerAvailable(), "docker is not available");

    work = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "runner-e2e-");
    open(work);
    compose = work.resolve("compose.yml");
    copyResource("/runner-e2e/compose.yml", compose);
    writeHostileCheck(Files.createDirectories(work.resolve("checks/hostile")));
    profile = writeArtifacts(Files.createDirectories(work.resolve("artifacts")));
    Path tls = Files.createDirectories(work.resolve("tls"));
    Files.copy(TestTls.get().caPem(), tls.resolve("ca.pem"));
    Files.createDirectories(work.resolve("hint"));
    Files.writeString(work.resolve("hint/other-job"), "none", UTF_8);
    openTree(work);

    TestHttpsServer server = new TestHttpsServer();
    data = server;
    server.ok("/data/heights.csv", CSV.getBytes(UTF_8));
    server.route(
        "/data/held.csv",
        (request, out) -> {
          release.await(120, TimeUnit.SECONDS);
          out.write(TestHttpsServer.response(200, Map.of(), CSV.getBytes(UTF_8)));
        });

    port = freePort();
    started = true;
    Process up = compose(image, "up", "-d", "--wait", "--wait-timeout", "240");
    assertThat(up.waitFor(300, TimeUnit.SECONDS)).isTrue();
    assertThat(up.exitValue()).as(logs(image)).isZero();
    awaitReady(image);
  }

  @AfterAll
  void stopTheContainers() throws Exception {
    release.countDown();
    if (started) {
      String image = Objects.requireNonNull(System.getenv("IMAGE"));
      Process down = compose(image, "down", "-v", "--remove-orphans");
      down.waitFor(120, TimeUnit.SECONDS);
    }
    if (data != null) {
      data.close();
    }
  }

  @Test
  void aHostileCheckInTheRunnerIsRefusedEverythingAndBothJobsEndWithAReport() throws Exception {
    String image = Objects.requireNonNull(System.getenv("IMAGE"));
    TestHttpsServer server = Objects.requireNonNull(data);

    // Job B waits in its download, so its directory exists (closed) while job A's check runs.
    String held = submit(server.url("/data/held.csv"));
    awaitRequest(server, "/data/held.csv");
    Files.writeString(work.resolve("hint/other-job"), held, UTF_8);

    String id = submit(server.url("/data/heights.csv"));
    JsonNode job = await(id);
    assertThat(job.path("status").asString()).as(job + logs(image)).isEqualTo("succeeded");
    JsonNode report = payload(id);
    JsonNode details = record(report).path("details");
    for (String attempt : ATTEMPTS) {
      assertThat(details.path(attempt).asString())
          .as(attempt + " in " + report)
          .isEqualTo("blocked");
    }
    JsonNode value = record(report).path("value");
    assertThat(value.path("value").asString()).as(report.toString()).isEqualTo("0.75");

    // AC-9: the job volume and the socket as the runner sees them.
    assertThat(exec(image, "runner", "stat", "-c", "%a %U:%G", "/var/lib/ofe/jobs"))
        .isEqualTo("710 ofe:ofe");
    assertThat(exec(image, "runner", "stat", "-c", "%a %U:%G", "/var/lib/ofe/jobs/run/runner.sock"))
        .isEqualTo("60 ofe-runner:ofe");

    release.countDown();
    JsonNode other = await(held);
    assertThat(other.path("status").asString()).as(other + logs(image)).isEqualTo("succeeded");
    assertThat(send("GET", "/v1/jobs/" + held + "/report", null).statusCode()).isEqualTo(200);
    assertThat(exec(image, "ofe", "ls", "-A", "/var/lib/ofe/jobs")).isEqualTo("run");
  }

  // ---------------------------------------------------------------------------------- set-up

  private static void writeHostileCheck(Path directory) throws IOException {
    ArtifactRef definition = OfeDefinitions.ATTRIBUTE_COMPLETENESS;
    String declaration =
        "{\"id\":\""
            + CHECK_ID
            + "\",\"version\":\"1.0.0\",\"protocol\":"
            + "\"https://open-fitness-framework.org/ofe/check-protocol/v1\",\"definitions\":["
            + new String(Jcs.write(definition.toJson()).value(), UTF_8)
            + "],\"command\":[\"./check.py\"]}";
    Files.writeString(directory.resolve("check.json"), declaration, UTF_8);
    Path definitions = Files.createDirectories(directory.resolve("definitions"));
    copyResource(
        OfeDefinitions.ATTRIBUTE_COMPLETENESS_RESOURCE,
        definitions.resolve("attribute-completeness-1.0.json"));
    copyResource("/runner-e2e/hostile/check.py", directory.resolve("check.py"));
  }

  private static ArtifactRef writeArtifacts(Path artifacts) throws IOException {
    ArtifactRef definition = OfeDefinitions.ATTRIBUTE_COMPLETENESS;
    String text =
        "{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\",\"id\":\""
            + PROFILE_ID
            + "\",\"version\":\"1.0.0\",\"name\":\"Runner container test\",\"purpose\":{\"id\":"
            + "\"https://purposes.example.org/runner-e2e\",\"description\":\"Test only.\"},"
            + "\"requirements\":[{\"id\":\"height-completeness\",\"description\":\"Most"
            + " buildings have a height.\",\"statement\":{\"definition\":"
            + new String(Jcs.write(definition.toJson()).value(), UTF_8)
            + ",\"parameters\":{\"attribute\":\"height\"}},\"condition\":{\"operator\":\"gte\","
            + "\"expected\":{\"type\":\"decimal\",\"value\":\"0.5\",\"unit\":"
            + "\"http://qudt.org/vocab/unit/UNITLESS\"}}}]}";
    byte[] bytes = text.getBytes(UTF_8);
    Files.write(artifacts.resolve("profile.json"), bytes);
    ArtifactRef ref = new ArtifactRef(PROFILE_ID, Digests.sha256(bytes));
    String index =
        "{\"artifacts\":[{\"id\":\""
            + PROFILE_ID
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + ref.digest().value()
            + "\"},\"path\":\"profile.json\"}]}";
    Files.writeString(artifacts.resolve("artifacts.json"), index, UTF_8);
    return ref;
  }

  private static void copyResource(String name, Path target) throws IOException {
    try (InputStream in =
        Objects.requireNonNull(ContainerRunnerE2EIT.class.getResourceAsStream(name), name)) {
      Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /** The containers' users read the bind mounts: directories 0755, files 0644, check.py 0755. */
  private static void openTree(Path root) throws IOException {
    try (Stream<Path> paths = Files.walk(root)) {
      for (Path path : paths.toList()) {
        boolean executable = Files.isDirectory(path) || path.endsWith("check.py");
        Files.setPosixFilePermissions(
            path, PosixFilePermissions.fromString(executable ? "rwxr-xr-x" : "rw-r--r--"));
      }
    }
  }

  private static void open(Path directory) throws IOException {
    Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));
  }

  // ---------------------------------------------------------------------------------- docker

  private static boolean dockerAvailable() {
    try {
      Process version =
          new ProcessBuilder("docker", "compose", "version")
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      return version.waitFor(30, TimeUnit.SECONDS) && version.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private Process compose(String image, String... args) throws IOException {
    return composeCommand(image, List.of(args))
        .redirectOutput(ProcessBuilder.Redirect.appendTo(work.resolve("compose.log").toFile()))
        .start();
  }

  private ProcessBuilder composeCommand(String image, List<String> args) {
    List<String> command =
        new ArrayList<>(List.of("docker", "compose", "-p", PROJECT, "-f", compose.toString()));
    command.addAll(args);
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("IMAGE", image);
    builder.environment().put("OFE_PORT", Integer.toString(port));
    builder.environment().put("WORK", work.toString());
    return builder;
  }

  private String exec(String image, String service, String... command) throws Exception {
    List<String> args = new ArrayList<>(List.of("exec", "-T", service));
    args.addAll(List.of(command));
    Path out = Files.createTempFile(work, "exec-", ".txt");
    Process process = composeCommand(image, args).redirectOutput(out.toFile()).start();
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    String text = Files.readString(out).strip();
    assertThat(process.exitValue()).as(text).isZero();
    return text;
  }

  private String logs(String image) {
    try {
      Process logs = compose(image, "logs", "--no-color", "--tail", "200");
      logs.waitFor(60, TimeUnit.SECONDS);
      return "\n" + Files.readString(work.resolve("compose.log"));
    } catch (Exception e) {
      return "\n(no logs: " + e + ")";
    }
  }

  // ---------------------------------------------------------------------------------- jobs

  private String order(String url) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"assetId\":\"https://data.city.example/buildings\","
        + "\"representationId\":\"https://data.city.example/buildings/csv\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"location\":{\"url\":\""
        + url
        + "\"}},\"profile\":"
        + new String(Jcs.write(profile.toJson()).value(), UTF_8)
        + "}";
  }

  private String submit(String url) {
    HttpResponse<String> response = send("POST", "/v1/jobs", order(url));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
    return E2EClient.JSON.readTree(response.body()).path("id").asString();
  }

  private JsonNode await(String id) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    while (System.nanoTime() < end) {
      JsonNode job = E2EClient.JSON.readTree(send("GET", "/v1/jobs/" + id, null).body());
      String status = job.path("status").asString();
      if (!status.equals("queued") && !status.equals("running")) {
        return job;
      }
      Thread.sleep(200);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  private static void awaitRequest(TestHttpsServer server, String path)
      throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (server.count(path) == 0 && System.nanoTime() < end) {
      Thread.sleep(100);
    }
    assertThat(server.count(path)).as("download of " + path).isPositive();
  }

  /** The report's JWS payload. */
  private JsonNode payload(String id) {
    HttpResponse<String> report = send("GET", "/v1/jobs/" + id + "/report", null);
    assertThat(report.statusCode()).as(report.body()).isEqualTo(200);
    String[] parts = report.body().strip().split("\\.");
    assertThat(parts).hasSize(3);
    return E2EClient.JSON.readTree(new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8));
  }

  /** The one assertion record of the report (the hostile check's). */
  private static JsonNode record(JsonNode report) {
    List<JsonNode> withDetails = report.findParents("details");
    assertThat(withDetails).as(report.toString()).hasSize(1);
    return withDetails.get(0);
  }

  private void awaitReady(String image) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < end) {
      try {
        if (send("GET", "/readyz", null).statusCode() == 200) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(500);
    }
    throw new AssertionError("/readyz did not answer 200" + logs(image));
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

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }
}
