package org.openfitnessframework.off.engine.publish;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;

/**
 * PROJ-17 AC-6 to AC-9, AC-11, EC-1 to EC-4, EC-6, EC-7 against the stand-in OFC, whose contract
 * checks must find nothing.
 */
class PublisherTest {

  @TempDir Path dir;

  private StandInOfc ofc;
  private Path evidenceDir;
  private Path tokenFile;
  private String token;
  private final RecordingListener events = new RecordingListener();

  @BeforeEach
  void setUp() throws IOException {
    ofc = new StandInOfc();
    token = "token-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(dir.resolve("token"), token);
    evidenceDir = dir.resolve("evidence");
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

  private ReportParts parts(List<TestReports.EvidenceFile> files) throws IOException {
    TestReports.writeEvidence(evidenceDir, files);
    byte[] jws = TestReports.jws(ofc.baseUrl() + "artifacts/sha256/", files);
    return ReportParts.read(jws, evidenceDir).value();
  }

  private static Publication.Outcome run(Publication publication) throws InterruptedException {
    Publication.Step step = publication.step();
    while (step instanceof Publication.Retry retry) {
      Thread.sleep(retry.delay().toMillis());
      step = publication.step();
    }
    return ((Publication.Done) step).outcome();
  }

  private Publication publication(Publisher publisher, ReportParts parts, Duration retryFor) {
    return new Publication(
        publisher,
        () -> Checked.ok(parts),
        parts.digest(),
        "job-1",
        Instant.now().plus(retryFor),
        Clock.systemUTC());
  }

  @Test
  void evidenceFirstThenTheReportThenUnchangedOnARerun() throws Exception {
    var a = TestReports.evidence("{\"a\":1}", "application/json");
    var b = TestReports.evidence("x,y\n1,2\n", "text/csv");
    ReportParts parts = parts(List.of(a, b, a));
    assertThat(parts.evidence()).hasSize(2);
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      Publication.Outcome first = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(first.status()).isEqualTo(Publication.Status.PUBLISHED);
      assertThat(first.parts())
          .extracting(Publisher.Part::type, Publisher.Part::sha256, Publisher.Part::result)
          .containsExactly(
              org.assertj.core.groups.Tuple.tuple("evidence", a.sha256(), Publisher.Result.STORED),
              org.assertj.core.groups.Tuple.tuple("evidence", b.sha256(), Publisher.Result.STORED),
              org.assertj.core.groups.Tuple.tuple(
                  "report", parts.digest(), Publisher.Result.STORED));
      assertThat(first.url())
          .isEqualTo(
              "https://localhost:" + ofc.port() + "/ofc/v1/artifacts/sha256/" + parts.digest());

      // the requests: exact bytes, media type from the sidecar, Content-Digest, bearer token
      List<StandInOfc.Request> requests = ofc.requests();
      assertThat(requests)
          .extracting(StandInOfc.Request::op)
          .containsExactly(Op.EVIDENCE, Op.EVIDENCE, Op.REPORT);
      assertThat(requests.get(0).body()).isEqualTo(a.content());
      assertThat(requests.get(0).header("Content-Type")).isEqualTo("application/json");
      assertThat(requests.get(0).query()).containsEntry("artifactType", "evidence");
      assertThat(requests.get(1).header("Content-Type")).isEqualTo("text/csv");
      assertThat(requests.get(0).header("Content-Digest")).startsWith("sha-256=:");
      assertThat(requests.get(2).body()).isEqualTo(parts.jws());
      assertThat(requests.get(2).header("Content-Type")).isEqualTo("application/vc+jwt");
      assertThat(requests.get(2).header("Authorization")).isEqualTo("Bearer " + token);

      Publication.Outcome again = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(again.status()).isEqualTo(Publication.Status.PUBLISHED);
      assertThat(again.parts())
          .extracting(Publisher.Part::result)
          .containsOnly(Publisher.Result.UNCHANGED);
    }
    assertThat(events.names()).contains("publish.finished");
    var finished = events.last("publish.finished");
    assertThat(finished).containsEntry("evidenceStored", 0L).containsEntry("evidenceUnchanged", 2L);
    assertThat(String.valueOf(finished.get("url"))).doesNotContain("?");
  }

