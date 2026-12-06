package org.openfitnessframework.off.engine.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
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
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-15 AC-8 with the runnable JAR: {@code ofe serve} behind a test gateway, {@code ofe runner}
 * and {@code ofe assess} run a full job whose external check returns known values (parameters,
 * details, limitations, evidence contents) and writes to stderr; the bearer token, the OFE's
 * signing key and a secret in the download URL's query are known too. No log line of the three
 * contains any of them; the check's stderr (PROJ-11) and the URL's scheme, host and path are
 * allowed. The log lines of serve and runner are JSON (AC-1) and the runner's lines for the job
 * carry the request id the client sent (AC-5). Every key and token is generated at test time.
 */
// Nimbus's claims take java.util.Date
@SuppressWarnings("JavaUtilDate")
class LogLeakIT {

  private static final String GATEWAY = "https://gateway.test.example";
  private static final String AUDIENCE = "https://issuer.test.example/";
  private static final String ISSUER = "https://issuer.test.example/ofe";
  private static final String CHECK_ID = "https://example.org/checks/leak-probe";
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  @TempDir Path dir;
  private final List<Process> processes = new ArrayList<>();
  private @Nullable HttpServer gateway;
  private @Nullable TestHttpsServer data;
  private int port;

  // the values that must never reach a log line
  private final String parameter = "layer-" + UUID.randomUUID();
  private final String detail = "detail-" + UUID.randomUUID();
  private final String limitation = "limitation-" + UUID.randomUUID();
  private final String evidence = "evidence-" + UUID.randomUUID();
  private final String querySecret = "sig" + UUID.randomUUID().toString().replace("-", "");
  private final String stderrMarker = "stderr-" + UUID.randomUUID();

  @AfterEach
  void stopEverything() throws InterruptedException, IOException {
    for (Process process : processes) {
      if (process.isAlive()) {
        process.destroy();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      }
    }
    if (gateway != null) {
      gateway.stop(0);
    }
    if (data != null) {
      data.close();
    }
  }

