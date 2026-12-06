package org.openfitnessframework.off.engine.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

/** The event catalogue (PROJ-15 AC-3): stable names, fixed fields, listeners see every event. */
class OfeEventTest {

  private static final Pattern NAME = Pattern.compile("[a-z_]+(\\.[a-z_]+)+");
  private static final Pattern FIELD = Pattern.compile("[a-z][A-Za-z0-9]*");

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final Logger ofe = (Logger) LoggerFactory.getLogger("ofe");
  private Level before;

  @BeforeEach
  void attach() {
    log.start();
    ofe.addAppender(log);
    before = ofe.getLevel();
  }

  @AfterEach
  void detach() {
    ofe.detachAppender(log);
    ofe.setLevel(before);
  }

  @Test
  void namesAreUniqueStableAndFieldsWellFormed() {
    Set<String> names = new HashSet<>();
    for (OfeEvent event : OfeEvent.values()) {
      assertThat(event.eventName()).matches(NAME);
      assertThat(names.add(event.eventName())).as(event.eventName()).isTrue();
      assertThat(new HashSet<>(event.fields())).hasSameSizeAs(event.fields());
      assertThat(event.fields()).allSatisfy(f -> assertThat(f).matches(FIELD));
      assertThat(event.fields()).containsAll(event.requiredFields());
      assertThat(event.fields()).doesNotContain(LogContext.REQUEST_ID);
      assertThat(OfeEvent.byName(event.eventName())).isSameAs(event);
    }
    assertThat(OfeEvent.byName("no.such")).isNull();
  }

  @Test
  void theSpecsMinimumCatalogueIsThere() {
    for (String name :
        List.of(
            "service.started",
            "service.stopping",
            "config.loaded",
            "job.accepted",
            "job.started",
            "job.finished",
            "download.finished",
            "download.failed",
            "check.finished",
            "report.issued",
            "runner.connected",
            "runner.lost",
            "runner.mismatch",
            "auth.rejected",
            "http.request",
            "health.up",
            "health.down")) {
      assertThat(OfeEvent.byName(name)).as(name).isNotNull();
    }
    assertThat(OfeEvent.HTTP_REQUEST.level()).isEqualTo(org.slf4j.event.Level.DEBUG);
    assertThat(OfeEvent.JOB_FINISHED.fields())
        .contains("jobId", "client", "status", "durationMs", "statements", "reportId", "code");
    for (OfeEvent job :
        List.of(OfeEvent.JOB_ACCEPTED, OfeEvent.JOB_STARTED, OfeEvent.JOB_FINISHED)) {
      assertThat(job.requiredFields()).contains("jobId", "client");
    }
    assertThat(OfeEvent.HTTP_REQUEST.fields())
        .containsExactly("method", "route", "status", "durationMs");
    assertThat(OfeEvent.AUTH_REJECTED.fields()).containsExactly("reason", "forwardedFor");
  }

  @Test
  void aLineCarriesItsNameAsMessageItsFieldsAndTheMarker() {
    OfeEvent.JOB_FINISHED
        .line()
        .with("jobId", "j")
        .with("client", "c")
        .with("status", "succeeded")
        .with("durationMs", 12)
        .with("statements", 3)
        .with("reportId", "https://r")
        .with("code", (String) null)
        .log();
    ILoggingEvent event = log.list.get(log.list.size() - 1);
    assertThat(event.getMessage()).isEqualTo("job.finished");
    assertThat(event.getLoggerName()).isEqualTo("ofe.job.finished");
    assertThat(event.getMarkerList()).contains(OfeEvent.MARKER);
    assertThat(event.getKeyValuePairs())
        .extracting(p -> p.key)
        .containsExactly("jobId", "client", "status", "durationMs", "statements", "reportId");
    assertThat(event.getKeyValuePairs())
        .filteredOn(p -> p.key.equals("durationMs"))
        .extracting(p -> p.value)
        .containsExactly(12L);
  }

  @Test
  void listenersSeeEventsBelowTheLevelAndNeverBreakTheCaller() {
    List<String> seen = new ArrayList<>();
    EventListener listener = (event, fields) -> seen.add(event.eventName() + fields);
    EventListener broken =
        (event, fields) -> {
          throw new IllegalStateException("broken listener");
        };
    OfeEvent.addListener(listener);
    OfeEvent.addListener(broken);
    ofe.setLevel(Level.ERROR);
    try {
      OfeEvent.REPORT_ISSUED
          .line()
          .with("reportId", "r")
          .with("records", 2)
          .with("evidenceFiles", 0)
          .log();
    } finally {
      OfeEvent.removeListener(listener);
      OfeEvent.removeListener(broken);
    }
    assertThat(seen).containsExactly("report.issued{reportId=r, records=2, evidenceFiles=0}");
    assertThat(log.list).noneMatch(e -> e.getMessage().equals("report.issued"));
  }

  @Test
  void unknownOrMissingFieldsFailInTests() {
    assertThatThrownBy(() -> OfeEvent.HEALTH_UP.line().with("nope", "x"))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() -> OfeEvent.HEALTH_UP.log()).isInstanceOf(AssertionError.class);
  }

  @Test
  void exceptionsAreClassNamesOnlyNeverMessages() {
    Exception e = new UncheckedIOException("secret-message", new IOException("secret-cause"));
    OfeEvent.JOBDIR_CLEANUP_FAILED.line().exception(e).log();
    ILoggingEvent event = log.list.get(log.list.size() - 1);
    List<KeyValuePair> pairs = event.getKeyValuePairs();
    assertThat(pairs)
        .singleElement()
        .satisfies(p -> {
          assertThat(p.key).isEqualTo("exception");
          assertThat(p.value)
              .isEqualTo(
                  List.of(UncheckedIOException.class.getName(), IOException.class.getName()));
        });
    assertThat(event.getThrowableProxy()).isNull();
    assertThat(String.valueOf(pairs)).doesNotContain("secret");
  }

  @Test
  void valuesKeepTheirTypes() {
    AtomicReference<Map<String, Object>> seen = new AtomicReference<>();
    EventListener listener = (event, fields) -> seen.set(fields);
    OfeEvent.addListener(listener);
    try {
      OfeEvent.HEALTH_DOWN
          .line()
          .with("component", "runner")
          .with("error", "timeout")
          .with("critical", true)
          .log();
      assertThat(seen.get()).containsEntry("critical", true).containsEntry("error", "timeout");
      OfeEvent.ASSESS_REJECTED.line().with("codes", List.of("A", "B")).log();
      assertThat(seen.get()).containsEntry("codes", List.of("A", "B"));
      OfeEvent.CHECK_FINISHED
          .line()
          .with("statement", 0)
          .with("check", "c")
          .with("result", "earl:passed")
          .with("replaced", "none")
          .withNumber("durationMs", null)
          .log();
      assertThat(seen.get()).doesNotContainKey("durationMs");
    } finally {
      OfeEvent.removeListener(listener);
    }
  }
}