  @Test
  void aReportWithoutEvidenceSendsOnlyTheReportAndARelativeLocationIsResolved() throws Exception {
    ofc.relativeLocation(true);
    ReportParts parts = parts(List.of());
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      Publication.Outcome outcome = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(outcome.status()).isEqualTo(Publication.Status.PUBLISHED);
      assertThat(outcome.url()).startsWith("https://localhost:" + ofc.port() + "/ofc/v1/");
    }
    assertThat(ofc.requests()).extracting(StandInOfc.Request::op).containsExactly(Op.REPORT);
  }

  @Test
  void aRefusedEvidenceFileStopsBeforeTheReport() throws Exception {
    var good = TestReports.evidence("ok", "text/plain");
    var bad = TestReports.evidence("<svg/>", "image/svg+xml");
    ReportParts parts = parts(List.of(good, bad));
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      Publication.Outcome outcome = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(outcome.status()).isEqualTo(Publication.Status.REFUSED);
      assertThat(outcome.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
      assertThat(outcome.parts())
          .last()
          .satisfies(p -> {
            assertThat(p.result()).isEqualTo(Publisher.Result.REFUSED);
            assertThat(p.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
          });
    }
    assertThat(ofc.count(Op.REPORT)).isZero();
    assertThat(events.last("publish.failed")).containsEntry("code", "UNSUPPORTED_MEDIA_TYPE");
  }

  @Test
  void aRefusedReportFailsWithTheOfcsCode() throws Exception {
    ofc.script(Op.REPORT, 422, "REPORT_REJECTED", null);
    ReportParts parts = parts(List.of(TestReports.evidence("e", "text/plain")));
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      Publication.Outcome outcome = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(outcome.status()).isEqualTo(Publication.Status.REFUSED);
      assertThat(outcome.code()).isEqualTo("REPORT_REJECTED");
    }
  }

  @Test
  void transientFailuresAreRetriedHonouringRetryAfter() throws Exception {
    ofc.script(Op.EVIDENCE, 503, "TOO_MANY_UPLOADS", 1);
    ofc.script(Op.REPORT, 500, "INTERNAL_ERROR", null);
    ReportParts parts = parts(List.of(TestReports.evidence("e", "text/plain")));
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(30)), Clock.systemUTC())) {
      Publication publication = publication(publisher, parts, Duration.ofSeconds(30));
      Publication.Step first = publication.step();
      assertThat(first).isInstanceOf(Publication.Retry.class);
      assertThat(((Publication.Retry) first).delay()).isEqualTo(Duration.ofSeconds(1));
      assertThat(((Publication.Retry) first).code()).isEqualTo("TOO_MANY_UPLOADS");
      Publication.Outcome outcome = run(publication);
      assertThat(outcome.status()).isEqualTo(Publication.Status.PUBLISHED);
      assertThat(publication.attempts()).isEqualTo(3);
    }
    assertThat(events.count("publish.retrying")).isEqualTo(2);
  }

  @Test
  void a401IsRetriedAndTheReplacedTokenFileIsUsed() throws Exception {
    String rotated = "rotated-" + UUID.randomUUID();
    ofc.token(rotated, true);
    Files.delete(tokenFile);
    ReportParts parts = parts(List.of());
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(30)), Clock.systemUTC())) {
      Publication publication = publication(publisher, parts, Duration.ofSeconds(30));
      Publication.Step step = publication.step();
      assertThat(((Publication.Retry) step).code()).isEqualTo("OFC_TOKEN_UNREADABLE");
      TestReports.tokenFile(tokenFile, "unknown-" + UUID.randomUUID());
      step = publication.step();
      assertThat(((Publication.Retry) step).code()).isEqualTo("AUTHENTICATION_FAILED");
      TestReports.tokenFile(tokenFile, rotated);
      assertThat(((Publication.Done) publication.step()).outcome().status())
          .isEqualTo(Publication.Status.PUBLISHED);
    }
    assertThat(ofc.requests().get(ofc.requests().size() - 1).header("Authorization"))
        .isEqualTo("Bearer " + rotated);
  }

  @Test
  void anUnreachableOfcIsUnavailableAfterTheDeadline() throws Exception {
    ReportParts parts = parts(List.of());
    int port = ofc.port();
    ofc.close();
    PublishSettings settings =
        new PublishSettings(
            URI.create("https://localhost:" + port + "/ofc/"),
            tokenFile,
            List.of(TestTls.get().ca()),
            Duration.ofSeconds(2),
            1);
    try (Publisher publisher = new Publisher(settings, Clock.systemUTC())) {
      long start = System.nanoTime();
      Publication.Outcome outcome = run(publication(publisher, parts, Duration.ofSeconds(2)));
      assertThat(outcome.status()).isEqualTo(Publication.Status.UNAVAILABLE);
      assertThat(outcome.code()).isEqualTo("OFC_UNREACHABLE");
      assertThat(Duration.ofNanos(System.nanoTime() - start))
          .isGreaterThanOrEqualTo(Duration.ofMillis(1900));
      assertThat(publisher.checkPublisher(Duration.ofSeconds(2)).check())
          .isEqualTo(Publisher.Check.UNREACHABLE);
    }
    ofc = new StandInOfc(); // for tearDown
  }

  @Test
  void anEquivocationIsPublishedWithAWarning() throws Exception {
    ofc.equivocation(true);
    ReportParts parts = parts(List.of());
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      assertThat(run(publication(publisher, parts, Duration.ofSeconds(5))).status())
          .isEqualTo(Publication.Status.PUBLISHED);
    }
    assertThat(events.last("publish.equivocation"))
        .containsEntry("reportDigest", parts.digest())
        .containsEntry("reportId", parts.reportId());
  }

  @Test
  void corruptOrMissingEvidenceFailsWithoutRetry() throws Exception {
    var e = TestReports.evidence("original", "text/plain");
    ReportParts parts = parts(List.of(e));
    Files.writeString(evidenceDir.resolve(e.sha256()), "changed");
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      Publication.Outcome corrupt = run(publication(publisher, parts, Duration.ofSeconds(5)));
      assertThat(corrupt.code()).isEqualTo("EVIDENCE_CORRUPT");
      assertThat(events.last("evidence.corrupt")).containsEntry("sha256", e.sha256());

      Files.delete(evidenceDir.resolve(e.sha256()));
      assertThat(run(publication(publisher, parts, Duration.ofSeconds(5))).code())
          .isEqualTo("PUBLICATION_INPUT_MISSING");

      Files.writeString(evidenceDir.resolve(e.sha256()), "original");
      Files.delete(evidenceDir.resolve(e.sha256() + ".json"));
      assertThat(run(publication(publisher, parts, Duration.ofSeconds(5))).code())
          .isEqualTo("PUBLICATION_INPUT_MISSING");

      Publication noSource =
          new Publication(
              publisher,
              () ->
                  Checked.failed(OfeCode.PUBLICATION_INPUT_MISSING, "report", "the report is gone"),
              parts.digest(),
              null,
              Instant.now(),
              Clock.systemUTC());
      assertThat(run(noSource).code()).isEqualTo("PUBLICATION_INPUT_MISSING");
    }
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void theNoEvidenceDirectoryCaseIsAMissingInput() throws Exception {
    var e = TestReports.evidence("x", "text/plain");
    byte[] jws = TestReports.jws("https://elsewhere.example/", List.of(e));
    ReportParts parts = ReportParts.read(jws, null).value();
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      assertThat(run(publication(publisher, parts, Duration.ofSeconds(5))).code())
          .isEqualTo("PUBLICATION_INPUT_MISSING");
    }
  }

  @Test
  void thePublisherCheck() throws Exception {
    try (Publisher publisher = new Publisher(settings(Duration.ofSeconds(5)), Clock.systemUTC())) {
      assertThat(publisher.checkPublisher(Duration.ofSeconds(5)).check())
          .isEqualTo(Publisher.Check.PUBLISHER);
      ofc.token(token, false);
      Publisher.PublisherCheck not = publisher.checkPublisher(Duration.ofSeconds(5));
      assertThat(not.check()).isEqualTo(Publisher.Check.NOT_PUBLISHER);
      assertThat(not.check().healthError()).isEqualTo("not_publisher");
      assertThat(not.check().isTransient()).isFalse();
      assertThat(not.code()).isEqualTo("OFC_NOT_PUBLISHER");

      ofc.script(Op.PUBLISHER, 503, "GATEWAY_JWKS_UNAVAILABLE", 3);
      Publisher.PublisherCheck down = publisher.checkPublisher(Duration.ofSeconds(5));
      assertThat(down.check()).isEqualTo(Publisher.Check.UNREACHABLE);
      assertThat(down.code()).isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
      assertThat(down.retryAfter()).isEqualTo(Duration.ofSeconds(3));

      TestReports.tokenFile(tokenFile, "wrong");
      Publisher.PublisherCheck rejected = publisher.checkPublisher(Duration.ofSeconds(5));
      assertThat(rejected.check()).isEqualTo(Publisher.Check.TOKEN_REJECTED);
      assertThat(rejected.check().healthError()).isEqualTo("token_rejected");

      Files.delete(tokenFile);
      assertThat(publisher.checkPublisher(Duration.ofSeconds(5)).check())
          .isEqualTo(Publisher.Check.TOKEN_UNREADABLE);
      assertThat(Publisher.Check.PUBLISHER.healthError()).isNull();
    }
  }

  @Test
  void anUntrustedServerIsUnreachable() throws Exception {
    PublishSettings untrusted =
        new PublishSettings(
            URI.create(ofc.baseUrl()), tokenFile, List.of(), Duration.ofSeconds(5), 1);
    try (Publisher publisher = new Publisher(untrusted, Clock.systemUTC())) {
      assertThat(publisher.checkPublisher(Duration.ofSeconds(5)).check())
          .isEqualTo(Publisher.Check.UNREACHABLE);
    }
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void theReportPartsAreReadStrictly() throws Exception {
    assertThat(ReportParts.read("not a jws".getBytes(StandardCharsets.US_ASCII), null).problems())
        .extracting(p -> p.code())
        .containsExactly(OfeCode.INVALID_REPORT);
    assertThat(ReportParts.read("a.b.c".getBytes(StandardCharsets.US_ASCII), null).problems())
        .extracting(p -> p.code())
        .containsExactly(OfeCode.INVALID_REPORT);
    assertThat(ReportParts.read("a.@@.c".getBytes(StandardCharsets.US_ASCII), null).isOk())
        .isFalse();
    assertThat(ReportParts.read("a.Zm9v=.c".getBytes(StandardCharsets.US_ASCII), null).isOk())
        .isFalse();
    byte[] jws = TestReports.jws("https://x.example/", List.of());
    byte[] withNewline =
        (new String(jws, StandardCharsets.US_ASCII) + "\n").getBytes(StandardCharsets.US_ASCII);
    ReportParts parts = ReportParts.read(withNewline, null).value();
    assertThat(parts.jws()).isEqualTo(jws);
    assertThat(parts.reportId()).startsWith("https://validator.example/reports/");
  }

  @Test
  void gapsNameEveryMissingOrMismatchingFile() throws Exception {
    var a = TestReports.evidence("a", "text/plain");
    var b = TestReports.evidence("b", "text/plain");
    var c = TestReports.evidence("c", "text/plain");
    var d = TestReports.evidence("d", "text/plain");
    TestReports.writeEvidence(evidenceDir, List.of(a, b, c));
    Files.writeString(evidenceDir.resolve(b.sha256()), "not b");
    Files.writeString(evidenceDir.resolve(c.sha256() + ".json"), "{\"size\":1}");
    byte[] jws = TestReports.jws("https://x.example/", List.of(a, b, c, d));
    ReportParts parts = ReportParts.read(jws, evidenceDir).value();
    assertThat(parts.gaps())
        .extracting(p -> p.code(), p -> p.source())
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                OfeCode.EVIDENCE_DIGEST_MISMATCH, "evidence sha-256 " + b.sha256()),
            org.assertj.core.groups.Tuple.tuple(
                OfeCode.EVIDENCE_SIDECAR_INVALID, "evidence sha-256 " + c.sha256()),
            org.assertj.core.groups.Tuple.tuple(
                OfeCode.EVIDENCE_MISSING, "evidence sha-256 " + d.sha256()));
    ReportParts noDir = ReportParts.read(jws, null).value();
    assertThat(noDir.gaps())
        .hasSize(4)
        .allSatisfy(p -> assertThat(p.code()).isEqualTo(OfeCode.EVIDENCE_MISSING));
  }
}
