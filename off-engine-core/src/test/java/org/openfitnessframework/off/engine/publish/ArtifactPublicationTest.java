package org.openfitnessframework.off.engine.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.report.MethodDocument;

/** PROJ-18 AC-1 to AC-6, AC-8, AC-12, AC-14 and EC-1, EC-3, EC-6 against the stand-in OFC. */
class ArtifactPublicationTest {

  private static final String DEF_A = "https://example.org/defs/a/1.0";
  private static final String DEF_B = "https://example.org/defs/b/1.0";
  private static final String CONFIG_ID = "https://example.org/ofe/check-configuration/1";

  @TempDir Path dir;

  private StandInOfc ofc;
  private Path tokenFile;
  private String token;
  private final RecordingListener events = new RecordingListener();

  @BeforeEach
  void setUp() throws IOException {
    ofc = new StandInOfc();
    token = "token-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(dir.resolve("token"), token);
    OfeEvent.addListener(events);
  }

  @AfterEach
  void tearDown() {
    OfeEvent.removeListener(events);
    assertThat(ofc.violations()).isEmpty();
    ofc.close();
  }

  private PublishSettings settings(Duration retryFor) {
    return new PublishSettings(
        URI.create(ofc.baseUrl()), tokenFile, List.of(TestTls.get().ca()), retryFor, 2);
  }

