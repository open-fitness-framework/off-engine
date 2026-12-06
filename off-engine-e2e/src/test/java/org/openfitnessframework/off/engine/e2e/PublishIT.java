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
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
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
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAEvaluation;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAFixtures;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAPlugin;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import org.openfitnessframework.off.engine.publish.TestReports.EvidenceFile;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-17 AC-21 and AC-22 end to end: {@code ofe serve} and {@code ofe publish} from the runnable
 * JAR publish to the stand-in OFC (HTTPS with a test CA generated at test time), which checks every
 * request and answer against the pinned OFC {@code openapi.yaml}. Every response of the OFE is
 * checked against its served OpenAPI document. Tokens and keys are generated here; none is
 * committed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PublishIT {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private Path dir;
  private Path jar;
  private Path key;
  private Path plugins;
  private Path artifacts;
  private Path tokenFile;
  private Path healthTokenFile;
  private String token;
  private String healthToken;
  private StandInOfc ofc;
  private TestHttpsServer data;
  private ArtifactRef profile;
  private @Nullable Process ofe;
  private Path log;
  private int port;
  private ApiContract contract;

  @BeforeAll
  void setUp(@TempDir Path temp) throws Exception {
    dir = temp;
    jar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
    ofc = new StandInOfc();
    token = "ofc-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(dir.resolve("ofc-token"), token);
    healthToken = "health-" + UUID.randomUUID();
    healthTokenFile = TestReports.tokenFile(dir.resolve("health-token"), healthToken);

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
    key = dir.resolve("keys/signing-key.jwk");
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
    assertThat(keys.exitValue()).as(Files.readString(dir.resolve("keys.log"))).isZero();
    startServe();
    contract = new ApiContract(E2EClient.JSON.readTree(send("/openapi.json", false).body()));
  }

  @AfterAll
  void tearDown() throws Exception {
    stopServe();
    if (data != null) {
      data.close();
    }
    if (ofc != null) {
      assertThat(ofc.violations()).isEmpty();
      ofc.close();
    }
  }

  // ------------------------------------------------------------------------------------ tests

  @Test
  @Order(1)
  @DisplayName("a succeeded job is published in the background; ofe publish re-runs it unchanged")
  void aJobIsPublishedAndARerunIsUnchanged() throws Exception {
    String id = submit();
    JsonNode job = awaitPublication(id, "published");
    assertThat(job.path("status").asString()).isEqualTo("succeeded");
    String digest = job.path("report").path("jws").path("digest").path("value").asString();
    String url = "https://localhost:" + ofc.port() + "/ofc/v1/artifacts/sha256/" + digest;
    assertThat(job.path("publication").path("url").asString()).isEqualTo(url);
    assertThat(ofc.holds(digest)).isTrue();

    JsonNode ofcEntry = health().path("checks").path("ofc");
    assertThat(ofcEntry.path("status").asString()).isEqualTo("up");
    assertThat(ofcEntry.path("critical").asBoolean()).isFalse();
    assertThat(ofcEntry.path("pending").asLong()).isZero();
    assertThat(ofcEntry.path("failed").asLong()).isZero();

    Path report = dir.resolve("data/reports/" + digest + ".jws");
    Result rerun = publish(report, null, tokenFile, ofc.baseUrl(), "--json");
    assertThat(rerun.exit()).as(rerun.err()).isZero();
    JsonNode result = E2EClient.JSON.readTree(rerun.out());
    assertThat(result.path("status").asString()).isEqualTo("published");
    assertThat(result.path("url").asString()).isEqualTo(url);
    assertThat(result.path("parts")).isNotEmpty();
    for (JsonNode part : result.path("parts")) {
      assertThat(part.path("result").asString()).isEqualTo("unchanged");
    }
  }

  @Test
  @Order(2)
  @DisplayName("a refused report fails the publication with its code, the job stays succeeded")
  void aRefusedReportFails() throws Exception {
    ofc.script(Op.REPORT, 422, "REPORT_REJECTED", null);
    String id = submit();
    JsonNode job = awaitPublication(id, "failed");
    assertThat(job.path("status").asString()).isEqualTo("succeeded");
    assertThat(job.path("publication").path("code").asString()).isEqualTo("REPORT_REJECTED");
    assertThat(health().path("checks").path("ofc").path("failed").asLong()).isEqualTo(1);
  }

  @Test
  @Order(3)
  @DisplayName("ofe publish: evidence first, 415 refused, no publisher role, unreachable OFC")
  void publishCommand() throws Exception {
    Path evidence = dir.resolve("evidence");
    EvidenceFile json = TestReports.evidence("{\"e2e\":true}", "application/json");
    TestReports.writeEvidence(evidence, List.of(json));
    Path report =
        Files.write(
            dir.resolve("with-evidence.jws"),
            TestReports.jws(ofc.baseUrl() + "artifacts/sha256/", List.of(json)));
    String digest = Digests.sha256(Files.readAllBytes(report)).value();
    Result stored = publish(report, evidence, tokenFile, ofc.baseUrl());
    assertThat(stored.exit()).as(stored.err()).isZero();
    assertThat(stored.out())
        .isEqualTo(
            "evidence "
                + json.sha256()
                + " stored\nreport "
                + digest
                + " stored\nurl https://localhost:"
                + ofc.port()
                + "/ofc/v1/artifacts/sha256/"
                + digest
                + "\n");
    assertThat(stored.err()).doesNotContain(token);

    EvidenceFile svg = TestReports.evidence("<svg/>", "image/svg+xml");
    TestReports.writeEvidence(evidence, List.of(svg));
    Path refused =
        Files.write(
            dir.resolve("svg.jws"),
            TestReports.jws(ofc.baseUrl() + "artifacts/sha256/", List.of(svg)));
    long reports = ofc.count(Op.REPORT);
    Result unsupported = publish(refused, evidence, tokenFile, ofc.baseUrl());
    assertThat(unsupported.exit()).isEqualTo(1);
    assertThat(unsupported.out()).contains("refused UNSUPPORTED_MEDIA_TYPE");
    assertThat(ofc.count(Op.REPORT)).isEqualTo(reports);

    String reader = "reader-" + UUID.randomUUID();
    ofc.token(reader, false);
    Path readerFile = TestReports.tokenFile(dir.resolve("reader-token"), reader);
    Result notPublisher = publish(report, evidence, readerFile, ofc.baseUrl());
    assertThat(notPublisher.exit()).isEqualTo(1);
    assertThat(notPublisher.err()).contains("OFC_NOT_PUBLISHER");

    Result unreachable =
        publish(
            report,
            evidence,
            tokenFile,
            "https://localhost:" + freePort() + "/",
            "--retry-for",
            "PT2S");
    assertThat(unreachable.exit()).isEqualTo(4);
    assertThat(unreachable.err()).contains("OFC_UNREACHABLE");

    Result missing = publish(report, dir.resolve("nowhere"), tokenFile, ofc.baseUrl());
    assertThat(missing.exit()).isEqualTo(2);
    assertThat(missing.err()).contains("EVIDENCE_MISSING").contains(json.sha256());
  }

  @Test
  @Order(4)
  @DisplayName("a pending publication is published after serve restarts")
  void aPendingPublicationIsPublishedAfterARestart() throws Exception {
    int ofcPort = ofc.port();
    assertThat(ofc.violations()).isEmpty();
    ofc.close();
    String id = submit();
    JsonNode job = awaitStatus(id);
    assertThat(job.path("publication").path("status").asString()).isEqualTo("pending");
    assertThat(job.path("publication").has("url")).isFalse();
    JsonNode ofcEntry = health().path("checks").path("ofc");
    assertThat(ofcEntry.path("status").asString()).isEqualTo("down");
    assertThat(ofcEntry.path("error").asString()).isIn("unreachable", "timeout");
    assertThat(ofcEntry.path("pending").asLong()).isEqualTo(1);
    String digest = job.path("report").path("jws").path("digest").path("value").asString();
    Path record = dir.resolve("data/publications/" + digest + ".json");
    assertThat(record).exists();

    stopServe();
    assertThat(record).exists();
    ofc = new StandInOfc(ofcPort);
    ofc.token(token, true);
    startServe();
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (Files.exists(record) && System.nanoTime() < end) {
      Thread.sleep(100);
    }
    assertThat(record).doesNotExist();
    assertThat(ofc.holds(digest)).isTrue();
    assertThat(events("publish.configured"))
        .singleElement()
        .satisfies(e -> assertThat(e.path("resumed").asLong()).isEqualTo(1));
    assertThat(events("publish.finished"))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.path("jobId").asString()).isEqualTo(id);
          assertThat(e.path("reportDigest").asString()).isEqualTo(digest);
        });
    assertThat(Files.readString(log)).doesNotContain(token).doesNotContain(healthToken);
  }

  // ---------------------------------------------------------------------------------- helpers

  /** The JSON log lines of the current {@code serve} process with this event. */
  private List<JsonNode> events(String name) throws IOException {
    List<JsonNode> found = new ArrayList<>();
    for (String line : Files.readAllLines(log)) {
      if (line.startsWith("{")) {
        JsonNode node = E2EClient.JSON.readTree(line);
        if (name.equals(node.path("event").asString())) {
          found.add(node);
        }
      }
    }
    return found;
  }

  private record Result(int exit, String out, String err) {}

  private Result publish(
      Path report, @Nullable Path evidence, Path token, String base, String... extra)
      throws Exception {
    List<String> command =
        new ArrayList<>(
            List.of(
                java(),
                "-jar",
                jar.toString(),
                "publish",
                "--report",
                report.toString(),
                "--ofc",
                base,
                "--token-file",
                token.toString(),
                "--ofc-ca-file",
                StandInOfc.caPem().toString()));
    if (evidence != null) {
      command.addAll(List.of("--evidence-dir", evidence.toString()));
    }
    command.addAll(List.of(extra));
    Path out = Files.createTempFile(dir, "publish", ".out");
    Path err = Files.createTempFile(dir, "publish", ".err");
    Process process =
        new ProcessBuilder(command)
            .redirectOutput(out.toFile())
            .redirectError(err.toFile())
            .start();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
    return new Result(process.exitValue(), Files.readString(out), Files.readString(err));
  }

  private void startServe() throws Exception {
    port = freePort();
    log = dir.resolve("serve-" + UUID.randomUUID() + ".log");
    ProcessBuilder serve =
        new ProcessBuilder(java(), "-jar", jar.toString(), "serve")
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    Map<String, String> env = serve.environment();
    env.put("PORT", Integer.toString(port));
    env.put("OFE_DATA_DIR", dir.resolve("data").toString());
    env.put("OFE_JOB_DIR", dir.resolve("jobs").toString());
    env.put("OFE_ISSUER", AppendixAEvaluation.ISSUER);
    env.put("OFE_SIGNING_KEY_FILE", key.toString());
    env.put("OFE_PLUGIN_DIR", plugins.toString());
    env.put("OFE_ARTIFACT_DIRS", artifacts.toString());
    env.put("OFE_DOWNLOAD_ALLOWLIST", "localhost");
    env.put("OFE_DOWNLOAD_CA_FILE", TestTls.get().caPem().toString());
    env.put("OFE_CHECKS_RUNNER", "local");
    env.put("OFE_BIND", "127.0.0.1");
    env.put("HEALTH_TOKEN_FILE", healthTokenFile.toString());
    env.put("OFE_OFC_BASE_URL", ofc.baseUrl());
    env.put("OFE_OFC_TOKEN_FILE", tokenFile.toString());
    env.put("OFE_OFC_CA_FILE", StandInOfc.caPem().toString());
    env.put("OFE_OFC_RETRY_FOR", "PT10M");
    ofe = serve.start();
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (System.nanoTime() < end) {
      if (!ofe.isAlive()) {
        throw new AssertionError("ofe serve exited: " + Files.readString(log));
      }
      try {
        if (send("/readyz", false).statusCode() == 200) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(200);
    }
    throw new AssertionError("ofe serve did not become ready: " + Files.readString(log));
  }

  private void stopServe() throws InterruptedException {
    Process process = ofe;
    if (process != null) {
      process.destroy();
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
      ofe = null;
    }
  }

  private String submit() {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/jobs"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(order()))
            .build();
    HttpResponse<String> response = call(request);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
    contract.assertMatches("post", "/v1/jobs", response);
    return E2EClient.JSON.readTree(response.body()).path("id").asString();
  }

  private JsonNode job(String id) {
    HttpResponse<String> response = send("/v1/jobs/" + id, false);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    contract.assertMatches("get", "/v1/jobs/{id}", response);
    return E2EClient.JSON.readTree(response.body());
  }

  private JsonNode awaitStatus(String id) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      JsonNode job = job(id);
      if (job.path("status").asString().equals("succeeded")) {
        return job;
      }
      assertThat(job.path("status").asString()).isIn("queued", "running");
      Thread.sleep(100);
    }
    throw new AssertionError("job " + id + " did not succeed");
  }

  private JsonNode awaitPublication(String id, String status) throws InterruptedException {
    awaitStatus(id);
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      JsonNode job = job(id);
      if (job.path("publication").path("status").asString().equals(status)) {
        return job;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("publication of " + id + " did not become " + status);
  }

  private JsonNode health() {
    HttpResponse<String> response = send("/health", true);
    contract.assertMatches("get", "/health", response);
    return E2EClient.JSON.readTree(response.body());
  }

  private HttpResponse<String> send(String path, boolean withHealthToken) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .GET();
    if (withHealthToken) {
      request.header("Authorization", "Bearer " + healthToken);
    }
    return call(request.build());
  }

  private static HttpResponse<String> call(HttpRequest request) {
    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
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

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

  private static String java() {
    return Path.of(System.getProperty("java.home"), "bin", "java").toString();
  }
}
