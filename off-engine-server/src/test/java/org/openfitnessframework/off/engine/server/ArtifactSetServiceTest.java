package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.OfeArtifact;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.RecordingListener;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import org.openfitnessframework.off.engine.report.MethodDocument;
import tools.jackson.databind.JsonNode;

/** PROJ-18 AC-7 to AC-9, EC-4: {@code serve} publishes its artifact set in the background. */
class ArtifactSetServiceTest {

  private static final String HEALTH_TOKEN = "health-" + UUID.randomUUID();
  private static final String DEF = "https://example.org/defs/a/1.0";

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

  private static ArtifactSet set() {
    byte[] def =
        ("{\"type\":\"AssertionDefinition\",\"id\":\"" + DEF + "\",\"version\":\"1.0.0\"}")
            .getBytes(StandardCharsets.UTF_8);
    return ArtifactSet.of(List.of(OfeArtifact.of(OfeArtifact.Kind.DEFINITION, DEF, def)), null);
  }

  private void start(URI base, Duration retryFor) {
    fixture.publish =
        new PublishSettings(base, tokenFile, List.of(TestTls.get().ca()), retryFor, 2);
    fixture.artifacts = set();
    String kid = fixture.kid();
    fixture.health = new HealthSetup(HEALTH_TOKEN, "1.2.3", "abc123", () -> kid);
    fixture.start(ServiceSettings.localDefaults());
  }

  private JsonNode ofcHealth() {
    HttpResponse<String> health = fixture.get("/health", "Authorization", "Bearer " + HEALTH_TOKEN);
    return ServerFixture.json(health).path("checks").path("ofc");
  }

  private JsonNode awaitArtifacts(String status) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    JsonNode entry = null;
    while (System.nanoTime() < end) {
      entry = ofcHealth();
      if (status.equals(entry.path("artifacts").path("status").asString())) {
        return entry;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("artifacts did not become " + status + ": " + entry);
  }

  @Test
  void theSetIsPublishedAtStartAndAgainHeldAtTheNextStart() throws Exception {
    start(URI.create(ofc.baseUrl()), Duration.ofMinutes(1));
    JsonNode entry = awaitArtifacts("published");
    assertThat(entry.path("status").asString()).isEqualTo("up");
    assertThat(entry.path("artifacts").has("code")).isFalse();
    assertThat(ofc.digests(MethodDocument.ID)).hasSize(1);
    assertThat(events.last("artifacts.published")).containsEntry("stored", 3L);

    fixture.close();
    long posts = ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION);
    fixture = new ServerFixture(java.nio.file.Files.createDirectories(root.resolve("restart")));
    start(URI.create(ofc.baseUrl()), Duration.ofMinutes(1));
    awaitArtifacts("published");
    assertThat(events.last("artifacts.published")).containsEntry("held", 3L);
    assertThat(ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION)).isEqualTo(posts);
  }

  @Test
  void aCollisionIsShownInHealthWithoutChangingTheComponent() throws Exception {
    ofc.hold(
        "another-publisher",
        "method",
        MethodDocument.ID,
        "{\"other\":1}".getBytes(StandardCharsets.UTF_8),
        "application/json");
    start(URI.create(ofc.baseUrl()), Duration.ofMinutes(1));
    JsonNode entry = awaitArtifacts("failed");
    assertThat(entry.path("status").asString()).isEqualTo("up");
    assertThat(entry.path("artifacts").path("code").asString()).isEqualTo("ARTIFACT_ID_COLLISION");
    assertThat(entry.path("artifacts").path("collisions").get(0).asString())
        .isEqualTo(MethodDocument.ID);
    assertThat(ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION)).isZero();
    assertThat(events.last("artifacts.collision")).containsEntry("ids", List.of(MethodDocument.ID));
  }

  @Test
  void anUnreachableOfcLeavesTheSetPendingAndTheServiceReady() throws Exception {
    int port;
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    start(URI.create("https://localhost:" + port + "/ofc/"), Duration.ofMinutes(5));
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
    JsonNode entry = ofcHealth();
    assertThat(entry.path("artifacts").path("status").asString()).isEqualTo("pending");
    assertThat(entry.path("status").asString()).isEqualTo("down");
    // jobs still run while the set waits
    HttpResponse<String> submitted = fixture.post(fixture.order());
    assertThat(submitted.statusCode()).isEqualTo(202);
    fixture.await(ServerFixture.json(submitted).path("id").asString(), "succeeded");
    assertThat(ofcHealth().path("artifacts").path("status").asString()).isEqualTo("pending");
  }
}
