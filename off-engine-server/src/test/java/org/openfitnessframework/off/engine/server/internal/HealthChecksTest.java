package org.openfitnessframework.off.engine.server.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** {@link HealthChecks} (PROJ-3 AC-5, AC-9, EC-3). */
class HealthChecksTest {

  private static HealthComponent up(String name, boolean critical) {
    return new HealthComponent(name, critical, () -> null);
  }

  private static HealthComponent down(String name, boolean critical) {
    return new HealthComponent(name, critical, () -> "broken");
  }

  @Test
  void theOverallStatusFollowsTheCriticalComponents() {
    HealthChecks all = new HealthChecks(List.of(up("a", true), up("b", false)));
    assertThat(HealthChecks.status(all.check(false))).isEqualTo(HealthChecks.Status.UP);

    HealthChecks degraded = new HealthChecks(List.of(up("a", true), down("b", false)));
    assertThat(HealthChecks.status(degraded.check(false))).isEqualTo(HealthChecks.Status.DEGRADED);
    assertThat(HealthChecks.status(degraded.check(true))).isEqualTo(HealthChecks.Status.UP);

    HealthChecks critical = new HealthChecks(List.of(down("a", true), down("b", false)));
    assertThat(HealthChecks.status(critical.check(false))).isEqualTo(HealthChecks.Status.DOWN);
  }

  @Test
  void criticalOnlyChecksOnlyTheCriticalComponents() {
    AtomicInteger optional = new AtomicInteger();
    HealthChecks checks =
        new HealthChecks(
            List.of(
                up("a", true),
                new HealthComponent(
                    "b",
                    false,
                    () -> {
                      optional.incrementAndGet();
                      return null;
                    })));
    assertThat(checks.check(true)).extracting(HealthChecks.Result::name).containsExactly("a");
    assertThat(optional.get()).isZero();
  }

  @Test
  void aHangingComponentIsDownWithTimeoutWithinTheLimitAndIsNotStartedAgain() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger runs = new AtomicInteger();
    HealthChecks checks =
        new HealthChecks(
            List.of(
                up("fast", true),
                new HealthComponent(
                    "slow",
                    false,
                    () -> {
                      runs.incrementAndGet();
                      release.await(30, TimeUnit.SECONDS);
                      return null;
                    })),
            Duration.ofMillis(300),
            Duration.ofMillis(50));
    try {
      long start = System.nanoTime();
      List<HealthChecks.Result> results = checks.check(false);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
      HealthChecks.Result slow = results.get(1);
      assertThat(slow.up()).isFalse();
      assertThat(slow.error()).isEqualTo("timeout");
      assertThat(results.get(0).up()).isTrue();

      Thread.sleep(100); // past the cache time: the hanging check is waited for, not restarted
      assertThat(checks.check(false).get(1).error()).isEqualTo("timeout");
      assertThat(runs.get()).isEqualTo(1);
    } finally {
      release.countDown();
    }
  }

  @Test
  void concurrentRequestsShareOneCheckAndResultsAreReusedBriefly() throws Exception {
    AtomicInteger runs = new AtomicInteger();
    HealthChecks checks =
        new HealthChecks(
            List.of(
                new HealthComponent(
                    "a",
                    true,
                    () -> {
                      runs.incrementAndGet();
                      Thread.sleep(200);
                      return null;
                    })),
            Duration.ofSeconds(3),
            Duration.ofSeconds(2));
    List<Thread> threads = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      threads.add(Thread.ofVirtual().start(() -> checks.check(false)));
    }
    for (Thread thread : threads) {
      thread.join();
    }
    checks.check(false);
    assertThat(runs.get()).isEqualTo(1);
  }

  @Test
  void aThrowingCheckIsDownWithAFixedError() {
    HealthChecks checks =
        new HealthChecks(
            List.of(
                new HealthComponent(
                    "a",
                    true,
                    () -> {
                      throw new IllegalStateException("/secret/path token=abc");
                    })));
    HealthChecks.Result result = checks.check(false).get(0);
    assertThat(result.up()).isFalse();
    assertThat(result.error()).isEqualTo("check failed");
  }

  @Test
  void anUpComponentHasItsLatency() {
    HealthChecks.Result result = new HealthChecks(List.of(up("a", true))).check(false).get(0);
    assertThat(result.up()).isTrue();
    assertThat(result.error()).isNull();
    assertThat(result.latencyMs()).isNotNegative();
    assertThat(result.critical()).isTrue();
  }
}
