package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import tools.jackson.databind.JsonNode;

/**
 * Structured logs and metrics of the service (PROJ-15 AC-4 to AC-6, AC-9 to AC-12, EC-1, EC-2,
 * EC-4) with a real engine and download.
 */
class ObservabilityTest {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final Pattern SAMPLE =
      Pattern.compile("^([a-zA-Z_:][a-zA-Z0-9_:]*)(\\{(.*)\\})? (\\S+)$");
  private static final Pattern LABEL =
      Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"((?:[^\"\\\\]|\\\\.)*)\"");

  @TempDir Path root;
  private ServerFixture fixture;
  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final Logger ofe = (Logger) LoggerFactory.getLogger("ofe");
  private @Nullable Level before;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    before = ofe.getLevel();
    log.start();
    ofe.addAppender(log);
  }

  @AfterEach
  void tearDown() throws IOException {
    fixture.close();
    ofe.detachAppender(log);
    ofe.setLevel(before);
  }

  private List<ILoggingEvent> lines() {
    synchronized (log) {
      return List.copyOf(log.list);
    }
  }

  private static Map<String, Object> fields(ILoggingEvent event) {
    Map<String, Object> fields = new HashMap<>();
    List<KeyValuePair> pairs = event.getKeyValuePairs();
    if (pairs != null) {
      pairs.forEach(p -> fields.put(p.key, p.value));
    }
    return fields;
  }

  private List<ILoggingEvent> events(String name) {
    return lines().stream().filter(e -> e.getMessage().equals(name)).toList();
  }

  private void startWithMetrics() {
    fixture.metrics = new MetricsSetup(true, 0, "1.2.3", "0123abc", "sha256:registry");
    fixture.start(ServiceSettings.localDefaults());
  }

  private HttpResponse<String> scrapeResponse() {
    try {
      return HTTP.send(
          HttpRequest.newBuilder(
                  URI.create("http://127.0.0.1:" + fixture.server().managementPort() + "/metrics"))
              .timeout(Duration.ofSeconds(10))
              .build(),
          HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** The samples of a scrape, keyed by name and sorted labels. */
  private Map<String, Double> scrape() {
    HttpResponse<String> response = scrapeResponse();
    assertThat(response.statusCode()).isEqualTo(200);
    Map<String, Double> samples = new HashMap<>();
    for (String line : response.body().lines().toList()) {
      if (line.isBlank() || line.startsWith("#")) {
        continue;
      }
      Matcher m = SAMPLE.matcher(line);
      assertThat(m.matches()).as(line).isTrue();
      samples.put(key(m.group(1), m.group(3)), Double.parseDouble(m.group(4)));
    }
    return samples;
  }

  private static String key(String name, @Nullable String labels) {
    TreeMap<String, String> sorted = new TreeMap<>();
    if (labels != null) {
      Matcher m = LABEL.matcher(labels);
      while (m.find()) {
        sorted.put(m.group(1), m.group(2));
      }
    }
    return name + sorted;
  }

  private static double delta(
      Map<String, Double> before, Map<String, Double> after, String name, String... labels) {
    TreeMap<String, String> sorted = new TreeMap<>();
    for (int i = 0; i + 1 < labels.length; i += 2) {
      sorted.put(labels[i], labels[i + 1]);
    }
    String key = name + sorted;
    return after.getOrDefault(key, 0.0) - before.getOrDefault(key, 0.0);
  }

  private static double sum(Map<String, Double> samples, String name) {
    return samples.entrySet().stream()
        .filter(e -> e.getKey().startsWith(name + "{"))
        .mapToDouble(Map.Entry::getValue)
        .sum();
  }

  /** Scrapes until the job counter has grown (the counter follows the job's last event). */
  private Map<String, Double> scrapeAfter(Map<String, Double> before, double jobs)
      throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    Map<String, Double> after = scrape();
    while (sum(after, "ofe_jobs_total") - sum(before, "ofe_jobs_total") < jobs
        && System.nanoTime() < end) {
      Thread.sleep(20);
      after = scrape();
    }
    return after;
  }

  private String submit(String order, String... headers) {
    HttpResponse<String> submitted = fixture.post(order, headers);
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    return ServerFixture.json(submitted).path("id").asString();
  }

  // ------------------------------------------------------------------------------- metrics

  @Test
  void metricsAreOffByDefaultAndNeverOnTheApiPort() {
    // AC-9
    fixture.start(ServiceSettings.localDefaults());
    assertThat(fixture.server().managementPort()).isEqualTo(-1);
    assertThat(fixture.get("/metrics").statusCode()).isEqualTo(404);
    assertThat(events("service.started"))
        .singleElement()
        .satisfies(e -> assertThat(fields(e)).doesNotContainKey("metricsPort"));
  }

  @Test
  void metricsAreServedOnTheManagementPortOnly() {
    // AC-9, AC-10
    startWithMetrics();
    int management = fixture.server().managementPort();
    assertThat(management).isPositive().isNotEqualTo(fixture.server().port());
    assertThat(fixture.get("/metrics").statusCode()).isEqualTo(404);
    HttpResponse<String> response = scrapeResponse();
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
    assertThat(response.body())
        .contains("# TYPE ofe_jobs_total counter")
        .contains("# TYPE ofe_jobs_queued gauge")
        .contains("# TYPE ofe_jobs_running gauge")
        .contains("# TYPE ofe_job_duration_seconds histogram")
        .contains("# TYPE ofe_downloads_total counter")
        .contains("# TYPE ofe_download_bytes_total counter")
        .contains("# TYPE ofe_reports_issued_total counter")
        .contains("# TYPE ofe_runner_up gauge")
        .contains("# TYPE ofe_auth_rejected_total counter")
        .contains(
            "ofe_build_info{commit=\"0123abc\",registry_digest=\"sha256:registry\","
                + "version=\"1.2.3\"} ")
        .contains("ofe_runner_up 0")
        .contains("ofe_jobs_queued 0")
        .contains("jvm_memory_used_bytes")
        .contains("jvm_threads_current");
    assertThat(events("service.started"))
        .singleElement()
        .satisfies(e -> assertThat(fields(e)).containsEntry("metricsPort", (long) management));
    // only GET /metrics on the management port
    try {
      HttpResponse<String> other =
          HTTP.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + management + "/v1/jobs"))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(other.statusCode()).isEqualTo(404);
    } catch (IOException | InterruptedException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void aJobChangesTheMetricsExactlyAsItRan() throws Exception {
    // AC-10, AC-11, AC-12
    startWithMetrics();
    Map<String, Double> before = scrape();
    String id = submit(fixture.order());
    JsonNode done = fixture.await(id, "succeeded");
    Map<String, Double> after = scrapeAfter(before, 1);

    assertThat(delta(before, after, "ofe_jobs_total", "status", "succeeded", "code", "none"))
        .isEqualTo(1);
    assertThat(sum(after, "ofe_jobs_total") - sum(before, "ofe_jobs_total")).isEqualTo(1);
    assertThat(delta(before, after, "ofe_job_duration_seconds_count", "status", "succeeded"))
        .isEqualTo(1);
    String check = AssessFixture.SCHEMA_CHECK;
    assertThat(
            delta(
                before,
                after,
                "ofe_checks_total",
                "check",
                check,
                "result",
                "earl:passed",
                "replaced",
                "none"))
        .isEqualTo(1);
    assertThat(sum(after, "ofe_checks_total") - sum(before, "ofe_checks_total")).isEqualTo(1);
    assertThat(delta(before, after, "ofe_check_duration_seconds_count", "check", check))
        .isEqualTo(1);
    assertThat(delta(before, after, "ofe_downloads_total", "result", "ok")).isEqualTo(1);
    assertThat(delta(before, after, "ofe_download_bytes_total", "result", "ok"))
        .isEqualTo(ServerFixture.BUILDINGS.length);
    assertThat(delta(before, after, "ofe_reports_issued_total")).isEqualTo(1);
    assertThat(delta(before, after, "ofe_auth_rejected_total")).isZero();

    // a job whose download fails: one failed job, one failed download, no check, no report
    Map<String, Double> second = after;
    String failed = submit(fixture.order(fixture.data.url("/data/missing.csv?token=secret")));
    JsonNode problem = fixture.await(failed, "failed").path("problem");
    Map<String, Double> third = scrapeAfter(second, 1);
    assertThat(
            delta(
                second,
                third,
                "ofe_jobs_total",
                "status",
                "failed",
                "code",
                problem.path("code").asString()))
        .isEqualTo(1);
    assertThat(sum(third, "ofe_jobs_total") - sum(second, "ofe_jobs_total")).isEqualTo(1);
    assertThat(delta(second, third, "ofe_downloads_total", "result", "ok")).isZero();
    assertThat(sum(third, "ofe_downloads_total") - sum(second, "ofe_downloads_total")).isEqualTo(1);
    assertThat(sum(third, "ofe_checks_total") - sum(second, "ofe_checks_total")).isZero();
    assertThat(delta(second, third, "ofe_reports_issued_total")).isZero();

    // AC-11: no subject, id, URL or host name in any label
    String text = scrapeResponse().body();
    // check series appear with the first statement judged
    assertThat(text)
        .contains("# TYPE ofe_checks_total counter")
        .contains("# TYPE ofe_check_duration_seconds histogram");
    assertThat(text)
        .doesNotContain(id)
        .doesNotContain(failed)
        .doesNotContain(done.path("report").path("id").asString())
        .doesNotContain("127.0.0.1")
        .doesNotContain("localhost")
        .doesNotContain("buildings")
        .doesNotContain("secret")
        .doesNotContain(ServiceSettings.LOCAL_SUBJECT + "\"");
  }

  @Test
  void theManagementPortInUseStopsTheStartWithAClearMessage() throws IOException {
    // EC-4
    try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      fixture.metrics = new MetricsSetup(true, taken.getLocalPort(), "1", "c", "d");
      assertThatThrownBy(() -> fixture.start(ServiceSettings.localDefaults()))
          .isInstanceOf(ManagementPortUnavailableException.class)
          .hasMessageContaining("metrics")
          .hasMessageContaining(Integer.toString(taken.getLocalPort()));
    }
    assertThat(events("service.started")).isEmpty();
  }

  // ---------------------------------------------------------------------------------- logs

  @Test
  void aJobsLinesCarryItsRequestIdAndTheFieldsOfTheCatalogue() throws Exception {
    // AC-4, AC-5
    fixture.start(ServiceSettings.localDefaults());
    HttpResponse<String> submitted =
        fixture.post(fixture.order(), LogContext.HEADER, "client-req_1.a");
    assertThat(submitted.statusCode()).isEqualTo(202);
    assertThat(submitted.headers().firstValue(LogContext.HEADER)).hasValue("client-req_1.a");
    String id = ServerFixture.json(submitted).path("id").asString();
    JsonNode done = fixture.await(id, "succeeded");
    awaitEvent("job.finished");

    List<ILoggingEvent> ofJob =
        lines().stream()
            .filter(e -> id.equals(e.getMDCPropertyMap().get(LogContext.JOB_ID)))
            .toList();
    assertThat(ofJob)
        .extracting(ILoggingEvent::getMessage)
        .contains(
            "job.accepted",
            "job.started",
            "download.started",
            "download.finished",
            "check.finished",
            "report.issued",
            "job.finished");
    assertThat(ofJob)
        .allSatisfy(e ->
            assertThat(e.getMDCPropertyMap())
                .containsEntry(LogContext.REQUEST_ID, "client-req_1.a"));

    Map<String, Object> accepted = fields(only("job.accepted"));
    assertThat(accepted)
        .containsEntry("client", ServiceSettings.LOCAL_SUBJECT)
        .containsEntry("statements", 1L);
    Map<String, Object> finished = fields(only("job.finished"));
    assertThat(finished)
        .containsEntry("client", ServiceSettings.LOCAL_SUBJECT)
        .containsEntry("status", "succeeded")
        .containsEntry("statements", 1L)
        .containsEntry("reportId", done.path("report").path("id").asString())
        .containsKey("durationMs")
        .doesNotContainKey("code");
    assertThat(fields(only("check.finished")))
        .containsEntry("check", AssessFixture.SCHEMA_CHECK)
        .containsEntry("result", "earl:passed")
        .containsEntry("replaced", "none")
        .containsKey("durationMs");
    assertThat(fields(only("download.finished")))
        .containsEntry("bytes", (long) ServerFixture.BUILDINGS.length);
  }

  private ILoggingEvent only(String name) {
    List<ILoggingEvent> found = events(name);
    assertThat(found).as(name).hasSize(1);
    return found.get(0);
  }

  private void awaitEvent(String name) throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (events(name).isEmpty() && System.nanoTime() < end) {
      Thread.sleep(20);
    }
  }

  @Test
  void invalidRequestIdsAreReplacedByNewOnes() {
    // EC-1
    fixture.start(ServiceSettings.localDefaults());
    for (String invalid : List.of("a".repeat(129), "with space", "semi;colon", "ümlaut")) {
      HttpResponse<String> response = fixture.get("/v1/jobs", LogContext.HEADER, invalid);
      String id = response.headers().firstValue(LogContext.HEADER).orElseThrow();
      assertThat(id).isNotEqualTo(invalid);
      assertThat(LogContext.isValidRequestId(id)).isTrue();
    }
    String generated =
        fixture.get("/v1/jobs").headers().firstValue(LogContext.HEADER).orElseThrow();
    assertThat(LogContext.isValidRequestId(generated)).isTrue();
    assertThat(
            fixture
                .get("/v1/jobs", LogContext.HEADER, "a".repeat(128))
                .headers()
                .firstValue(LogContext.HEADER))
        .hasValue("a".repeat(128));
  }

  @Test
  void requestsAreLoggedAtDebugWithTheRouteTemplate() throws Exception {
    // AC-2, AC-6
    fixture.start(ServiceSettings.localDefaults());
    String id = submit(fixture.order());
    fixture.await(id, "succeeded");
    assertThat(events("http.request")).isEmpty(); // INFO by default

    ofe.setLevel(Level.DEBUG);
    HttpResponse<String> job = fixture.get("/v1/jobs/" + id, LogContext.HEADER, "dbg-1");
    assertThat(job.statusCode()).isEqualTo(200);
    fixture.get("/no/such/path");
    awaitEvent("http.request");
    List<ILoggingEvent> requests = events("http.request");
    assertThat(requests).hasSizeGreaterThanOrEqualTo(2);
    ILoggingEvent first = requests.get(0);
    assertThat(fields(first))
        .containsEntry("method", "GET")
        .containsEntry("route", "/v1/jobs/{id}")
        .containsEntry("status", 200L)
        .containsKey("durationMs");
    assertThat(first.getMDCPropertyMap()).containsEntry(LogContext.REQUEST_ID, "dbg-1");
    assertThat(requests)
        .allSatisfy(e -> assertThat(String.valueOf(e.getKeyValuePairs())).doesNotContain(id));
    assertThat(requests).anySatisfy(e -> assertThat(fields(e)).containsEntry("status", 404L));
  }

  @Test
  void aFailingLogDoesNotFailAJob() throws Exception {
    // EC-2
    AppenderBase<ILoggingEvent> broken =
        new AppenderBase<>() {
          @Override
          protected void append(ILoggingEvent event) {
            throw new IllegalStateException("log is gone");
          }
        };
    broken.start();
    ofe.addAppender(broken);
    try {
      fixture.start(ServiceSettings.localDefaults());
      String id = submit(fixture.order());
      fixture.await(id, "succeeded");
      assertThat(fixture.get("/v1/jobs/" + id + "/report").statusCode()).isEqualTo(200);
    } finally {
      ofe.detachAppender(broken);
    }
  }
}
