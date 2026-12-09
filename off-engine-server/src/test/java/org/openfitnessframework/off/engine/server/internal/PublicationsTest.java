package org.openfitnessframework.off.engine.server.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.publish.PublicationRecords;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.Publisher;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.TestReports;

/**
 * PROJ-17 AC-13, AC-14: when a publication ends, its record and the counters of the {@code ofc}
 * health entry change before the job resource shows the outcome. Before, the job could show {@code
 * published} while {@code /health} still counted the publication as pending.
 *
 * <p>The test holds the monitor of the publication's {@link Publications.State}: {@code
 * State.end(…)}, which makes the outcome visible, is synchronized and therefore waits. Everything
 * that must happen before it can be observed meanwhile; if it came after, the condition never holds
 * and the wait fails. No timing assumption decides the result.
 */
class PublicationsTest {

  private static final Duration WAIT = Duration.ofSeconds(20);

  @TempDir Path root;

  private StandInOfc ofc;
  private Path data;
  private Publications publications;

  @BeforeEach
  void setUp() throws IOException {
    ofc = new StandInOfc();
    String token = "ofc-" + UUID.randomUUID();
    ofc.token(token, true);
    Path tokenFile = TestReports.tokenFile(root.resolve("ofc-token"), token);
    data = root.resolve("data");
    Files.createDirectories(data);
    PublishSettings settings =
        new PublishSettings(
            URI.create(ofc.baseUrl()),
            tokenFile,
            List.of(TestTls.get().ca()),
            Duration.ofMinutes(1),
            2);
    publications =
        new Publications(new Publisher(settings, Clock.systemUTC()), data, Clock.systemUTC());
  }

  @AfterEach
  void tearDown() throws IOException {
    publications.close();
    assertThat(ofc.violations()).isEmpty();
    ofc.close();
  }

  @Test
  void aPublishedReportIsCountedBeforeTheJobShowsIt() throws Exception {
    byte[] jws = TestReports.jws("https://ofe.example/evidence/", List.of());
    String digest = Digests.sha256(jws).value();
    Path reports = data.resolve(ReportStore.FOLDER);
    Files.createDirectories(reports);
    Files.write(reports.resolve(digest + ".jws"), jws);

    Publications.State state = publications.register("job-1", digest, Instant.now());
    assertThat(publications.pending()).isEqualTo(1);
    synchronized (state) {
      publications.start(state);
      await(() -> publications.pending() == 0, "the publication is no longer counted as pending");
      assertThat(state.status()).isEqualTo(Publications.Status.PENDING);
      assertThat(publications.failed()).isZero();
      assertThat(new PublicationRecords(data).list()).isEmpty();
    }
    await(() -> state.status() == Publications.Status.PUBLISHED, "the job shows it as published");
    assertThat(ofc.holds(digest)).isTrue();
    assertThat(publications.healthDetails())
        .containsEntry("pending", 0L)
        .containsEntry("failed", 0L);
  }

  @Test
  void aFailedPublicationIsCountedBeforeTheJobShowsIt() throws Exception {
    // no stored report: the publication fails at once with PUBLICATION_INPUT_MISSING, without retry
    String digest = "0".repeat(64);
    Publications.State state = publications.register("job-2", digest, Instant.now());
    synchronized (state) {
      publications.start(state);
      await(
          () -> publications.pending() == 0 && publications.failed() == 1,
          "the failure is counted and the publication no longer pending");
      assertThat(state.status()).isEqualTo(Publications.Status.PENDING);
      assertThat(new PublicationRecords(data).list()).isEmpty();
    }
    await(() -> state.status() == Publications.Status.FAILED, "the job shows it as failed");
    assertThat(state.view().code()).isEqualTo("PUBLICATION_INPUT_MISSING");
  }

  private static void await(BooleanSupplier condition, String what) throws InterruptedException {
    long end = System.nanoTime() + WAIT.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > end) {
        throw new AssertionError("not within " + WAIT + ": " + what);
      }
      Thread.sleep(5);
    }
  }
}
