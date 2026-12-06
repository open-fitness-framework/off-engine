package org.openfitnessframework.off.engine.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.report.AssessFixture;
import tools.jackson.databind.JsonNode;

/** The service without a gateway (subject local): job API, public endpoints, errors, headers. */
class OfeServerTest {

  @TempDir Path root;
  private ServerFixture fixture;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
  }

  @AfterEach
  void tearDown() throws IOException {
    fixture.close();
  }

  private static ServiceSettings settings(int queue, int workers, int perSubject) {
    return new ServiceSettings(
        "127.0.0.1",
        null,
        null,
        ServiceSettings.RUNNER_LOCAL,
        queue,
        workers,
        perSubject,
        Duration.ofHours(24),
        Duration.ofSeconds(5),
        ServiceSettings.DEFAULT_RUNNER_WAIT);
  }

  private OfeServer start() {
    return fixture.start(ServiceSettings.localDefaults());
  }

  private String base() {
    return "http://127.0.0.1:" + fixture.server().port() + "/";
  }

  // ------------------------------------------------------------------------------ operations

  @Test
  void livezAndReadyzAnswer200WithWritableDirectories() {
    start();
    HttpResponse<String> livez = fixture.get("/livez");
    HttpResponse<String> readyz = fixture.get("/readyz");

    assertThat(livez.statusCode()).isEqualTo(200);
    assertThat(livez.body()).isEqualTo("{\"status\":\"ok\"}");
    assertThat(livez.headers().firstValue("Content-Type"))
        .hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
    assertThat(readyz.statusCode()).isEqualTo(200);
    assertThat(root.resolve("data")).isDirectory();
    assertThat(root.resolve("jobs")).isDirectory();
  }

  @Test
  void readyzAnswers503WhenTheDataDirectoryIsNotWritable() throws Exception {
    Path data = Files.createDirectory(root.resolve("data"));
    Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      start();
      assertThat(fixture.get("/livez").statusCode()).isEqualTo(200);
      HttpResponse<String> readyz = fixture.get("/readyz");
      assertThat(readyz.statusCode()).isEqualTo(503);
      assertThat(readyz.body()).isEqualTo("{\"status\":\"unavailable\"}");
      Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxr-xr-x"));
      // Health results are reused for a short time (PROJ-3 EC-3), so readiness returns soon after.
      long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (fixture.get("/readyz").statusCode() != 200 && System.nanoTime() < until) {
        Thread.sleep(200);
      }
      assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
    } finally {
      Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void servesTheOpenApiDocumentAsJson() {
    start();
    HttpResponse<String> response = fixture.get("/openapi.json");

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode document = ServerFixture.json(response);
    assertThat(document.path("openapi").asString()).startsWith("3.1.");
    assertThat(document.path("paths").propertyNames()).contains("/v1/jobs", "/livez");
  }

  // ------------------------------------------------------------------------------ job API

  @Test
  void submitPollReportAndListASucceededJob() {
    start();
    HttpResponse<String> submitted = fixture.post(fixture.order());

    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    JsonNode job = ServerFixture.json(submitted);
    String id = job.path("id").asString();
    assertThat(id).matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    assertThat(submitted.headers().firstValue("Location")).hasValue(base() + "v1/jobs/" + id);
    assertThat(submitted.headers().firstValue("Cache-Control")).hasValue("no-store");
    assertThat(job.path("createdAt").asString()).isNotEmpty();

    JsonNode done = await(id, "succeeded");
    assertThat(done.path("startedAt").isString()).isTrue();
    assertThat(done.path("finishedAt").isString()).isTrue();
    assertThat(done.path("counts").path("earl:passed").asInt()).isEqualTo(1);
    assertThat(done.path("report").path("href").asString())
        .isEqualTo(base() + "v1/jobs/" + id + "/report");
    assertThat(done.path("links").path("report").asString())
        .isEqualTo(base() + "v1/jobs/" + id + "/report");
    String reportId = done.path("report").path("id").asString();
    assertThat(reportId).startsWith(AssessFixture.ISSUER);

    HttpResponse<String> report = fixture.get("/v1/jobs/" + id + "/report");
    assertThat(report.statusCode()).isEqualTo(200);
    assertThat(report.headers().firstValue("Content-Type")).hasValue("application/vc+jwt");
    assertThat(Digests.sha256(report.body().getBytes(UTF_8)).value())
        .isEqualTo(done.path("report").path("jws").path("digest").path("value").asString());
    assertThat(root.resolve("data/reports")).isDirectoryContaining("glob:**.jws");

    HttpResponse<String> list = fixture.get("/v1/jobs");
    assertThat(list.statusCode()).isEqualTo(200);
    JsonNode jobs = ServerFixture.json(list);
    assertThat(jobs.path("jobs")).hasSize(1);
    assertThat(jobs.path("nextCursor").isNull()).isTrue();
    assertJobDirectoriesEmpty();
  }

  @Test
  void theSameOrderTwiceGivesTwoJobsAndTwoReports() {
    start();
    String a = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    String b = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();

    assertThat(a).isNotEqualTo(b);
    String ra = await(a, "succeeded").path("report").path("id").asString();
    String rb = await(b, "succeeded").path("report").path("id").asString();
    assertThat(ra).isNotEqualTo(rb);
  }

  @Test
  void listingIsNewestFirstWithACursor() {
    start();
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      ids.add(ServerFixture.json(fixture.post(fixture.order())).path("id").asString());
    }
    for (String id : ids) {
      await(id, "succeeded");
    }
    JsonNode first = ServerFixture.json(fixture.get("/v1/jobs?limit=2"));
    assertThat(first.path("jobs")).hasSize(2);
    String cursor = first.path("nextCursor").asString();
    JsonNode second = ServerFixture.json(fixture.get("/v1/jobs?limit=2&cursor=" + cursor));
    assertThat(second.path("jobs")).hasSize(1);
    assertThat(second.path("nextCursor").isNull()).isTrue();

    List<String> listed = new ArrayList<>();
    first.path("jobs").forEach(j -> listed.add(j.path("id").asString()));
    second.path("jobs").forEach(j -> listed.add(j.path("id").asString()));
    assertThat(listed).containsExactlyInAnyOrderElementsOf(ids);
    List<String> created = new ArrayList<>();
    first.path("jobs").forEach(j -> created.add(j.path("createdAt").asString()));
    second.path("jobs").forEach(j -> created.add(j.path("createdAt").asString()));
    assertThat(created).isSortedAccordingTo((x, y) -> y.compareTo(x));
  }

  @Test
  void invalidListParametersAnswer400() {
    start();
    for (String query : List.of("limit=0", "limit=101", "limit=x", "cursor=%25%25", "cursor=")) {
      HttpResponse<String> response = fixture.get("/v1/jobs?" + query);
      assertThat(response.statusCode()).as(query).isEqualTo(400);
      assertThat(ServerFixture.json(response).path("code").asString())
          .isEqualTo("INVALID_PARAMETER");
    }
  }

  @Test
  void cancellingARunningJobStopsTheCheckAndDeletesItsDirectory() throws Exception {
    start();
    CountDownLatch running = fixture.hold();
    String id = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
    assertThat(root.resolve("jobs").resolve(id)).isDirectory();

    HttpResponse<String> report = fixture.get("/v1/jobs/" + id + "/report");
    assertThat(report.statusCode()).isEqualTo(409);
    assertThat(ServerFixture.json(report).path("code").asString()).isEqualTo("JOB_NOT_SUCCEEDED");

    HttpResponse<String> cancelled = fixture.delete("/v1/jobs/" + id);
    assertThat(cancelled.statusCode()).isEqualTo(200);
    assertThat(ServerFixture.json(cancelled).path("status").asString()).isEqualTo("cancelled");
    assertThat(root.resolve("jobs").resolve(id)).doesNotExist();
    assertThat(fixture.awaitInterrupted(1)).isEqualTo(1);

    HttpResponse<String> again = fixture.delete("/v1/jobs/" + id);
    assertThat(again.statusCode()).isEqualTo(409);
    assertThat(ServerFixture.json(again).path("code").asString()).isEqualTo("JOB_FINISHED");
    assertThat(fixture.get("/v1/jobs/" + id + "/report").statusCode()).isEqualTo(409);
  }

  @Test
  void cancellingAQueuedJobRemovesItFromTheQueue() throws Exception {
    fixture.start(settings(5, 1, 5));
    CountDownLatch running = fixture.hold();
    String first = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
    String second = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    assertThat(ServerFixture.json(fixture.get("/v1/jobs/" + second)).path("status").asString())
        .isEqualTo("queued");

    HttpResponse<String> cancelled = fixture.delete("/v1/jobs/" + second);
    assertThat(ServerFixture.json(cancelled).path("status").asString()).isEqualTo("cancelled");
    fixture.release();
    await(first, "succeeded");
    assertThat(fixture.checkRuns.get()).isEqualTo(1);
  }

  @Test
  void aFullQueueAnswers503WithRetryAfterAndCreatesNothing() throws Exception {
    fixture.start(settings(1, 1, 10));
    CountDownLatch running = fixture.hold();
    fixture.post(fixture.order());
    assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
    assertThat(fixture.post(fixture.order()).statusCode()).isEqualTo(202);

    HttpResponse<String> full = fixture.post(fixture.order());
    assertThat(full.statusCode()).isEqualTo(503);
    assertThat(full.headers().firstValue("Retry-After")).hasValue("30");
    assertThat(ServerFixture.json(full).path("code").asString()).isEqualTo("QUEUE_FULL");
    assertThat(ServerFixture.json(fixture.get("/v1/jobs")).path("jobs")).hasSize(2);
  }

  @Test
  void tooManyJobsOfOneSubjectAnswer429() throws Exception {
    fixture.start(settings(10, 1, 2));
    CountDownLatch running = fixture.hold();
    fixture.post(fixture.order());
    assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
    fixture.post(fixture.order());

    HttpResponse<String> third = fixture.post(fixture.order());
    assertThat(third.statusCode()).isEqualTo(429);
    assertThat(ServerFixture.json(third).path("code").asString()).isEqualTo("TOO_MANY_JOBS");
    assertThat(ServerFixture.json(fixture.get("/v1/jobs")).path("jobs")).hasSize(2);
  }

  @Test
  void aDownloadThatFailsMakesTheJobFailWithViolations() {
    start();
    String id =
        ServerFixture.json(fixture.post(fixture.order(fixture.data.url("/data/missing.csv"))))
            .path("id")
            .asString();
    JsonNode failed = await(id, "failed");
    assertThat(failed.path("problem").path("code").asString()).isEqualTo("ASSESSMENT_REJECTED");
    assertThat(failed.path("problem").path("violations").get(0).path("code").asString())
        .isEqualTo("DOWNLOAD_FAILED");
    assertThat(failed.has("report")).isFalse();
    assertJobDirectoriesEmpty();
  }

  @Test
  void invalidOrdersAnswer422AndCreateNothing() {
    start();
    HttpResponse<String> syntax = fixture.post("{\"format\":1}");
    assertThat(syntax.statusCode()).isEqualTo(422);
    assertThat(ServerFixture.json(syntax).path("code").asString()).isEqualTo("ORDER_INVALID");
    assertThat(ServerFixture.json(syntax).path("violations").get(0).has("pointer")).isTrue();

    HttpResponse<String> local =
        fixture.post(fixture.order("x").replace("{\"url\":\"x\"}", "{\"path\":\"/etc\"}"));
    assertThat(local.statusCode()).isEqualTo(422);
    JsonNode problem = ServerFixture.json(local);
    assertThat(problem.path("code").asString()).isEqualTo("LOCAL_PATH_NOT_ALLOWED");
    assertThat(problem.path("violations").get(0).path("pointer").asString())
        .isEqualTo("/snapshot/location/path");

    HttpResponse<String> blocked = fixture.post(fixture.order("http://data.example.org/a.csv"));
    assertThat(blocked.statusCode()).isEqualTo(422);
    JsonNode v = ServerFixture.json(blocked).path("violations").get(0);
    assertThat(v.path("code").asString()).isEqualTo("DOWNLOAD_BLOCKED");
    assertThat(v.path("pointer").asString()).isEqualTo("/snapshot/location");
    assertThat(v.path("input").asString()).isEqualTo("snapshot");

    HttpResponse<String> port = fixture.post(fixture.order("https://data.example.org:8443/a"));
    assertThat(port.statusCode()).isEqualTo(422);

    assertThat(ServerFixture.json(fixture.get("/v1/jobs")).path("jobs")).isEmpty();
    assertThat(fixture.data.count("/data/buildings.csv")).isZero();
  }

  @Test
  void bodyLimitsAndMediaTypesAreEnforced() {
    start();
    HttpResponse<String> large = fixture.post(" ".repeat(1024 * 1024 + 1));
    assertThat(large.statusCode()).isEqualTo(413);
    assertThat(ServerFixture.json(large).path("code").asString()).isEqualTo("REQUEST_TOO_LARGE");

    HttpResponse<String> text =
        fixture.send("POST", "/v1/jobs", fixture.order(), "Content-Type", "text/plain");
    assertThat(text.statusCode()).isEqualTo(415);
    HttpResponse<String> none = fixture.send("POST", "/v1/jobs", fixture.order());
    assertThat(none.statusCode()).isEqualTo(415);
    HttpResponse<String> charset =
        fixture.send(
            "POST", "/v1/jobs", fixture.order(), "Content-Type", "application/json; charset=utf-8");
    assertThat(charset.statusCode()).isEqualTo(202);
  }

  @Test
  void unknownIdsAnswer404AndNeverLeakAnything() {
    start();
    for (String id : List.of("abc", "123", "00000000-0000-4000-8000-000000000000")) {
      HttpResponse<String> response = fixture.get("/v1/jobs/" + id);
      assertThat(response.statusCode()).as(id).isEqualTo(404);
      assertThat(ServerFixture.json(response).path("code").asString()).isEqualTo("NOT_FOUND");
      assertThat(fixture.get("/v1/jobs/" + id + "/report").statusCode()).isEqualTo(404);
      assertThat(fixture.delete("/v1/jobs/" + id).statusCode()).isEqualTo(404);
    }
  }

  @Test
  void unknownPathsAndMethodsAnswerProblemJson() {
    start();
    HttpResponse<String> missing = fixture.get("/v2/nothing");
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(missing.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    assertThat(ServerFixture.json(missing).path("code").asString()).isEqualTo("NOT_FOUND");

    HttpResponse<String> put = fixture.send("PUT", "/v1/jobs", "{}");
    assertThat(put.statusCode()).isEqualTo(405);
    assertThat(ServerFixture.json(put).path("code").asString()).isEqualTo("METHOD_NOT_ALLOWED");
  }

  @Test
  void everyResponseHasTheSecurityHeadersAndNoServerOrCorsHeader() {
    start();
    for (HttpResponse<String> response :
        List.of(
            fixture.get("/livez"),
            fixture.get("/v1/jobs", "Origin", "https://evil.example"),
            fixture.get("/nothing"),
            fixture.send("OPTIONS", "/v1/jobs", null, "Origin", "https://evil.example"),
            fixture.get("/livez", "X-Big", "a".repeat(20_000)))) {
      assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
      assertThat(response.headers().firstValue("Server")).isEmpty();
      assertThat(response.headers().map().keySet())
          .noneMatch(name -> name.toLowerCase(java.util.Locale.ROOT).startsWith("access-control"));
    }
    assertThat(fixture.get("/livez", "X-Big", "a".repeat(20_000)).statusCode()).isEqualTo(431);
  }

  // ------------------------------------------------------------------------------ public

  @Test
  void servesTheIssuerJwksAtTheWellKnownPathAndTheIssuerPath() {
    fixture.start(
        ServiceSettings.localDefaults(),
        new ServicePaths("/issuer", "/evidence/"),
        null,
        java.util.UUID::randomUUID);
    for (String path : List.of("/.well-known/jwks.json", "/issuer")) {
      HttpResponse<String> jwks = fixture.get(path);
      assertThat(jwks.statusCode()).isEqualTo(200);
      assertThat(jwks.headers().firstValue("Content-Type")).hasValue("application/jwk-set+json");
      assertThat(jwks.body()).isEqualTo(fixture.issuerJwks()).doesNotContain("\"d\"");
    }
  }

  @Test
  void servesEvidenceByDigestAndNeverADamagedFile() throws IOException {
    fixture.start(
        ServiceSettings.localDefaults(),
        new ServicePaths(null, "/evidence/"),
        null,
        java.util.UUID::randomUUID);
    EvidenceStore store = EvidenceStore.inDataDirectory(root.resolve("data"));
    byte[] bytes = "{\"failed\":[1,2]}".getBytes(UTF_8);
    String hex = store.store(bytes, "application/json").evidence().digest().value();

    HttpResponse<String> ok = fixture.get("/evidence/" + hex);
    assertThat(ok.statusCode()).isEqualTo(200);
    assertThat(ok.body()).isEqualTo("{\"failed\":[1,2]}");
    assertThat(ok.headers().firstValue("Content-Type")).hasValue("application/json");
    assertThat(ok.headers().firstValue("ETag")).hasValue("\"" + hex + "\"");
    assertThat(ok.headers().firstValue("Cache-Control"))
        .hasValue("public, max-age=31536000, immutable");

    assertThat(fixture.get("/evidence/" + "0".repeat(64)).statusCode()).isEqualTo(404);
    assertThat(fixture.get("/evidence/not-a-digest").statusCode()).isEqualTo(404);

    Path file = store.directory().resolve(hex);
    file.toFile().setWritable(true);
    Files.write(file, "{\"failed\":[9]}".getBytes(UTF_8));
    HttpResponse<String> damaged = fixture.get("/evidence/" + hex);
    assertThat(damaged.statusCode()).isEqualTo(500);
    assertThat(ServerFixture.json(damaged).path("code").asString())
        .isEqualTo("EVIDENCE_STORE_CORRUPT");
    assertThat(damaged.body()).doesNotContain("9");

    Files.writeString(store.directory().resolve(hex + ".json"), "not json");
    assertThat(fixture.get("/evidence/" + hex).statusCode()).isEqualTo(500);
  }

  // ------------------------------------------------------------------------------ shutdown

  @Test
  void shutdownCancelsQueuedJobsAndRefusesNewOnes() throws Exception {
    OfeServer server =
        fixture.start(
            new ServiceSettings(
                "127.0.0.1",
                null,
                null,
                ServiceSettings.RUNNER_LOCAL,
                10,
                1,
                10,
                Duration.ofHours(1),
                Duration.ZERO,
                ServiceSettings.DEFAULT_RUNNER_WAIT));
    CountDownLatch running = fixture.hold();
    String first = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
    fixture.post(fixture.order());
    server.close();
    server.close();
    assertThat(fixture.awaitInterrupted(1)).isEqualTo(1);
    assertThat(root.resolve("jobs").resolve(first)).doesNotExist();
  }

  // ------------------------------------------------------------------------------ helpers

  private JsonNode await(String id, String status) {
    try {
      return fixture.await(id, status);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private void assertJobDirectoriesEmpty() {
    try (Stream<Path> left = Files.list(root.resolve("jobs"))) {
      assertThat(left).isEmpty();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
