package org.openfitnessframework.off.engine.server.internal;

import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.GaugeWithCallback;
import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.core.metrics.Info;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.EventListener;
import org.openfitnessframework.off.engine.events.OfeEvent;

/**
 * The OFE's Prometheus metrics (PROJ-15 AC-10 to AC-13). Counters and histograms change only
 * through the catalogue events they listen to ({@code job.finished}, {@code check.finished}, {@code
 * download.finished|failed}, {@code report.issued}, {@code auth.rejected}, {@code
 * publish.finished|failed|retrying}, {@code runner.worker_started}), so logs and metrics never
 * disagree; gauges are read when scraped. Label values come only from fixed sets (statuses, codes,
 * results) or the check registry (check ids), never from subjects, ids, URLs or record values.
 */
public final class OfeMetrics implements EventListener, AutoCloseable {

  /** The value of {@code code} and {@code replaced} when there is none. */
  public static final String NONE = "none";

  /** The value of {@code result} of a download that finished. */
  public static final String DOWNLOAD_OK = "ok";

  /** The value of {@code result} of a publication that was published. */
  public static final String PUBLISHED = "published";

  /** The value of {@code result} of a publication that failed. */
  public static final String FAILED = "failed";

  /** Content type of the Prometheus text format. */
  public static final String CONTENT_TYPE = PrometheusTextFormatWriter.CONTENT_TYPE;

  private static final double[] JOB_BUCKETS = {1, 5, 15, 30, 60, 120, 300, 600, 1800, 3600, 7200};
  private static final double[] WORKER_BUCKETS = {0.1, 0.25, 0.5, 1, 2, 5, 10, 30, 60};
  private static final double[] CHECK_BUCKETS = {
    0.01, 0.05, 0.1, 0.5, 1, 5, 10, 30, 60, 120, 300, 600, 1800
  };

  /**
   * What {@code ofe_build_info} shows.
   *
   * @param version the OFE's version
   * @param commit the Git commit of the build
   * @param registryDigest the digest of the check registry
   */
  public record BuildInfo(String version, String commit, String registryDigest) {
    /** Checks the values. */
    public BuildInfo {
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(commit, "commit");
      Objects.requireNonNull(registryDigest, "registryDigest");
    }
  }

  private final PrometheusRegistry registry = new PrometheusRegistry();
  private final PrometheusTextFormatWriter writer = PrometheusTextFormatWriter.create();
  private final Counter jobs;
  private final Histogram jobDuration;
  private final Counter checks;
  private final Histogram checkDuration;
  private final Histogram workerStart;
  private final Counter downloads;
  private final Counter downloadBytes;
  private final Counter reports;
  private final Counter authRejected;
  private final Counter publications;
  private final Counter publicationRetries;
  private boolean listening;

  /**
   * Creates the metrics; {@link #listen()} connects them to the events.
   *
   * @param build the build info
   * @param queued the number of queued jobs
   * @param running the number of running jobs
   * @param runnerUp whether the check runner is ready ({@code false} without one)
   * @param jvm whether to register the standard JVM metrics
   */
  public OfeMetrics(
      BuildInfo build,
      IntSupplier queued,
      IntSupplier running,
      BooleanSupplier runnerUp,
      boolean jvm) {
    this(build, queued, running, runnerUp, () -> 0, jvm);
  }

