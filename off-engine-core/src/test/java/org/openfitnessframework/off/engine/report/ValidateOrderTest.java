package org.openfitnessframework.off.engine.report;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA_CHECK;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;

/**
 * {@link OffEngine#validate(Order)} and {@link OffEngine#assess(Order, byte[], Path)} for the HTTP
 * service (PROJ-13 AC-7, AC-12).
 */
class ValidateOrderTest {

  private static final String IDS =
      "\"assetId\":\"https://data.example.org/a\",\"representationId\":"
          + "\"https://data.example.org/a/csv\",\"snapshotId\":\"https://data.example.org/a/s1\"";

  @TempDir Path temp;
  private AssessFixture fixture;
  private TestHttpsServer server;
  private final List<String> seen = Collections.synchronizedList(new ArrayList<>());
  private final byte[] buildings = "id,height\n1,10\n".getBytes(UTF_8);

  @BeforeEach
  void setUp() throws IOException {
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("f")));
    server = new TestHttpsServer();
    server.ok("/data/buildings.csv", buildings);
  }

  @AfterEach
  void tearDown() throws IOException {
    server.close();
  }

  private OffEngine engine(TestCheck check) {
    Map<ConfigKey, String> config = new EnumMap<>(ConfigKey.class);
    config.put(ConfigKey.DOWNLOAD_ALLOWLIST, "localhost");
    config.put(ConfigKey.DOWNLOAD_CA_FILE, TestTls.get().caPem().toString());
    return fixture.engine(List.of(check), config);
  }

  private TestCheck check() {
    return new TestCheck(
        SCHEMA_CHECK,
        "1.0.0",
        c -> {
          seen.add(c.snapshot().toString());
          return CheckResult.test(Outcome.PASSED);
        },
        SCHEMA);
  }

  private static String statements(String id1, String id2) {
    String ref = new String(Jcs.write(SCHEMA.ref().toJson()).value(), UTF_8);
    String one =
        "{\"id\":\""
            + id1
            + "\",\"definition\":"
            + ref
            + ",\"parameters\":{\"schema\":"
            + ref
            + "}}";
    String two =
        "{\"id\":\""
            + id2
            + "\",\"definition\":"
            + ref
            + ",\"parameters\":{\"schema\":"
            + ref
            + "}}";
    return "[" + one + "," + two + "]";
  }

  private static Order order(String snapshot, String rest) {
    String json =
        "{\"format\":\"" + OrderFormat.ID + "\",\"snapshot\":" + snapshot + "," + rest + "}";
    EngineValidation<Order> order = Order.read(json.getBytes(UTF_8), Path.of("/"));
    assertThat(order.isValid()).as(order.violations().toString()).isTrue();
    return order.value();
  }

  private String url(String url) {
    return "{" + IDS + ",\"location\":{\"url\":\"" + url + "\"}}";
  }

  private static List<String> codes(List<EngineViolation> violations) {
    return violations.stream().map(v -> v.code() + " " + v.input() + " " + v.location()).toList();
  }

  @Test
  void aValidOrderPassesWithoutDownloadingAnything() {
    Order order =
        order(url(server.url("/data/buildings.csv")), "\"statements\":" + statements("a", "b"));
    assertThat(engine(check()).validate(order)).isEmpty();
    assertThat(server.count("/data/buildings.csv")).isZero();
    assertThat(seen).isEmpty();
  }

  @Test
  void blockedUrlsAndWrongFormsAreFoundBeforeAnyDownload() {
    OffEngine engine = engine(check());
    assertThat(
            codes(
                engine.validate(
                    order(
                        url("http://data.example.org/a.csv"),
                        "\"statements\":" + statements("a", "b")))))
        .containsExactly("DOWNLOAD_BLOCKED snapshot ");
    String manifestBinding =
        "{\"binding\":{"
            + IDS
            + ",\"digestKind\":\"manifest\",\"digest\":"
            + new String(Jcs.write(Digests.sha256(buildings).toJson()).value(), UTF_8)
            + "},\"location\":{\"url\":\""
            + server.url("/data/buildings.csv")
            + "\"}}";
    assertThat(
            codes(
                engine.validate(order(manifestBinding, "\"statements\":" + statements("a", "b")))))
        .containsExactly("KIND_MISMATCH binding ");
  }

  @Test
  void statementsProfilesAndCorrectsAreChecked() {
    OffEngine engine = engine(check());
    String snapshot = url(server.url("/data/buildings.csv"));
    assertThat(codes(engine.validate(order(snapshot, "\"statements\":" + statements("a", "a")))))
        .singleElement()
        .satisfies(c -> assertThat(c).startsWith("DUPLICATE_LOCAL_ID order /statements/1"));
    assertThat(
            codes(
                engine.validate(
                    order(
                        snapshot,
                        "\"profile\":"
                            + new String(
                                Jcs.write(AssessFixture.profileRef().toJson()).value(), UTF_8)))))
        .singleElement()
        .satisfies(c -> assertThat(c).startsWith("ARTIFACT_NOT_FOUND"));
    assertThat(
            codes(
                engine.validate(
                    order(
                        snapshot,
                        "\"statements\":"
                            + statements("a", "b")
                            + ",\"corrects\":\"https://elsewhere.example/r/1\""))))
        .containsExactly("INVALID_CORRECTS order /corrects");
  }

  @Test
  void assessRunsInTheGivenJobDirectoryAndDeletesIt() throws IOException {
    Path job = Files.createDirectories(temp.resolve("jobs/job-1"));
    Order order =
        order(url(server.url("/data/buildings.csv")), "\"statements\":" + statements("a", "b"));
    EngineValidation<AssessmentResult> result = engine(check()).assess(order, null, job);
    assertThat(result.isValid()).as(result.violations().toString()).isTrue();
    assertThat(seen).allSatisfy(s -> assertThat(s).startsWith(job.toString()));
    assertThat(job).doesNotExist();
  }

  @Test
  void interruptingTheAssessmentInterruptsTheRunningCheck() throws Exception {
    CountDownLatch running = new CountDownLatch(1);
    AtomicInteger interrupted = new AtomicInteger();
    TestCheck blocking =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              running.countDown();
              try {
                new CountDownLatch(1).await();
              } catch (InterruptedException e) {
                interrupted.incrementAndGet();
                throw e;
              }
              return CheckResult.test(Outcome.PASSED);
            },
            SCHEMA);
    OffEngine engine = engine(blocking);
    Order order =
        order(url(server.url("/data/buildings.csv")), "\"statements\":" + statements("a", "b"));
    Path job = Files.createDirectories(temp.resolve("jobs/job-2"));
    Thread worker =
        Thread.ofVirtual()
            .start(() -> {
              try {
                engine.assess(order, null, job);
              } catch (IllegalStateException e) {
                // interrupted while executing checks
              }
            });
    assertThat(running.await(20, TimeUnit.SECONDS)).isTrue();
    worker.interrupt();
    worker.join(20_000);
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (interrupted.get() == 0 && System.nanoTime() < end) {
      Thread.sleep(10);
    }
    assertThat(interrupted.get()).isPositive();
    assertThat(job).doesNotExist();
  }

  @Test
  void anEngineWithoutSetupCannotValidate() {
    Order order =
        order(url("https://data.example.org/a.csv"), "\"statements\":" + statements("a", "b"));
    assertThatThrownBy(() -> OffEngine.create().validate(order))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> OffEngine.create().assess(order, null, temp))
        .isInstanceOf(IllegalStateException.class);
  }
}
