package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.RecordingListener;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-17 AC-10 to AC-14, AC-20, EC-5, EC-6 and EC-8: publishing from {@code serve} to the stand-in
 * OFC, whose contract checks must find nothing.
 */
class PublishServiceTest {

  private static final String HEALTH_TOKEN = "health-" + UUID.randomUUID();
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @TempDir Path root;

  private ServerFixture fixture;
  private StandInOfc ofc;
  private Path tokenFile;
  private String token;
  private final RecordingListener events = new RecordingListener();

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    ofc = new StandInOfc();
    token = "ofc-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(root.resolve("ofc-token"), token);
    OfeEvent.addListener(events);
  }

  @AfterEach
  void tearDown() throws IOException {
    OfeEvent.removeListener(events);
    fixture.close();
    assertThat(ofc.violations()).isEmpty();
    ofc.close();
  }

  private PublishSettings settings(URI base, Duration retryFor) {
    return new PublishSettings(base, tokenFile, List.of(TestTls.get().ca()), retryFor, 2);
  }

  private void start(PublishSettings publish) {
    fixture.publish = publish;
    String kid = fixture.kid();
    fixture.health = new HealthSetup(HEALTH_TOKEN, "1.2.3", "abc123", () -> kid);
    fixture.metrics = new MetricsSetup(true, 0, "1.2.3", "abc123", "sha256:registry");
    fixture.start(ServiceSettings.localDefaults());
  }

  private String submit() {
    HttpResponse<String> submitted = fixture.post(fixture.order());
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    return ServerFixture.json(submitted).path("id").asString();
  }

  private JsonNode awaitPublication(String id, String status) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    JsonNode job = null;
    while (System.nanoTime() < end) {
      job = ServerFixture.json(fixture.get("/v1/jobs/" + id));
      if (status.equals(job.path("publication").path("status").asString())) {
        return job;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("publication of " + id + " did not become " + status + ": " + job);
  }

  private JsonNode ofcHealth() {
    HttpResponse<String> health = fixture.get("/health", "Authorization", "Bearer " + HEALTH_TOKEN);
    JsonNode body = ServerFixture.json(health);
    return body.path("checks").path("ofc");
  }

  private String scrape() throws IOException, InterruptedException {
    return HTTP.send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://127.0.0.1:" + fixture.server().managementPort() + "/metrics"))
                .build(),
            HttpResponse.BodyHandlers.ofString())
        .body();
  }

  private Path records() {
    return root.resolve("data").resolve("publications");
  }

  private static long count(Path dir) throws IOException {
    if (!Files.isDirectory(dir)) {
      return 0;
    }
    try (var files = Files.list(dir)) {
      return files.filter(p -> p.toString().endsWith(".json")).count();
    }
  }

  @Test
  void aSucceededJobIsPublishedInTheBackground() throws Exception {
    start(settings(URI.create(ofc.baseUrl()), Duration.ofMinutes(1)));
    assertThat(events.last("publish.configured"))
        .containsEntry("ofc", "https://localhost:" + ofc.port() + "/ofc/")
        .containsEntry("retryForSeconds", 60L)
        .containsEntry("parallelism", 2L)
        .containsEntry("resumed", 0L);
    String id = submit();
    JsonNode succeeded = fixture.await(id, "succeeded");
    assertThat(succeeded.path("publication").path("status").asString())
        .isIn("pending", "published");

    JsonNode job = awaitPublication(id, "published");
    String digest = String.valueOf(events.last("publish.finished").get("reportDigest"));
    assertThat(job.path("publication").path("url").asString())
        .isEqualTo("https://localhost:" + ofc.port() + "/ofc/v1/artifacts/sha256/" + digest);
    assertThat(job.path("publication").has("code")).isFalse();
    assertThat(events.last("publish.finished")).containsEntry("jobId", id);
    assertThat(ofc.holds(digest)).isTrue();
    // the exact bytes of reports/<hex>.jws were sent
    assertThat(Files.readAllBytes(root.resolve("data/reports/" + digest + ".jws")))
        .isEqualTo(ofc.requests().get(ofc.requests().size() - 1).body());
    assertThat(count(records())).isZero();

    JsonNode health = ofcHealth();
    assertThat(health.path("status").asString()).isEqualTo("up");
    assertThat(health.path("critical").asBoolean()).isFalse();
    assertThat(health.path("pending").asLong()).isZero();
    assertThat(health.path("failed").asLong()).isZero();

    String metrics = scrape();
    assertThat(metrics)
        .contains("ofe_publications_total{result=\"published\"} 1.0")
        .contains("ofe_publications_total{result=\"failed\"} 0.0")
        .contains("ofe_publications_pending 0.0")
        .contains("ofe_publication_retries_total 0.0")
        .doesNotContain(digest)
        .doesNotContain("localhost:" + ofc.port());
  }

  @Test
  void aRefusedReportFailsTheJobsPublicationButNotTheJob() throws Exception {
    ofc.script(Op.REPORT, 422, "REPORT_REJECTED", null);
    start(settings(URI.create(ofc.baseUrl()), Duration.ofMinutes(1)));
    String id = submit();
    JsonNode job = awaitPublication(id, "failed");
    assertThat(job.path("status").asString()).isEqualTo("succeeded");
    assertThat(job.path("publication").path("code").asString()).isEqualTo("REPORT_REJECTED");
    assertThat(job.path("publication").has("url")).isFalse();
    assertThat(count(records())).isZero();
    assertThat(ofcHealth().path("failed").asLong()).isEqualTo(1);
    assertThat(scrape()).contains("ofe_publications_total{result=\"failed\"} 1.0");
  }

  @Test
  void aTokenWithoutThePublisherRoleIsReportedByHealth() throws Exception {
    ofc.token(token, false);
    start(settings(URI.create(ofc.baseUrl()), Duration.ofMinutes(1)));
    JsonNode health = ofcHealth();
    assertThat(health.path("status").asString()).isEqualTo("down");
    assertThat(health.path("error").asString()).isEqualTo("not_publisher");
    HttpResponse<String> response =
        fixture.get("/health", "Authorization", "Bearer " + HEALTH_TOKEN);
    assertThat(ServerFixture.json(response).path("status").asString()).isEqualTo("degraded");
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
  }

  @Test
  void aPendingPublicationIsPublishedAfterARestart() throws Exception {
    int port = ofc.port();
    ofc.close();
    URI base = URI.create("https://localhost:" + port + "/ofc/");
    // EC-8: the OFC is unreachable, serve starts anyway
    start(settings(base, Duration.ofMinutes(10)));
    assertThat(ofcHealth().path("error").asString()).isIn("unreachable", "timeout");
    String id = submit();
    JsonNode job = fixture.await(id, "succeeded");
    assertThat(job.path("publication").path("status").asString()).isEqualTo("pending");
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (events.count("publish.retrying") == 0 && System.nanoTime() < end) {
      Thread.sleep(20);
    }
    assertThat(ofcHealth().path("pending").asLong()).isEqualTo(1);
    assertThat(scrape())
        .contains("ofe_publications_pending 1.0")
        .containsPattern("ofe_publication_retries_total [1-9]");
    fixture.server().close(); // EC-5: shutdown does not wait for the publication
    assertThat(count(records())).isEqualTo(1);

    ofc = new StandInOfc(port);
    ofc.token(token, true);
    start(settings(base, Duration.ofMinutes(10)));
    assertThat(events.last("publish.configured")).containsEntry("resumed", 1L);
    end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (count(records()) > 0 && System.nanoTime() < end) {
      Thread.sleep(20);
    }
    assertThat(count(records())).isZero();
    assertThat(events.last("publish.finished")).containsEntry("jobId", id);
    assertThat(ofc.count(Op.REPORT)).isEqualTo(1);
  }

  @Test
  void aRecordWhoseReportIsGoneFailsWithoutRetry() throws Exception {
    String digest = "ab".repeat(32);
    Files.createDirectories(records());
    Files.writeString(
        records().resolve(digest + ".json"),
        "{\"reportDigest\":\""
            + digest
            + "\",\"jobId\":\"gone\",\"succeededAt\":\"2026-01-01T00:00:00Z\"}");
    start(settings(URI.create(ofc.baseUrl()), Duration.ofMinutes(1)));
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (count(records()) > 0 && System.nanoTime() < end) {
      Thread.sleep(20);
    }
    assertThat(count(records())).isZero();
    assertThat(events.last("publish.failed"))
        .containsEntry("code", "PUBLICATION_INPUT_MISSING")
        .containsEntry("jobId", "gone");
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void withoutPublishingThereIsNoPublicationAndNoOfcHealth() throws Exception {
    String kid = fixture.kid();
    fixture.health = new HealthSetup(HEALTH_TOKEN, "1.2.3", "abc123", () -> kid);
    fixture.start(ServiceSettings.localDefaults());
    String id = submit();
    JsonNode job = fixture.await(id, "succeeded");
    assertThat(job.has("publication")).isFalse();
    assertThat(ofcHealth().isMissingNode()).isTrue();
    assertThat(Files.exists(records())).isFalse();
  }
}
