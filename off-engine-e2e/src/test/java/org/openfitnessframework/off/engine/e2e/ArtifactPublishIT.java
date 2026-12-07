package org.openfitnessframework.off.engine.e2e;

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
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import org.openfitnessframework.off.engine.report.MethodDocument;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-18 AC-7 to AC-14 with the runnable JAR: {@code ofe serve} publishes the OFE's own artifact
 * set to the stand-in OFC at every start, and {@code ofe publish --artifacts} does it from the CLI.
 * Every {@code /health} answer is checked against the served {@code openapi.yaml}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ArtifactPublishIT {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final String CONFIG_ID = "https://e2e.example/ofe/check-configuration/1";

  private Path dir;
  private Path jar;
  private Path key;
  private Path tokenFile;
  private Path healthTokenFile;
  private Path configuration;
  private String token;
  private String healthToken;
  private StandInOfc ofc;
  private @Nullable Process ofe;
  private Path log = Path.of("serve.log");
  private int port;
  private @Nullable ApiContract contract;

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
    configuration =
        Files.writeString(
            dir.resolve("check-configuration.json"),
            "{\"id\":\"" + CONFIG_ID + "\",\"checks\":{}}");
    key = dir.resolve("keys/signing-key.jwk");
    Files.createDirectories(key.getParent());
    Result keys =
        ofe(
            Map.of(),
            "keys",
            "generate",
            "--issuer",
            "https://e2e.example/issuer",
            "--out",
            key.toString());
    assertThat(keys.exit()).as(keys.err()).isZero();
  }

  @AfterAll
  void tearDown() throws Exception {
    stopServe();
    if (ofc != null) {
      assertThat(ofc.violations()).isEmpty();
      ofc.close();
    }
  }

  // ------------------------------------------------------------------------------------ tests

  @Test
  @Order(1)
  @DisplayName("serve publishes the whole set to an empty OFC at start, then finds it held")
  void serveStoresThenHolds() throws Exception {
    startServe();
    JsonNode entry = awaitArtifacts("published");
    assertThat(entry.path("status").asString()).isEqualTo("up");
    assertThat(ofc.digests(ManifestFormat.ID))
        .containsExactly(ManifestFormat.v1().ref().digest().value());
    assertThat(ofc.digests(MethodDocument.ID))
        .containsExactly(MethodDocument.v1().ref().digest().value());
    assertThat(ofc.digests(OfeDefinitions.SCHEMA_CONFORMITY.id()))
        .containsExactly(OfeDefinitions.SCHEMA_CONFORMITY.digest().value());
    assertThat(ofc.digests(OfeDefinitions.ATTRIBUTE_COMPLETENESS.id()))
        .containsExactly(OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest().value());
    assertThat(ofc.digests(CONFIG_ID))
        .containsExactly(Digests.sha256(Files.readAllBytes(configuration)).value());
    assertThat(events("artifacts.published"))
        .singleElement()
        .satisfies(e -> assertThat(e.path("stored").asLong()).isEqualTo(5));

    stopServe();
    long posts = posts();
    startServe();
    awaitArtifacts("published");
    assertThat(events("artifacts.published"))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.path("held").asLong()).isEqualTo(5);
          assertThat(e.path("stored").asLong()).isZero();
        });
    assertThat(posts()).isEqualTo(posts);
    assertThat(Files.readString(log)).doesNotContain(token).doesNotContain(healthToken);
  }

  @Test
  @Order(2)
  @DisplayName("a check configuration changed under the same id is a collision; nothing is sent")
  void changedConfigurationCollides() throws Exception {
    stopServe();
    // the same id, other bytes
    Files.writeString(configuration, "{\"id\": \"" + CONFIG_ID + "\", \"checks\": {}}");
    long posts = posts();
    startServe();
    JsonNode entry = awaitArtifacts("failed");
    assertThat(entry.path("status").asString()).isEqualTo("up");
    assertThat(entry.path("artifacts").path("code").asString()).isEqualTo("ARTIFACT_ID_COLLISION");
    assertThat(entry.path("artifacts").path("collisions").get(0).asString()).isEqualTo(CONFIG_ID);
    assertThat(events("artifacts.collision"))
        .singleElement()
        .satisfies(e -> {
          assertThat(e.path("level").asString()).isEqualTo("WARN");
          assertThat(e.path("ids").get(0).asString()).isEqualTo(CONFIG_ID);
          assertThat(e.path("message").asString()).contains("needs a new id");
        });
    assertThat(posts()).isEqualTo(posts);
    // jobs and readiness do not depend on it
    assertThat(send("/readyz", false).statusCode()).isEqualTo(200);
    stopServe();
  }

  @Test
  @Order(3)
  @DisplayName("ofe publish --artifacts exits 0, 1, 2 and 4")
  void publishArtifactsCommand() throws Exception {
    Map<String, String> env = Map.of("OFE_CHECK_CONFIGURATION_FILE", configuration.toString());
    Result collision = publishArtifacts(env, ofc.baseUrl());
    assertThat(collision.exit()).as(collision.err()).isEqualTo(1);
    assertThat(collision.err()).contains("ARTIFACT_ID_COLLISION").contains(CONFIG_ID);
    assertThat(collision.out()).contains("configuration " + CONFIG_ID).contains(" collision\n");

    Result held = publishArtifacts(Map.of(), ofc.baseUrl(), "--json");
    assertThat(held.exit()).as(held.err()).isZero();
    JsonNode doc = E2EClient.JSON.readTree(held.out());
    assertThat(doc.path("status").asString()).isEqualTo("published");
    assertThat(doc.path("artifacts")).hasSize(4);
    for (JsonNode item : doc.path("artifacts")) {
      assertThat(item.path("result").asString()).isEqualTo("held");
    }

    Result both =
        publishArtifacts(Map.of(), ofc.baseUrl(), "--report", dir.resolve("r.jws").toString());
    assertThat(both.exit()).isEqualTo(2);

    long lookups = ofc.count(Op.LOOKUP);
    Result unavailable =
        publishArtifacts(Map.of(), "https://localhost:" + freePort() + "/", "--retry-for", "PT2S");
    assertThat(unavailable.exit()).isEqualTo(4);
    assertThat(unavailable.err()).contains("OFC_UNREACHABLE");
    assertThat(ofc.count(Op.LOOKUP)).isEqualTo(lookups);
    assertThat(unavailable.err() + held.err() + collision.err()).doesNotContain(token);
  }

  // ---------------------------------------------------------------------------------- helpers

  private long posts() {
    return ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION);
  }

  private record Result(int exit, String out, String err) {}

  private Result ofe(Map<String, String> env, String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of(java(), "-jar", jar.toString()));
    command.addAll(List.of(args));
    Path out = Files.createTempFile(dir, "ofe", ".out");
    Path err = Files.createTempFile(dir, "ofe", ".err");
    ProcessBuilder builder =
        new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile());
    builder.environment().putAll(env);
    Process process = builder.start();
    assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
    return new Result(process.exitValue(), Files.readString(out), Files.readString(err));
  }

  private Result publishArtifacts(Map<String, String> env, String base, String... extra)
      throws Exception {
    List<String> args =
        new ArrayList<>(
            List.of(
                "publish",
                "--artifacts",
                "--ofc",
                base,
                "--token-file",
                tokenFile.toString(),
                "--ofc-ca-file",
                StandInOfc.caPem().toString()));
    args.addAll(List.of(extra));
    return ofe(env, args.toArray(String[]::new));
  }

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
    env.put("OFE_ISSUER", "https://e2e.example/issuer");
    env.put("OFE_SIGNING_KEY_FILE", key.toString());
    env.put("OFE_CHECKS_RUNNER", "local");
    env.put("OFE_BIND", "127.0.0.1");
    env.put("HEALTH_TOKEN_FILE", healthTokenFile.toString());
    env.put("OFE_CHECK_CONFIGURATION_FILE", configuration.toString());
    env.put("OFE_OFC_BASE_URL", ofc.baseUrl());
    env.put("OFE_OFC_TOKEN_FILE", tokenFile.toString());
    env.put("OFE_OFC_CA_FILE", StandInOfc.caPem().toString());
    env.put("OFE_OFC_RETRY_FOR", "PT10M");
    ofe = serve.start();
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (System.nanoTime() < end) {
      Process process = Objects.requireNonNull(ofe);
      if (!process.isAlive()) {
        throw new AssertionError("ofe serve exited: " + Files.readString(log));
      }
      try {
        if (send("/readyz", false).statusCode() == 200) {
          if (contract == null) {
            contract =
                new ApiContract(E2EClient.JSON.readTree(send("/openapi.json", false).body()));
          }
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

  private JsonNode awaitArtifacts(String status) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    JsonNode entry = null;
    while (System.nanoTime() < end) {
      entry = health().path("checks").path("ofc");
      if (status.equals(entry.path("artifacts").path("status").asString())) {
        return entry;
      }
      assertThat(entry.path("artifacts").path("status").asString()).isIn("pending", status);
      Thread.sleep(200);
    }
    throw new AssertionError("artifacts did not become " + status + ": " + entry);
  }

  private JsonNode health() {
    HttpResponse<String> response = send("/health", true);
    Objects.requireNonNull(contract).assertMatches("get", "/health", response);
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

  private static String java() {
    return Path.of(System.getProperty("java.home"), "bin", "java").toString();
  }
}