  private static byte[] definition(String id, String name) {
    return ("{\"specVersion\":\"0.3-draft\",\"type\":\"AssertionDefinition\",\"id\":\""
            + id
            + "\",\"version\":\"1.0.0\",\"kind\":\"test\",\"name\":\""
            + name
            + "\"}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] configuration(String marker) {
    return ("{\"id\":\"" + CONFIG_ID + "\",\"checks\":{\"" + marker + "\":{}}}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static ArtifactSet set(boolean withConfiguration) {
    List<OfeArtifact> definitions =
        List.of(
            OfeArtifact.of(OfeArtifact.Kind.DEFINITION, DEF_B, definition(DEF_B, "b")),
            OfeArtifact.of(OfeArtifact.Kind.DEFINITION, DEF_A, definition(DEF_A, "a")),
            // EC-3: the same definition from a second check is one artifact
            OfeArtifact.of(OfeArtifact.Kind.DEFINITION, DEF_A, definition(DEF_A, "a")));
    ArtifactSet base = ArtifactSet.of(definitions, null);
    if (!withConfiguration) {
      return base;
    }
    List<OfeArtifact> all = new java.util.ArrayList<>(base.artifacts());
    all.add(OfeArtifact.of(OfeArtifact.Kind.CONFIGURATION, CONFIG_ID, configuration("x")));
    return new ArtifactSet(all);
  }

  private ArtifactPublication.Outcome run(ArtifactSet set, Duration retryFor) throws Exception {
    try (Publisher publisher = new Publisher(settings(retryFor), Clock.systemUTC())) {
      ArtifactPublication publication =
          new ArtifactPublication(publisher, set, Instant.now().plus(retryFor), Clock.systemUTC());
      ArtifactPublication.Step step = publication.step();
      while (step instanceof ArtifactPublication.Retry retry) {
        Thread.sleep(retry.delay().toMillis());
        step = publication.step();
      }
      return ((ArtifactPublication.Done) step).outcome();
    }
  }

  private long posts() {
    return ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION);
  }

  @Test
  void theSetIsManifestFormatMethodDefinitionsAndConfigurationWithThePinnedBytes() {
    ArtifactSet set = set(true);
    assertThat(set.artifacts())
        .extracting(a -> a.kind(), OfeArtifact::id)
        .containsExactly(
            tuple(OfeArtifact.Kind.SCHEMA, ManifestFormat.ID),
            tuple(OfeArtifact.Kind.METHOD, MethodDocument.ID),
            tuple(OfeArtifact.Kind.DEFINITION, DEF_A),
            tuple(OfeArtifact.Kind.DEFINITION, DEF_B),
            tuple(OfeArtifact.Kind.CONFIGURATION, CONFIG_ID));
    OfeArtifact manifest = set.artifacts().get(0);
    assertThat(manifest.sha256()).isEqualTo(ManifestFormat.v1().ref().digest().value());
    assertThat(manifest.bytes()).isEqualTo(ManifestFormat.v1().bytes());
    assertThat(manifest.kind().mediaType()).isEqualTo("application/schema+json");
    assertThat(set.artifacts().get(1).sha256())
        .isEqualTo(MethodDocument.v1().ref().digest().value());
    assertThat(set.artifacts().get(1).kind().mediaType()).isEqualTo("application/json");
    // EC-1: no configuration, no configuration artifact
    assertThat(set(false).artifacts()).hasSize(4);
  }

  @Test
  void aDefinitionWithAnotherDigestThanItsPinIsRefused() {
    byte[] bytes = definition(DEF_A, "a");
    var ref =
        new org.openfitnessframework.off.core.model.ArtifactRef(
            DEF_A, Digests.sha256("other".getBytes(StandardCharsets.UTF_8)));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> OfeArtifact.definition(ref, bytes))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            OfeArtifact.definition(
                    new org.openfitnessframework.off.core.model.ArtifactRef(
                        DEF_A, Digests.sha256(bytes)),
                    bytes)
                .id())
        .isEqualTo(DEF_A);
  }

  @Test
  void anEmptyOfcStoresEverythingInOrderThenASecondRunFindsEverythingHeld() throws Exception {
    ArtifactSet set = set(true);
    ArtifactPublication.Outcome first = run(set, Duration.ofSeconds(5));
    assertThat(first.status()).isEqualTo(ArtifactPublication.Status.PUBLISHED);
    assertThat(first.artifacts())
        .extracting(Publisher.ArtifactPart::result)
        .containsOnly(Publisher.ArtifactResult.STORED);

    // lookups first, without the token; then the uploads in order with bytes, digest and token
    List<StandInOfc.Request> requests = ofc.requests();
    assertThat(requests)
        .extracting(StandInOfc.Request::op)
        .containsExactly(
            Op.LOOKUP,
            Op.LOOKUP,
            Op.LOOKUP,
            Op.LOOKUP,
            Op.LOOKUP,
            Op.EVIDENCE,
            Op.EVIDENCE,
            Op.DEFINITION,
            Op.DEFINITION,
            Op.EVIDENCE);
    for (StandInOfc.Request r : requests.subList(0, 5)) {
      assertThat(r.header("Authorization")).isNull();
    }
    List<StandInOfc.Request> uploads = requests.subList(5, 10);
    for (int i = 0; i < 5; i++) {
      OfeArtifact artifact = set.artifacts().get(i);
      StandInOfc.Request r = uploads.get(i);
      assertThat(r.body()).isEqualTo(artifact.bytes());
      assertThat(r.header("Authorization")).isEqualTo("Bearer " + token);
      assertThat(r.header("Content-Type")).isEqualTo(artifact.kind().mediaType());
      assertThat(r.header("Content-Digest"))
          .isEqualTo(
              "sha-256=:"
                  + Base64.getEncoder()
                      .encodeToString(java.util.HexFormat.of().parseHex(artifact.sha256()))
                  + ":");
      if (artifact.kind() != OfeArtifact.Kind.DEFINITION) {
        assertThat(r.query())
            .containsEntry("artifactType", artifact.kind().artifactType())
            .containsEntry("id", artifact.id());
      }
      assertThat(ofc.digests(artifact.id())).containsExactly(artifact.sha256());
    }
    assertThat(events.last("artifacts.published"))
        .containsEntry("held", 0L)
        .containsEntry("stored", 5L);

    long before = ofc.requests().size();
    ArtifactPublication.Outcome second = run(set, Duration.ofSeconds(5));
    assertThat(second.status()).isEqualTo(ArtifactPublication.Status.PUBLISHED);
    assertThat(second.artifacts())
        .extracting(Publisher.ArtifactPart::result)
        .containsOnly(Publisher.ArtifactResult.HELD);
    assertThat(ofc.requests().subList((int) before, ofc.requests().size()))
        .extracting(StandInOfc.Request::op)
        .containsOnly(Op.LOOKUP);
    assertThat(events.last("artifacts.published"))
        .containsEntry("held", 5L)
        .containsEntry("stored", 0L);
  }

  @Test
  void aPartlyFilledOfcAndDocumentsHeldByAnotherPublisherAreSkipped() throws Exception {
    ArtifactSet set = set(false);
    // the manifest format by this OFE earlier, the method identical from another publisher
    ofc.hold(
        token, "schema", ManifestFormat.ID, ManifestFormat.v1().bytes(), "application/schema+json");
    ofc.hold(
        "another-publisher",
        "method",
        MethodDocument.ID,
        MethodDocument.v1().bytes(),
        "application/json");
    ArtifactPublication.Outcome outcome = run(set, Duration.ofSeconds(5));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.PUBLISHED);
    assertThat(outcome.artifacts())
        .extracting(Publisher.ArtifactPart::result)
        .containsExactly(
            Publisher.ArtifactResult.HELD,
            Publisher.ArtifactResult.HELD,
            Publisher.ArtifactResult.STORED,
            Publisher.ArtifactResult.STORED);
    assertThat(ofc.count(Op.EVIDENCE)).isZero();
    assertThat(ofc.count(Op.DEFINITION)).isEqualTo(2);
  }

  @Test
  void aCollidingIdSendsNothingAndNamesTheId() throws Exception {
    ofc.hold(
        "another-publisher",
        "method",
        MethodDocument.ID,
        "{\"other\":true}".getBytes(StandardCharsets.UTF_8),
        "application/json");
    ArtifactPublication.Outcome outcome = run(set(true), Duration.ofSeconds(5));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.REFUSED);
    assertThat(outcome.code()).isEqualTo(OfeCode.ARTIFACT_ID_COLLISION.name());
    assertThat(outcome.collisions()).containsExactly(MethodDocument.ID);
    assertThat(outcome.artifacts())
        .extracting(Publisher.ArtifactPart::result)
        .containsExactly(
            Publisher.ArtifactResult.NOT_SENT,
            Publisher.ArtifactResult.COLLISION,
            Publisher.ArtifactResult.NOT_SENT,
            Publisher.ArtifactResult.NOT_SENT,
            Publisher.ArtifactResult.NOT_SENT);
    assertThat(posts()).isZero();
    assertThat(events.last("artifacts.collision"))
        .containsEntry("ids", List.of(MethodDocument.ID))
        .containsEntry("message", ArtifactPublication.COLLISION_MESSAGE);
    assertThat(events.last("artifacts.failed"))
        .containsEntry("code", OfeCode.ARTIFACT_ID_COLLISION.name());
    assertThat(outcome.message()).doesNotContain("new id");
  }

  @Test
  void aCheckConfigurationChangedUnderTheSameIdIsACollisionThatAsksForANewId() throws Exception {
    ofc.hold(token, "configuration", CONFIG_ID, configuration("old"), "application/json");
    ArtifactPublication.Outcome outcome = run(set(true), Duration.ofSeconds(5));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.REFUSED);
    assertThat(outcome.collisions()).containsExactly(CONFIG_ID);
    assertThat(outcome.message()).contains("a changed check configuration needs a new id");
    assertThat(events.last("artifacts.collision"))
        .containsEntry("message", ArtifactPublication.CONFIGURATION_COLLISION_MESSAGE);
    assertThat(posts()).isZero();
  }

  @Test
  void a503WithRetryAfterIsRetriedThenSucceeds() throws Exception {
    ofc.script(Op.EVIDENCE, 503, "TOO_MANY_UPLOADS", 1);
    long start = System.nanoTime();
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofSeconds(30));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.PUBLISHED);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(900));
    assertThat(events.last("artifacts.retrying"))
        .containsEntry("attempt", 1L)
        .containsEntry("code", "TOO_MANY_UPLOADS");
    assertThat((Long) events.last("artifacts.retrying").get("waitMs"))
        .isGreaterThanOrEqualTo(1000L);
    // the whole publication was repeated: the lookups twice
    assertThat(ofc.count(Op.LOOKUP)).isEqualTo(8);
  }

  @Test
  void aTransientFailureUntilTheDeadlineEndsUnavailable() throws Exception {
    for (int i = 0; i < 10; i++) {
      ofc.script(Op.EVIDENCE, 503, "BLOB_STORE_UNAVAILABLE", 1);
    }
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofMillis(1500));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.UNAVAILABLE);
    assertThat(outcome.code()).isEqualTo("BLOB_STORE_UNAVAILABLE");
    assertThat(events.last("artifacts.failed")).containsEntry("code", "BLOB_STORE_UNAVAILABLE");
  }

  @Test
  void a409AfterTheLookupFailsPermanentlyAndKeepsWhatWasStored() throws Exception {
    ofc.script(Op.DEFINITION, 409, "VERSION_TAKEN", null);
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofSeconds(30));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.REFUSED);
    assertThat(outcome.code()).isEqualTo("VERSION_TAKEN");
    assertThat(outcome.collisions()).isEmpty();
    assertThat(outcome.artifacts())
        .extracting(Publisher.ArtifactPart::result, Publisher.ArtifactPart::code)
        .containsExactly(
            tuple(Publisher.ArtifactResult.STORED, null),
            tuple(Publisher.ArtifactResult.STORED, null),
            tuple(Publisher.ArtifactResult.NOT_SENT, "VERSION_TAKEN"),
            tuple(Publisher.ArtifactResult.NOT_SENT, null));
    assertThat(events.count("artifacts.retrying")).isZero();
    assertThat(ofc.count(Op.LOOKUP)).isEqualTo(4);
    assertThat(ofc.digests(ManifestFormat.ID)).hasSize(1);
    assertThat(events.last("artifacts.failed"))
        .containsEntry("code", "VERSION_TAKEN")
        .doesNotContainKey("violations");
  }

  @Test
  void aRefusedDefinitionLogsTheCodesOfTheViolationsOnlyAndKeepsWhatWasStored() throws Exception {
    ofc.script(
        Op.DEFINITION, 422, "INVALID_DEFINITION", null, List.of("X_BAD", "SCHEMA_VIOLATION"));
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofSeconds(30));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.REFUSED);
    assertThat(outcome.code()).isEqualTo("INVALID_DEFINITION");
    assertThat(outcome.artifacts())
        .extracting(Publisher.ArtifactPart::result)
        .containsExactly(
            Publisher.ArtifactResult.STORED,
            Publisher.ArtifactResult.STORED,
            Publisher.ArtifactResult.NOT_SENT,
            Publisher.ArtifactResult.NOT_SENT);
    assertThat(events.last("artifacts.failed"))
        .containsEntry("code", "INVALID_DEFINITION")
        .containsEntry("violations", List.of("X_BAD", "SCHEMA_VIOLATION"));
    // only the codes: never the violation's message or pointer
    assertThat(events.last("artifacts.failed").toString()).doesNotContain("stand-in:");
    assertThat(events.count("artifacts.retrying")).isZero();
  }

  @Test
  void aRefusedDefinitionAndAMissingPublisherRoleArePermanent() throws Exception {
    ofc.script(Op.DEFINITION, 422, "INVALID_DEFINITION", null);
    assertThat(run(set(false), Duration.ofSeconds(30)).code()).isEqualTo("INVALID_DEFINITION");

    String other = "token-" + UUID.randomUUID();
    ofc.token(other, false);
    Files.writeString(tokenFile, other);
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofSeconds(30));
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.REFUSED);
    assertThat(outcome.code()).isEqualTo("PUBLISHER_ROLE_REQUIRED");
  }

  @Test
  void lookupPagesAreFollowedAndAnUnreadableTokenIsTransient() throws Exception {
    ofc.pageSize(1);
    ofc.hold(
        "another-publisher",
        "method",
        MethodDocument.ID,
        "{\"v\":1}".getBytes(StandardCharsets.UTF_8),
        "application/json");
    ofc.hold(
        "another-publisher",
        "method",
        MethodDocument.ID,
        MethodDocument.v1().bytes(),
        "application/json");
    Files.delete(tokenFile);
    ArtifactPublication.Outcome outcome = run(set(false), Duration.ofMillis(1200));
    // the method is held on the second page; the others need the token, which is missing
    assertThat(outcome.status()).isEqualTo(ArtifactPublication.Status.UNAVAILABLE);
    assertThat(outcome.code()).isEqualTo(OfeCode.OFC_TOKEN_UNREADABLE.name());
    assertThat(outcome.artifacts().get(1).result()).isEqualTo(Publisher.ArtifactResult.HELD);
    assertThat(posts()).isZero();
  }

  @Test
  void noLogLineCarriesTheTokenOrADocument() throws Exception {
    run(set(true), Duration.ofSeconds(5));
    String all = events.seen().toString();
    assertThat(all).doesNotContain(token).doesNotContain("AssertionDefinition");
  }
}
