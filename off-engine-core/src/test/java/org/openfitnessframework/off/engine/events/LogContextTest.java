package org.openfitnessframework.off.engine.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Request ids and their way into other threads (PROJ-15 AC-5, EC-1). */
class LogContextTest {

  @AfterEach
  void clear() {
    MDC.clear();
  }

  @Test
  void onlyShortIdsOfTheAllowedCharactersAreValid() {
    assertThat(LogContext.isValidRequestId("abc-123_X.y")).isTrue();
    assertThat(LogContext.isValidRequestId("a".repeat(128))).isTrue();
    assertThat(LogContext.isValidRequestId("a".repeat(129))).isFalse();
    assertThat(LogContext.isValidRequestId("")).isFalse();
    assertThat(LogContext.isValidRequestId(null)).isFalse();
    assertThat(LogContext.isValidRequestId("a b")).isFalse();
    assertThat(LogContext.isValidRequestId("a\nb")).isFalse();
    assertThat(LogContext.isValidRequestId("a\"b")).isFalse();
    assertThat(LogContext.isValidRequestId("ä")).isFalse();
    assertThat(LogContext.isValidRequestId(LogContext.newRequestId())).isTrue();
    assertThat(LogContext.newRequestId()).isNotEqualTo(LogContext.newRequestId());
  }

  @Test
  void aScopeSetsAndRestoresTheContext() {
    assertThat(LogContext.requestId()).isNull();
    LogContext.Scope outer = LogContext.open("r1", null);
    assertThat(LogContext.requestId()).isEqualTo("r1");
    assertThat(LogContext.jobId()).isNull();
    LogContext.within(
        "r2",
        "j2",
        () -> {
          assertThat(LogContext.requestId()).isEqualTo("r2");
          assertThat(LogContext.jobId()).isEqualTo("j2");
        });
    assertThat(LogContext.requestId()).isEqualTo("r1");
    assertThat(LogContext.jobId()).isNull();
    outer.close();
    assertThat(LogContext.requestId()).isNull();
  }

  @Test
  void wrappedTasksCarryTheContextIntoOtherThreads() throws Exception {
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      LogContext.within(
          "req",
          "job",
          () -> {
            try {
              Callable<String> callable =
                  LogContext.wrap(() -> LogContext.requestId() + "/" + LogContext.jobId());
              assertThat(pool.submit(callable).get()).isEqualTo("req/job");
              AtomicReference<String> seen = new AtomicReference<>();
              pool.submit(LogContext.wrap(() -> seen.set(String.valueOf(LogContext.jobId()))))
                  .get();
              assertThat(seen.get()).isEqualTo("job");
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
      // the pool thread does not keep the context
      assertThat(pool.submit(LogContext::requestId).get()).isNull();
      Callable<String> empty = LogContext.wrap(LogContext::requestId);
      assertThat(pool.submit(empty).get()).isNull();
    } finally {
      pool.shutdownNow();
    }
  }
}
