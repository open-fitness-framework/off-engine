package org.openfitnessframework.off.engine.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
 * PROJ-13 AC-27: the job API end to end. The runnable JAR runs as a separate process ({@code ofe
 * serve}) behind a test gateway: the test serves the gateway's JWKS itself (over HTTPS with a CA of
 * its own, named by {@code gatewayCaFile}, PROJ-28) and signs tokens with ES256 and RS256 keys
 * generated here. The data comes from an HTTPS test server whose CA is generated at test time; the
 * OFE's signing key is generated with {@code ofe keys generate}. Every response is checked against
 * the served OpenAPI document (AC-25). No private key is committed.
 */
// Nimbus's claims take java.util.Date
@SuppressWarnings("JavaUtilDate")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JobApiIT {

  static final String GATEWAY = "https://gateway.test.example";
  static final String AUDIENCE = "https://issuer.test.example/";
  static final String PUBLIC_BASE_URL = "https://issuer.test.example/";
  static final String ROLE = "ofe:submit";
  static final String SUBJECT = "github|1001";
  static final String OTHER = "github|2002";

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private ECKey ec;
  private RSAKey rsa;
  private ECKey stranger;
  private HttpsServer gateway;
  private TestHttpsServer data;
  private final CountDownLatch slow = new CountDownLatch(1);
  private @Nullable Process ofe;
  private Path log;
  private int port;
  private ApiContract contract;
  private ArtifactRef profile;

  @BeforeAll
  void startTheService(@TempDir Path dir) throws Exception {
    ec = new ECKeyGenerator(Curve.P_256).keyID("gateway-ec").generate();
    rsa = new RSAKeyGenerator(2048).keyID("gateway-rsa").generate();
    stranger = new ECKeyGenerator(Curve.P_256).keyID("gateway-ec").generate();

    byte[] jwks =
        new JWKSet(List.<JWK>of(ec.toPublicJWK(), rsa.toPublicJWK())).toString().getBytes(UTF_8);
    TestTls gatewayTls =
        TestTls.create(Files.createDirectories(dir.resolve("gateway-tls")), "localhost");
    gateway = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    gateway.setHttpsConfigurator(new HttpsConfigurator(gatewayTls.trustedServer()));
    gateway.createContext(
        "/jwks",
        exchange -> {
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, jwks.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(jwks);
          }
        });
    gateway.start();

    data = new TestHttpsServer();
    data.ok("/data/buildings.csv", AppendixAFixtures.resource(AppendixAFixtures.CSV));
    data.route(
        "/data/slow.csv",
        (request, out) -> {
          slow.await(60, TimeUnit.SECONDS);
          out.write(
              TestHttpsServer.response(
                  200, Map.of(), AppendixAFixtures.resource(AppendixAFixtures.CSV)));
        });

    Path artifacts = Files.createDirectories(dir.resolve("artifacts"));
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
    Path plugins = dir.resolve("plugins");
    AppendixAPlugin.write(plugins);
    Path key = dir.resolve("keys/signing-key.jwk");
    Files.createDirectories(key.getParent());

    Path jar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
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

    port = freePort();
    log = dir.resolve("serve.log");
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
    env.put("OFE_PUBLIC_BASE_URL", PUBLIC_BASE_URL);
    env.put("OFE_GATEWAY_ISSUER", GATEWAY);
    env.put("OFE_GATEWAY_AUDIENCE", AUDIENCE);
    env.put(
        "OFE_GATEWAY_JWKS_URL", "https://localhost:" + gateway.getAddress().getPort() + "/jwks");
    env.put("OFE_GATEWAY_CA_FILE", gatewayTls.caPem().toString());
    env.put("OFE_GATEWAY_ROLE_CLAIM", "roles");
    env.put("OFE_GATEWAY_ROLE_VALUE", ROLE);
    env.put("OFE_JOB_WORKERS", "1");
    ofe = serve.start();
    awaitReady();
    awaitGatewayKeys();
    contract =
        new ApiContract(E2EClient.JSON.readTree(send("GET", "/openapi.json", null, null).body()));
  }

  @AfterAll
  void stopTheService() throws Exception {
    slow.countDown();
    Process process = ofe;
    if (process != null) {
      process.destroy();
      if (!process.waitFor(30, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    }
    if (gateway != null) {
      gateway.stop(0);
    }
    if (data != null) {
      data.close();
    }
  }

  // ------------------------------------------------------------------------------------ tests

  @Test
  @DisplayName("submit, poll, list and download the report with an ES256 token")
  void submitPollListAndDownload() throws Exception {
    String token = token(ec, JWSAlgorithm.ES256, c -> {});
    HttpResponse<String> submitted = send("POST", "/v1/jobs", order("/data/buildings.csv"), token);
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    contract.assertMatches("post", "/v1/jobs", submitted);
    JsonNode job = E2EClient.JSON.readTree(submitted.body());
    String id = job.path("id").asString();
    assertThat(submitted.headers().firstValue("Location"))
        .hasValue(PUBLIC_BASE_URL + "v1/jobs/" + id);

    JsonNode done = await(id, token);
    assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("succeeded");
    assertThat(done.path("links").path("report").asString())
        .isEqualTo(PUBLIC_BASE_URL + "v1/jobs/" + id + "/report");

    HttpResponse<String> list = send("GET", "/v1/jobs", null, token);
    assertThat(list.statusCode()).isEqualTo(200);
    contract.assertMatches("get", "/v1/jobs", list);
    List<String> ids = new ArrayList<>();
    E2EClient.JSON
        .readTree(list.body())
        .path("jobs")
        .forEach(j -> ids.add(j.path("id").asString()));
    assertThat(ids).contains(id);

    HttpResponse<String> report = send("GET", "/v1/jobs/" + id + "/report", null, token);
    assertThat(report.statusCode()).isEqualTo(200);
    contract.assertMatches("get", "/v1/jobs/{id}/report", report);
    assertThat(report.headers().firstValue("Content-Type")).hasValue("application/vc+jwt");

    HttpResponse<String> jwks = send("GET", "/.well-known/jwks.json", null, null);
    contract.assertMatches("get", "/.well-known/jwks.json", jwks);
    assertThat(send("GET", "/ofe", null, null).body()).isEqualTo(jwks.body());
    Validation<VerifiedReport> verified =
        AppendixAEvaluation.fromJwks(jwks.body().getBytes(UTF_8))
            .verify(report.body().getBytes(UTF_8));
    assertThat(verified.violations()).isEmpty();
    assertThat(verified.value().credential().id())
        .isEqualTo(done.path("report").path("id").asString());
    assertThat(Digests.sha256(report.body().getBytes(UTF_8)).value())
        .isEqualTo(done.path("report").path("jws").path("digest").path("value").asString());
  }

  @Test
  @DisplayName("an RS256 token works; another subject's job is 404 and not listed")
  void anotherSubjectSeesNothing() throws Exception {
    String owner = token(rsa, JWSAlgorithm.RS256, c -> {});
    HttpResponse<String> submitted = send("POST", "/v1/jobs", order("/data/buildings.csv"), owner);
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    String id = E2EClient.JSON.readTree(submitted.body()).path("id").asString();
    await(id, owner);

    String other = token(ec, JWSAlgorithm.ES256, c -> c.subject(OTHER));
    for (String path : List.of("/v1/jobs/" + id, "/v1/jobs/" + id + "/report")) {
      HttpResponse<String> response = send("GET", path, null, other);
      assertThat(response.statusCode()).isEqualTo(404);
      assertThat(problemCode(response)).isEqualTo("NOT_FOUND");
      contract.assertMatches(
          "get", path.endsWith("report") ? "/v1/jobs/{id}/report" : "/v1/jobs/{id}", response);
    }
    HttpResponse<String> cancel = send("DELETE", "/v1/jobs/" + id, null, other);
    assertThat(cancel.statusCode()).isEqualTo(404);
    contract.assertMatches("delete", "/v1/jobs/{id}", cancel);
    HttpResponse<String> list = send("GET", "/v1/jobs", null, other);
    contract.assertMatches("get", "/v1/jobs", list);
    assertThat(list.body()).doesNotContain(id);
  }

  @Test
  @DisplayName("401 without a token, with a foreign key, an expired token or the wrong audience")
  void unauthorized() throws Exception {
    List<@Nullable String> tokens = new ArrayList<>();
    tokens.add(null);
    tokens.add(token(stranger, JWSAlgorithm.ES256, c -> {}));
    tokens.add(
        token(
            ec,
            JWSAlgorithm.ES256,
            c -> c.expirationTime(Date.from(Instant.now().minusSeconds(600)))));
    tokens.add(token(ec, JWSAlgorithm.ES256, c -> c.audience("https://elsewhere.example")));
    for (String token : tokens) {
      HttpResponse<String> response = send("GET", "/v1/jobs", null, token);
      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(problemCode(response)).isEqualTo("UNAUTHORIZED");
      assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
      contract.assertMatches("get", "/v1/jobs", response);
    }
    HttpResponse<String> submit = send("POST", "/v1/jobs", order("/data/buildings.csv"), null);
    assertThat(submit.statusCode()).isEqualTo(401);
    contract.assertMatches("post", "/v1/jobs", submit);
  }

  @Test
  @DisplayName("403 for a token without the submit role; reading still works")
  void forbidden() throws Exception {
    String reader = token(ec, JWSAlgorithm.ES256, c -> c.claim("roles", List.of("ofe:read")));
    HttpResponse<String> submit = send("POST", "/v1/jobs", order("/data/buildings.csv"), reader);
    assertThat(submit.statusCode()).isEqualTo(403);
    assertThat(problemCode(submit)).isEqualTo("FORBIDDEN");
    contract.assertMatches("post", "/v1/jobs", submit);
    HttpResponse<String> list = send("GET", "/v1/jobs", null, reader);
    assertThat(list.statusCode()).isEqualTo(200);
  }

  @Test
  @DisplayName("422 for an invalid order and for a local path; no job is created")
  void invalidOrders() throws Exception {
    String token = token(ec, JWSAlgorithm.ES256, c -> c.subject("github|3003"));
    HttpResponse<String> blocked =
        send("POST", "/v1/jobs", orderAt("http://data.example.org/a.csv"), token);
    assertThat(blocked.statusCode()).isEqualTo(422);
    assertThat(problemCode(blocked)).isEqualTo("ORDER_INVALID");
    contract.assertMatches("post", "/v1/jobs", blocked);
    HttpResponse<String> local =
        send("POST", "/v1/jobs", orderWith("{\"path\":\"/etc/passwd\"}"), token);
    assertThat(local.statusCode()).isEqualTo(422);
    contract.assertMatches("post", "/v1/jobs", local);
    HttpResponse<String> list = send("GET", "/v1/jobs", null, token);
    assertThat(E2EClient.JSON.readTree(list.body()).path("jobs").size()).isZero();
  }

  @Test
  @DisplayName("cancel a running and a queued job; a cancelled job has no report")
  void cancel() throws Exception {
    String token = token(ec, JWSAlgorithm.ES256, c -> c.subject("github|4004"));
    try {
      String running = submit(order("/data/slow.csv"), token);
      awaitStatus(running, token, "running");
      String queued = submit(order("/data/buildings.csv"), token);
      assertThat(job(queued, token).path("status").asString()).isEqualTo("queued");

      HttpResponse<String> cancelQueued = send("DELETE", "/v1/jobs/" + queued, null, token);
      assertThat(cancelQueued.statusCode()).isEqualTo(200);
      contract.assertMatches("delete", "/v1/jobs/{id}", cancelQueued);
      assertThat(E2EClient.JSON.readTree(cancelQueued.body()).path("status").asString())
          .isEqualTo("cancelled");

      HttpResponse<String> cancelRunning = send("DELETE", "/v1/jobs/" + running, null, token);
      assertThat(cancelRunning.statusCode()).isEqualTo(200);
      assertThat(E2EClient.JSON.readTree(cancelRunning.body()).path("status").asString())
          .isEqualTo("cancelled");

      HttpResponse<String> report = send("GET", "/v1/jobs/" + running + "/report", null, token);
      assertThat(report.statusCode()).isEqualTo(409);
      assertThat(problemCode(report)).isEqualTo("JOB_NOT_SUCCEEDED");
      contract.assertMatches("get", "/v1/jobs/{id}/report", report);

      HttpResponse<String> again = send("DELETE", "/v1/jobs/" + running, null, token);
      assertThat(again.statusCode()).isEqualTo(409);
      assertThat(problemCode(again)).isEqualTo("JOB_FINISHED");
      contract.assertMatches("delete", "/v1/jobs/{id}", again);
    } finally {
      slow.countDown();
    }
  }

  // ---------------------------------------------------------------------------------- helpers

  private String order(String dataPath) {
    return orderAt(data.url(dataPath));
  }

  private String orderAt(String url) {
    return orderWith("{\"url\":\"" + url + "\"}");
  }

  private String orderWith(String location) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"assetId\":\"https://data.city.example/buildings\","
        + "\"representationId\":\"https://data.city.example/buildings/csv\","
        + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
        + "\"location\":"
        + location
        + "},\"profile\":"
        + new String(Jcs.write(profile.toJson()).value(), UTF_8)
        + "}";
  }

  private String token(JWK key, JWSAlgorithm alg, Consumer<JWTClaimsSet.Builder> claims)
      throws Exception {
    Instant now = Instant.now();
    JWTClaimsSet.Builder builder =
        new JWTClaimsSet.Builder()
            .issuer(GATEWAY)
            .audience(AUDIENCE)
            .subject(SUBJECT)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .claim("roles", List.of(ROLE));
    claims.accept(builder);
    JWSSigner signer = key instanceof ECKey e ? new ECDSASigner(e) : new RSASSASigner((RSAKey) key);
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(alg).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(),
            builder.build());
    jwt.sign(signer);
    return jwt.serialize();
  }

  private String submit(String order, String token) {
    HttpResponse<String> response = send("POST", "/v1/jobs", order, token);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
    return E2EClient.JSON.readTree(response.body()).path("id").asString();
  }

  private JsonNode job(String id, String token) {
    HttpResponse<String> response = send("GET", "/v1/jobs/" + id, null, token);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    contract.assertMatches("get", "/v1/jobs/{id}", response);
    return E2EClient.JSON.readTree(response.body());
  }

  /** Polls until the job has finished (at most 60 s). */
  private JsonNode await(String id, String token) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      JsonNode job = job(id, token);
      String status = job.path("status").asString();
      if (!status.equals("queued") && !status.equals("running")) {
        return job;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  private void awaitStatus(String id, String token, String status) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      if (job(id, token).path("status").asString().equals(status)) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("job " + id + " did not become " + status);
  }

  private static String problemCode(HttpResponse<String> response) {
    return E2EClient.JSON.readTree(response.body()).path("code").asString();
  }

  private HttpResponse<String> send(
      String method, String path, @Nullable String body, @Nullable String token) {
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
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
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

  private void awaitReady() throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    Process process = Objects.requireNonNull(ofe);
    while (System.nanoTime() < end) {
      if (!process.isAlive()) {
        throw new AssertionError("ofe serve exited: " + Files.readString(log));
      }
      try {
        if (send("GET", "/readyz", null, null).statusCode() == 200) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(200);
    }
    throw new AssertionError("ofe serve did not become ready: " + Files.readString(log));
  }

  /** The gateway's JWKS is fetched in the background: job requests answer 503 until it is there. */
  private void awaitGatewayKeys() throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (send("GET", "/v1/jobs", null, null).statusCode() == 503) {
      if (System.nanoTime() > end) {
        throw new AssertionError("no gateway keys: " + Files.readString(log));
      }
      Thread.sleep(100);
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