  /**
   * Creates the metrics with the number of pending publications (PROJ-17 AC-20).
   *
   * @param build the build info
   * @param queued the number of queued jobs
   * @param running the number of running jobs
   * @param runnerUp whether the check runner is ready
   * @param pendingPublications the number of publications waiting or running (0 without publishing)
   * @param jvm whether to register the standard JVM metrics
   */
  public OfeMetrics(
      BuildInfo build,
      IntSupplier queued,
      IntSupplier running,
      BooleanSupplier runnerUp,
      IntSupplier pendingPublications,
      boolean jvm) {
    jobs =
        Counter.builder()
            .name("ofe_jobs_total")
            .help("Jobs that ended, by status and problem code")
            .labelNames("status", "code")
            .register(registry);
    GaugeWithCallback.builder()
        .name("ofe_jobs_queued")
        .help("Jobs waiting in the queue")
        .callback(cb -> cb.call(queued.getAsInt()))
        .register(registry);
    GaugeWithCallback.builder()
        .name("ofe_jobs_running")
        .help("Jobs running now")
        .callback(cb -> cb.call(running.getAsInt()))
        .register(registry);
    jobDuration =
        Histogram.builder()
            .name("ofe_job_duration_seconds")
            .help("Run time of jobs from start to end, by status (0 for jobs never started)")
            .labelNames("status")
            .classicOnly()
            .classicUpperBounds(JOB_BUCKETS)
            .register(registry);
    checks =
        Counter.builder()
            .name("ofe_checks_total")
            .help("Statements judged, by check, result and replacement code")
            .labelNames("check", "result", "replaced")
            .register(registry);
    checkDuration =
        Histogram.builder()
            .name("ofe_check_duration_seconds")
            .help("Run time of checks, by check")
            .labelNames("check")
            .classicOnly()
            .classicUpperBounds(CHECK_BUCKETS)
            .register(registry);
    workerStart =
        Histogram.builder()
            .name("ofe_runner_worker_start_seconds")
            .help("Start time of the check runner's workers, from process start until loaded")
            .classicOnly()
            .classicUpperBounds(WORKER_BUCKETS)
            .register(registry);
    downloads =
        Counter.builder()
            .name("ofe_downloads_total")
            .help("Downloads that ended, by result (ok or the problem code)")
            .labelNames("result")
            .register(registry);
    downloadBytes =
        Counter.builder()
            .name("ofe_download_bytes_total")
            .help("Bytes downloaded, by result (ok or the problem code)")
            .labelNames("result")
            .register(registry);
    reports =
        Counter.builder()
            .name("ofe_reports_issued_total")
            .help("Reports signed")
            .register(registry);
    GaugeWithCallback.builder()
        .name("ofe_runner_up")
        .help("1 while the check runner is connected and its hello matches, else 0")
        .callback(cb -> cb.call(runnerUp.getAsBoolean() ? 1 : 0))
        .register(registry);
    authRejected =
        Counter.builder()
            .name("ofe_auth_rejected_total")
            .help("Job requests refused (401, or 403 without the submit role)")
            .register(registry);
    publications =
        Counter.builder()
            .name("ofe_publications_total")
            .help("Publications to the OFC that ended, by result (published or failed)")
            .labelNames("result")
            .register(registry);
    GaugeWithCallback.builder()
        .name("ofe_publications_pending")
        .help("Publications to the OFC waiting or running now")
        .callback(cb -> cb.call(pendingPublications.getAsInt()))
        .register(registry);
    publicationRetries =
        Counter.builder()
            .name("ofe_publication_retries_total")
            .help("Publication attempts that failed transiently and are repeated")
            .register(registry);
    Info info =
        Info.builder()
            .name("ofe_build_info")
            .help("The OFE's version, commit and check registry digest")
            .labelNames("version", "commit", "registry_digest")
            .register(registry);
    info.setLabelValues(build.version(), build.commit(), build.registryDigest());
    if (jvm) {
      JvmMetrics.builder().register(registry);
    }
    // series that exist from the start, so dashboards see 0 instead of no data
    for (JobStatus status : List.of(JobStatus.SUCCEEDED, JobStatus.FAILED, JobStatus.CANCELLED)) {
      jobDuration.labelValues(status.json());
    }
    jobs.labelValues(JobStatus.SUCCEEDED.json(), NONE);
    jobs.labelValues(JobStatus.CANCELLED.json(), NONE);
    downloads.labelValues(DOWNLOAD_OK);
    downloadBytes.labelValues(DOWNLOAD_OK);
    publications.labelValues(PUBLISHED);
    publications.labelValues(FAILED);
  }

  /** Starts listening to the catalogue events. */
  public synchronized void listen() {
    if (!listening) {
      OfeEvent.addListener(this);
      listening = true;
    }
  }

  /** Stops listening. */
  @Override
  public synchronized void close() {
    OfeEvent.removeListener(this);
    listening = false;
  }

  @Override
  public void onEvent(OfeEvent event, Map<String, Object> fields) {
    switch (event) {
      case JOB_FINISHED -> {
        String status = text(fields, "status");
        jobs.labelValues(status, orNone(fields.get("code"))).inc();
        jobDuration.labelValues(status).observe(seconds(fields.get("durationMs")));
      }
      case CHECK_FINISHED -> {
        String check = text(fields, "check");
        checks.labelValues(check, text(fields, "result"), text(fields, "replaced")).inc();
        Object duration = fields.get("durationMs");
        if (duration != null) {
          checkDuration.labelValues(check).observe(seconds(duration));
        }
      }
      case RUNNER_WORKER_STARTED -> {
        Object duration = fields.get("durationMs");
        if (duration != null) {
          workerStart.observe(seconds(duration));
        }
      }
      case DOWNLOAD_FINISHED -> downloaded(DOWNLOAD_OK, fields.get("bytes"));
      case DOWNLOAD_FAILED -> downloaded(text(fields, "code"), fields.get("bytes"));
      case REPORT_ISSUED -> reports.inc();
      case AUTH_REJECTED -> authRejected.inc();
      case PUBLISH_FINISHED -> publications.labelValues(PUBLISHED).inc();
      case PUBLISH_FAILED -> publications.labelValues(FAILED).inc();
      case PUBLISH_RETRYING -> publicationRetries.inc();
      default -> {
        // other events have no metric
      }
    }
  }

  private void downloaded(String result, @Nullable Object bytes) {
    downloads.labelValues(result).inc();
    long n = bytes instanceof Long l ? l : 0;
    downloadBytes.labelValues(result).inc(Math.max(0, n));
  }

  /**
   * The metrics in the Prometheus text format.
   *
   * @return the text, UTF-8
   */
  public byte[] scrape() {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try {
      writer.write(out, registry.scrape());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out.toByteArray();
  }

  /**
   * The names of every registered metric family (tests).
   *
   * @return the names as in the text format
   */
  List<String> families() {
    return registry.scrape().stream().map(s -> s.getMetadata().getPrometheusName()).toList();
  }

  private static String text(Map<String, Object> fields, String name) {
    Object value = fields.get(name);
    return value == null ? NONE : value.toString();
  }

  private static String orNone(@Nullable Object value) {
    return value == null ? NONE : value.toString();
  }

  private static double seconds(@Nullable Object millis) {
    return millis instanceof Long l ? Math.max(0, l) / 1000.0 : 0;
  }
}