  @Test
  void noLogLineContainsRecordValuesTokensKeysOrQueryStrings() throws Exception {
    Path jar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
    ECKey gatewayKey = new ECKeyGenerator(Curve.P_256).keyID("gateway-ec").generate();
    byte[] jwks = new JWKSet(gatewayKey.toPublicJWK()).toString().getBytes(UTF_8);
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/jwks",
        exchange -> {
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, jwks.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(jwks);
          }
        });
    server.start();
    gateway = server;
    TestHttpsServer https = new TestHttpsServer();
    https.ok("/data/layer.csv", "id,value\n1,10\n".getBytes(UTF_8));
    data = https;
    String url = https.url("/data/layer.csv") + "?token=" + querySecret;

    TestDefinitions.Definition definition =
        TestDefinitions.measurement("https://example.org/def/leak-probe");
    Path checks = externalCheck(definition);
    Path key = dir.resolve("keys/signing-key.jwk");
    Files.createDirectories(key.getParent());
    assertThat(
            run(
                jar,
                Map.of(),
                dir.resolve("keys.log"),
                "keys",
                "generate",
                "--issuer",
                ISSUER,
                "--out",
                key.toString()))
        .isZero();
    String privateKey = E2EClient.JSON.readTree(Files.readString(key)).path("d").asString();
    assertThat(privateKey).hasSizeGreaterThan(20);

    Path jobs = Files.createDirectories(dir.resolve("jobs"));
    Path state = Files.createDirectories(dir.resolve("runner-state"));
    Map<String, String> common =
        Map.of(
            "OFE_EXTERNAL_CHECKS_DIR", checks.toString(),
            "OFE_JOB_DIR", jobs.toString(),
            "OFE_LOG_LEVEL", "DEBUG");

    // ofe serve and ofe runner, JSON lines on stdout
    port = freePort();
    Map<String, String> serveEnv = new java.util.HashMap<>(common);
    serveEnv.putAll(
        Map.ofEntries(
            Map.entry("PORT", Integer.toString(port)),
            Map.entry("OFE_DATA_DIR", dir.resolve("data").toString()),
            Map.entry("OFE_ISSUER", ISSUER),
            Map.entry("OFE_SIGNING_KEY_FILE", key.toString()),
            Map.entry("OFE_DOWNLOAD_ALLOWLIST", "localhost"),
            Map.entry("OFE_DOWNLOAD_CA_FILE", TestTls.get().caPem().toString()),
            Map.entry("OFE_BIND", "127.0.0.1"),
            Map.entry("OFE_PUBLIC_BASE_URL", AUDIENCE),
            Map.entry("OFE_EVIDENCE_BASE_URL", AUDIENCE + "evidence/"),
            Map.entry("OFE_GATEWAY_ISSUER", GATEWAY),
            Map.entry("OFE_GATEWAY_AUDIENCE", AUDIENCE),
            Map.entry(
                "OFE_GATEWAY_JWKS_URL",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks"),
            Map.entry("OFE_GATEWAY_ROLE_CLAIM", "roles"),
            Map.entry("OFE_GATEWAY_ROLE_VALUE", "ofe:submit"),
            Map.entry("OFE_METRICS_ENABLED", "true"),
            Map.entry("OFE_METRICS_PORT", Integer.toString(freePort()))));
    Path serveOut = dir.resolve("serve.out");
    Path serveErr = dir.resolve("serve.err");
    start(jar, serveEnv, serveOut, serveErr, "serve");
    Path runnerOut = dir.resolve("runner.out");
    Path runnerErr = dir.resolve("runner.err");
    start(jar, common, runnerOut, runnerErr, "runner", "--state-dir", state.toString());
    awaitReady(serveOut);

    String order = order(url, definition);
    String token = token(gatewayKey);
    // a refused request with the token in another place and a forged address
    assertThat(send("GET", "/v1/jobs", null, "Bearer x" + token, "203.0.113.9").statusCode())
        .isEqualTo(401);
    HttpResponse<String> submitted = send("POST", "/v1/jobs", order, "Bearer " + token, null);
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    String id = E2EClient.JSON.readTree(submitted.body()).path("id").asString();
    JsonNode done = await(id, token);
    assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("succeeded");
    String report = send("GET", "/v1/jobs/" + id + "/report", null, "Bearer " + token, null).body();
    assertThat(payload(report)).contains(parameter, detail, limitation, AUDIENCE + "evidence/");

    // ofe assess: the CLI logs to stderr
    Path orderFile = dir.resolve("order.json");
    Files.writeString(orderFile, order);
    Map<String, String> assessEnv = new java.util.HashMap<>(serveEnv);
    assessEnv.remove("OFE_JOB_DIR");
    Path assessErr = dir.resolve("assess.err");
    assertThat(
            run(
                jar,
                assessEnv,
                assessErr,
                "--log-level",
                "debug",
                "assess",
                "--order",
                orderFile.toString(),
                "--out",
                dir.resolve("report.jws").toString(),
                "--evidence-dir",
                dir.resolve("evidence").toString()))
        .as(Files.readString(assessErr))
        .isZero();
    assertThat(evidenceFiles(dir.resolve("evidence"))).contains(evidence);

    Map<String, String> logs = new java.util.LinkedHashMap<>();
    for (Path log : List.of(serveOut, serveErr, runnerOut, runnerErr, assessErr)) {
      logs.put(log.getFileName().toString(), Files.readString(log));
    }
    // the logs are not empty: every part of the job was logged
    assertThat(logs.get("serve.out"))
        .contains("\"event\":\"job.finished\"", "\"event\":\"http.request\"")
        .contains("\"event\":\"auth.rejected\"", "\"forwardedFor\":\"203.0.113.9\"")
        .contains("\"event\":\"download.finished\"", "\"event\":\"check.finished\"")
        .contains("\"url\":\"https://localhost/data/layer.csv\"");
    assertThat(logs.get("runner.out")).contains("\"event\":\"runner.job_finished\"");
    assertThat(logs.get("assess.err")).contains("report.issued", "check.finished");

    // AC-1: stdout of serve and runner is JSON lines; AC-5: the runner's lines carry the id
    String requestId = submitted.headers().firstValue("X-Request-Id").orElseThrow();
    for (String name : List.of("serve.out", "runner.out")) {
      for (String line : Objects.requireNonNull(logs.get(name)).lines().toList()) {
        JsonNode json = E2EClient.JSON.readTree(line);
        assertThat(json.path("ts").asString()).as(line).endsWith("Z");
        assertThat(json.path("level").asString()).as(line).isNotEmpty();
        assertThat(json.path("event").asString()).as(line).isNotEmpty();
      }
    }
    assertThat(Objects.requireNonNull(logs.get("runner.out")).lines())
        .filteredOn(l -> l.contains("\"event\":\"runner.job_started\""))
        .singleElement()
        .satisfies(l -> assertThat(l).contains("\"requestId\":\"" + requestId + "\""));

    // AC-8
    List<String> secrets = new ArrayList<>(List.of(token, privateKey, querySecret));
    secrets.addAll(List.of(token.split("\\.", -1)));
    secrets.addAll(List.of(parameter, detail, limitation, evidence));
    for (Map.Entry<String, String> log : logs.entrySet()) {
      for (String secret : secrets) {
        assertThat(log.getValue()).as(log.getKey() + " leaks a secret").doesNotContain(secret);
      }
    }
  }

  // ---------------------------------------------------------------------------------- helpers

  /** An external check (Python) that returns the known values and writes to stderr. */
  private Path externalCheck(TestDefinitions.Definition definition) throws IOException {
    Path root = Files.createDirectories(dir.resolve("checks"));
    Path check = Files.createDirectories(root.resolve("leak-probe"));
    Files.writeString(
        check.resolve("check.json"),
        "{\"id\":\""
            + CHECK_ID
            + "\",\"version\":\"1.0.0\",\"protocol\":\""
            + CheckProtocol.ID
            + "\",\"definitions\":["
            + new String(Jcs.write(definition.ref().toJson()).value(), UTF_8)
            + "],\"command\":[\"./check.py\"]}");
    Path definitions = Files.createDirectories(check.resolve("definitions"));
    Files.write(definitions.resolve("definition-0.json"), definition.bytes());
    Path script = check.resolve("check.py");
    Files.writeString(
        script,
        """
        #!/usr/bin/env python3
        import json, os, sys
        req = json.loads(sys.stdin.buffer.read() or b'null')
        sys.stderr.write("%s\\n" % "STDERR")
        with open(os.path.join(req['outputDir'], 'probe.txt'), 'w') as f:
            f.write("EVIDENCE")
        sys.stdout.write(json.dumps({
            'protocol': "https://open-fitness-framework.org/ofe/check-protocol/v1",
            'result': {'kind': 'measurement', 'executionStatus': 'completed',
                       'value': {'type': 'integer', 'value': '7', 'unit': 'UNIT'}},
            'details': {'count': 7, 'note': "DETAIL"},
            'limitations': ["LIMITATION"],
            'evidence': [{'path': 'probe.txt', 'mediaType': 'text/plain', 'role': 'log',
                          'description': 'probe output'}]}))
        """
            .replace("STDERR", stderrMarker)
            .replace("EVIDENCE", evidence)
            .replace("DETAIL", detail)
            .replace("LIMITATION", limitation)
            .replace("UNIT", TestDefinitions.UNIT),
        UTF_8);
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
    return root;
  }

  private String order(String url, TestDefinitions.Definition definition) {
    String ref = new String(Jcs.write(definition.ref().toJson()).value(), UTF_8);
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"assetId\":\"https://data.example.org/a\",\"representationId\":"
        + "\"https://data.example.org/a/csv\",\"snapshotId\":\"https://data.example.org/a/s1\","
        + "\"location\":{\"url\":\""
        + url
        + "\"}},\"statements\":[{\"id\":\"probe\",\"definition\":"
        + ref
        + ",\"parameters\":{\"layer\":\""
        + parameter
        + "\"}}]}";
  }

  private static String token(ECKey key) throws Exception {
    Instant now = Instant.now();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.ES256)
                .keyID(key.getKeyID())
                .type(JOSEObjectType.JWT)
                .build(),
            new JWTClaimsSet.Builder()
                .issuer(GATEWAY)
                .audience(AUDIENCE)
                .subject("github|4242")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .claim("roles", List.of("ofe:submit"))
                .build());
    jwt.sign(new ECDSASigner(key));
    return jwt.serialize();
  }

  /** The decoded payload of a compact JWS. */
  private static String payload(String jws) {
    return new String(java.util.Base64.getUrlDecoder().decode(jws.split("\\.", -1)[1]), UTF_8);
  }

  private static List<String> evidenceFiles(Path directory) throws IOException {
    try (var files = Files.walk(directory)) {
      List<String> contents = new ArrayList<>();
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        contents.add(Files.readString(file));
      }
      return contents;
    }
  }

  private void start(Path jar, Map<String, String> env, Path out, Path err, String... args)
      throws IOException {
    List<String> command = new ArrayList<>(List.of(java(), "-jar", jar.toString()));
    command.addAll(List.of(args));
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile());
    builder.environment().keySet().removeIf(k -> k.startsWith("OFE_"));
    builder.environment().putAll(env);
    processes.add(builder.start());
  }

  private int run(Path jar, Map<String, String> env, Path err, String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of(java(), "-jar", jar.toString()));
    command.addAll(List.of(args));
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectOutput(dir.resolve(err.getFileName() + ".stdout").toFile())
            .redirectError(err.toFile());
    builder.environment().keySet().removeIf(k -> k.startsWith("OFE_"));
    builder.environment().putAll(env);
    Process process = builder.start();
    assertThat(process.waitFor(180, TimeUnit.SECONDS)).isTrue();
    return process.exitValue();
  }

  private HttpResponse<String> send(
      String method,
      String path,
      @Nullable String body,
      @Nullable String authorization,
      @Nullable String forwardedFor) {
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
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    if (forwardedFor != null) {
      request.header("X-Forwarded-For", forwardedFor);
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

  private void awaitReady(Path log) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < end) {
      for (Process process : processes) {
        if (!process.isAlive()) {
          throw new AssertionError("a process exited: " + Files.readString(log));
        }
      }
      try {
        if (send("GET", "/readyz", null, null, null).statusCode() == 200) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(200);
    }
    throw new AssertionError("ofe serve did not become ready: " + Files.readString(log));
  }

  private JsonNode await(String id, String token) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < end) {
      JsonNode job =
          E2EClient.JSON.readTree(
              send("GET", "/v1/jobs/" + id, null, "Bearer " + token, null).body());
      String status = job.path("status").asString();
      if (!status.equals("queued") && !status.equals("running")) {
        return job;
      }
      Thread.sleep(100);
    }
    throw new AssertionError("job " + id + " did not finish");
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
