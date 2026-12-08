package org.openfitnessframework.off.engine.server.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.events.OfeEvent;

/** The metrics follow the catalogue events (PROJ-15 AC-10 to AC-12, EC-3). */
class OfeMetricsTest {

  private static final OfeMetrics.BuildInfo BUILD =
      new OfeMetrics.BuildInfo("1.0.0", "abc", "sha256:x");

  private static String text(OfeMetrics metrics) {
    return new String(metrics.scrape(), UTF_8);
  }

  @Test
  void unusualCheckIdsAreEscapedNeverDropped() {
    // EC-3
    try (OfeMetrics metrics = new OfeMetrics(BUILD, () -> 0, () -> 0, () -> false, false)) {
      metrics.listen();
      OfeEvent.CHECK_FINISHED
          .line()
          .with("statement", 0)
          .with("check", "urn:x:a\"b\\c\nd")
          .with("result", "earl:failed")
          .with("replaced", "none")
          .with("durationMs", 1500)
          .log();
      String text = text(metrics);
      assertThat(text)
          .contains(
              "ofe_checks_total{check=\"urn:x:a\\\"b\\\\c\\nd\",replaced=\"none\","
                  + "result=\"earl:failed\"} 1")
          .contains("ofe_check_duration_seconds_count{check=\"urn:x:a\\\"b\\\\c\\nd\"} 1")
          .contains("ofe_check_duration_seconds_sum{check=\"urn:x:a\\\"b\\\\c\\nd\"} 1.5");
    }
  }

  @Test
  void workerStartsAreAHistogram() {
    // PROJ-20 AC-16
    try (OfeMetrics metrics = new OfeMetrics(BUILD, () -> 0, () -> 0, () -> false, false)) {
      metrics.listen();
      OfeEvent.RUNNER_WORKER_STARTED
          .line()
          .with("source", "built-in")
          .with("durationMs", 700)
          .log();
      assertThat(text(metrics))
          .contains("# TYPE ofe_runner_worker_start_seconds histogram")
          .contains("ofe_runner_worker_start_seconds_count 1")
          .contains("ofe_runner_worker_start_seconds_sum 0.7")
          .contains("ofe_runner_worker_start_seconds_bucket{le=\"1.0\"} 1");
    }
  }

  @Test
  void eventsChangeTheirMetricsOnlyWhileListening() {
    AtomicBoolean up = new AtomicBoolean();
    try (OfeMetrics metrics = new OfeMetrics(BUILD, () -> 3, () -> 2, up::get, true)) {
      OfeEvent.AUTH_REJECTED.line().with("reason", "EXPIRED").log();
      assertThat(text(metrics)).contains("ofe_auth_rejected_total 0");
      metrics.listen();
      metrics.listen(); // once only
      OfeEvent.AUTH_REJECTED.line().with("reason", "EXPIRED").log();
      OfeEvent.DOWNLOAD_FAILED
          .line()
          .with("file", "data.csv")
          .with("code", "DOWNLOAD_TOO_LARGE")
          .with("bytes", 10)
          .with("durationMs", 5)
          .log();
      OfeEvent.JOB_FINISHED
          .line()
          .with("jobId", "j")
          .with("client", "c")
          .with("status", "failed")
          .with("durationMs", 2000)
          .with("statements", 1)
          .with("code", "ASSESSMENT_REJECTED")
          .log();
      OfeEvent.CHECK_FINISHED
          .line()
          .with("statement", 0)
          .with("check", "c")
          .with("result", "earl:passed")
          .with("replaced", "none")
          .log(); // no duration: counted, not timed
      up.set(true);
      String text = text(metrics);
      assertThat(text)
          .contains("ofe_auth_rejected_total 1")
          .contains("ofe_downloads_total{result=\"DOWNLOAD_TOO_LARGE\"} 1")
          .contains("ofe_download_bytes_total{result=\"DOWNLOAD_TOO_LARGE\"} 10")
          .contains("ofe_jobs_total{code=\"ASSESSMENT_REJECTED\",status=\"failed\"} 1")
          .contains("ofe_job_duration_seconds_sum{status=\"failed\"} 2")
          .contains("ofe_checks_total{check=\"c\"")
          .doesNotContain("ofe_check_duration_seconds_count{check=\"c\"}")
          .contains("ofe_jobs_queued 3")
          .contains("ofe_jobs_running 2")
          .contains("ofe_runner_up 1");
      assertThat(metrics.families()).anyMatch(f -> f.startsWith("jvm_"));
    }
  }
}
