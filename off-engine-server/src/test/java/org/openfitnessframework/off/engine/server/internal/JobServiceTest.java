package org.openfitnessframework.off.engine.server.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;

/** The job service with a scripted runner: failures, retention, cancellation, shutdown. */
@SuppressWarnings("NullAway") // problems and reports are asserted to be present
class JobServiceTest {

  @TempDir Path root;
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-06T10:00:00Z"));
  private final AtomicInteger ids = new AtomicInteger();
  private JobService service;

  @AfterEach
  void tearDown() {
    if (service != null) {
      service.shutdown(Duration.ZERO);
    }
  }

  private static Order order() {
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{\"assetId\":\"https://a.example/a\",\"representationId\":"
            + "\"https://a.example/r\",\"snapshotId\":\"https://a.example/s\",\"location\":"
            + "{\"url\":\"https://a.example/x.csv\"}},\"statements\":[{\"id\":\"s\","
            + "\"definition\":{\"id\":\"https://d.example/d\",\"digest\":{\"algorithm\":"
            + "\"sha-256\",\"value\":\""
            + "a".repeat(64)
            + "\"}},\"parameters\":{}}]}";
    return Order.read(json.getBytes(UTF_8), Path.of("/")).value();
  }

  private JobService start(BiFunction<Order, Path, JobRunner.Outcome> run, Duration retention) {
    JobRunner runner =
        new JobRunner() {
          @Override
          public List<EngineViolation> validate(Order order) {
            return List.of();
          }

          @Override
          public Outcome run(Order order, Path jobDirectory) {
            return run.apply(order, jobDirectory);
          }
        };
    service =
        new JobService(
            runner,
            new ReportStore(root.resolve("data")),
            root.resolve("jobs"),
            clock,
            () -> new UUID(0x4000L, 0x8000_0000_0000_0000L | ids.incrementAndGet()),
            new JobService.Limits(10, 1, 10, retention));
    service.start();
    return service;
  }

  private static JobRunner.Issued issued(String text) {
    byte[] jws = text.getBytes(UTF_8);
    return new JobRunner.Issued(
        "https://ofe.example/reports/1", jws, Digests.sha256(jws), Map.of("earl:passed", 1));
  }

  private JobView await(UUID id, JobStatus status) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() < end) {
      JobView view = service.find(id, "me").orElseThrow();
      if (view.status() == status) {
        return view;
      }
      Thread.sleep(5);
    }
    throw new AssertionError("job did not become " + status);
  }

  @Test
  void failuresBecomeProblemCodesWithoutTheirCause() throws Exception {
    start(
        (order, dir) -> {
          throw new AssessmentFailedException(OfeCode.REPORT_TOO_LARGE, "too large: /secret/path");
        },
        Duration.ofHours(1));
    JobView failed = await(service.submit("me", order()).id(), JobStatus.FAILED);
    assertThat(failed.problem().code()).isEqualTo("REPORT_TOO_LARGE");
    assertThat(failed.problem().detail()).doesNotContain("/secret");
  }

  @Test
  void internalErrorsBecomeInternalError() throws Exception {
    start(
        (order, dir) -> {
          throw new IllegalStateException("boom at /var/lib");
        },
        Duration.ofHours(1));
    JobView failed = await(service.submit("me", order()).id(), JobStatus.FAILED);
    assertThat(failed.problem().code()).isEqualTo("INTERNAL_ERROR");
    assertThat(failed.problem().detail()).doesNotContain("/var");
  }

  @Test
  void finishedJobsAreForgottenAfterTheRetentionButTheirReportsStay() throws Exception {
    start((order, dir) -> issued("a.b.c"), Duration.ofHours(24));
    UUID id = service.submit("me", order()).id();
    JobView done = await(id, JobStatus.SUCCEEDED);
    Path report = root.resolve("data/reports/" + done.report().digest().value() + ".jws");
    assertThat(report).hasContent("a.b.c");

    clock.advance(Duration.ofHours(23));
    assertThat(service.find(id, "me")).isPresent();
    clock.advance(Duration.ofHours(1));
    assertThat(service.find(id, "me")).isEmpty();
    assertThat(service.list("me", 20, null).jobs()).isEmpty();
    assertThat(report).exists();
  }

  @Test
  void theSweepForgetsExpiredJobsOfEverySubject() throws Exception {
    start((order, dir) -> issued("a.b.d"), Duration.ofMinutes(1));
    UUID id = service.submit("other", order()).id();
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (service.find(id, "other").orElseThrow().status() != JobStatus.SUCCEEDED
        && System.nanoTime() < end) {
      Thread.sleep(5);
    }
    clock.advance(Duration.ofMinutes(2));
    service.submit("me", order());
    assertThat(service.find(id, "other")).isEmpty();
  }

  @Test
  void aReportSignedAfterTheCancelIsNeverStoredOrShown() throws Exception {
    CountDownLatch signing = new CountDownLatch(1);
    CountDownLatch cancelled = new CountDownLatch(1);
    start(
        (order, dir) -> {
          signing.countDown();
          // the engine finishes signing although the worker was interrupted (EC-3)
          while (true) {
            try {
              if (cancelled.await(20, TimeUnit.SECONDS)) {
                break;
              }
            } catch (InterruptedException e) {
              // keep signing
            }
          }
          return issued("x.y.z");
        },
        Duration.ofHours(1));
    UUID id = service.submit("me", order()).id();
    assertThat(signing.await(20, TimeUnit.SECONDS)).isTrue();
    Thread canceller =
        Thread.ofVirtual()
            .start(() -> {
              JobView view = service.cancel(id, "me");
              assertThat(view.status()).isEqualTo(JobStatus.CANCELLED);
            });
    Thread.sleep(100);
    cancelled.countDown();
    canceller.join();
    JobView view = service.find(id, "me").orElseThrow();
    assertThat(view.status()).isEqualTo(JobStatus.CANCELLED);
    assertThat(view.report()).isNull();
    Path reports = root.resolve("data/reports");
    if (Files.exists(reports)) {
      try (var files = Files.list(reports)) {
        assertThat(files).isEmpty();
      }
    }
  }

  @Test
  void shutdownLetsRunningJobsFinishWithinTheGracePeriod() throws Exception {
    CountDownLatch running = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    start(
        (order, dir) -> {
          running.countDown();
          try {
            finish.await();
          } catch (InterruptedException e) {
            throw new IllegalStateException(e);
          }
          return issued("g.r.a");
        },
        Duration.ofHours(1));
    UUID first = service.submit("me", order()).id();
    assertThat(running.await(20, TimeUnit.SECONDS)).isTrue();
    UUID queued = service.submit("me", order()).id();
    Thread.ofVirtual()
        .start(() -> {
          try {
            Thread.sleep(100);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          finish.countDown();
        });
    service.shutdown(Duration.ofSeconds(20));
    assertThat(service.isShuttingDown()).isTrue();
    assertThat(service.find(first, "me").orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
    assertThat(service.find(queued, "me").orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    assertThatThrownBy(() -> service.submit("me", order()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo(ServiceCode.SHUTTING_DOWN));
    service.shutdown(Duration.ZERO);
  }

  @Test
  void reportsAreWriteOnce() throws IOException {
    ReportStore store = new ReportStore(root);
    byte[] jws = "a.b.c".getBytes(UTF_8);
    String hex = Digests.sha256(jws).value();
    store.store(hex, jws);
    store.store(hex, jws);
    assertThat(store.read(hex)).isEqualTo(jws);
    assertThatThrownBy(() -> store.store(hex, "other".getBytes(UTF_8)))
        .isInstanceOf(IOException.class);
    assertThatThrownBy(() -> store.read("../x")).isInstanceOf(IllegalArgumentException.class);
    store.delete(hex);
    assertThat(root.resolve("reports/" + hex + ".jws")).doesNotExist();
  }
}
