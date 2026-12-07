package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.openfitnessframework.off.engine.report.AssessmentResult;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.runner.ForgedRunnerTest.FakeRunner;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestManifests;
import org.slf4j.LoggerFactory;

/**
 * PROJ-19 AC-10 to AC-15, EC-7, EC-8, EC-12: the {@code DefinitionPlugin}s of plug-in JARs run in
 * the runner ({@code validate} / {@code validated}, protocol v3) when the OFE holds no plug-in
 * classes; the records equal those of local mode; the runner's answer is untrusted.
 */
@SuppressWarnings("NullAway") // records of known kinds
class PluginValidationTest {

  private static final Definition ACCEPT = TestDefinitions.test("https://example.org/pv/accept");
  private static final Definition REJECT = TestDefinitions.test("https://example.org/pv/reject");
  private static final Definition THROW = TestDefinitions.test("https://example.org/pv/throw");
  private static final Definition PLAIN = TestDefinitions.test("https://example.org/pv/plain");

  @TempDir Path temp;
  @TempDir Path volume;
  @TempDir Path privateRoot;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final List<AutoCloseable> open = new ArrayList<>();
  private AssessFixture fixture;
  private Path plugins;

  @BeforeEach
  void setUp() throws IOException {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("fixture")));
    plugins = Files.createDirectories(temp.resolve("plugins"));
    writePluginJar(plugins);
  }

  @AfterEach
  void tearDown() throws Exception {
    for (int i = open.size() - 1; i >= 0; i--) {
      open.get(i).close();
    }
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  private static void writePluginJar(Path dir) throws IOException {
    Map<String, String> sources = new LinkedHashMap<>();
    Map<String, byte[]> resources = new LinkedHashMap<>();
    List<TestManifests.Entry> entries = new ArrayList<>();
    add(sources, resources, entries, "Accept", ACCEPT, "return List.of();");
    add(
        sources,
        resources,
        entries,
        "Reject",
        REJECT,
        "return List.of(new Violation(ViolationCode.INVALID_VALUE, \"/result\", \"no\"));");
    add(
        sources,
        resources,
        entries,
        "Throw",
        THROW,
        "throw new IllegalStateException(\"secret plug-in message\");");
    add(sources, resources, entries, "Plain", PLAIN, null);
    TestJars.jar(
        dir,
        "pv.jar",
        sources,
        resources,
        sources.keySet().stream().toList(),
        TestManifests.manifest(entries));
  }

  private static void add(
      Map<String, String> sources,
      Map<String, byte[]> resources,
      List<TestManifests.Entry> entries,
      String name,
      Definition d,
      @Nullable String pluginBody) {
    String className = "org.example.pv." + name;
    String resource = "defs/" + name + ".json";
    String id = "https://example.org/checks/pv/" + name.toLowerCase(java.util.Locale.ROOT);
    sources.put(
        className, TestJars.checkSource(className, id, "1.0.0", d.ref(), resource, pluginBody, ""));
    resources.put(resource, d.bytes());
    entries.add(
        new TestManifests.Entry(
            id, "1.0.0", List.of(new TestManifests.Def(d.ref(), resource, pluginBody != null))));
  }

  private CheckRegistry registry(PluginLoading loading) {
    return CheckRegistry.load(List.of(), plugins, List.of(), Set.of(), loading).value();
  }

  private AssessmentSetup setup(CheckRegistry registry) {
    return setup(registry, Map.of());
  }

  private AssessmentSetup setup(CheckRegistry registry, Map<ConfigKey, String> extra) {
    return AssessmentSetup.load(
            fixture.config(extra),
            registry,
            KeyStore.create(),
            AssessFixture.CLOCK,
            fixture.ids(),
            temp.resolve("work"))
        .value();
  }

  /** A closed job directory on {@code parent} with the snapshot {@code in/data.csv}. */
  private static Path job(Path parent) throws IOException {
    Path job = parent.resolve(UUID.randomUUID().toString());
    JobVolume.createClosed(job);
    Path in = Files.createDirectories(job.resolve(JobVolume.IN));
    Files.writeString(in.resolve("data.csv"), "id,height\n1,10\n", StandardCharsets.UTF_8);
    return job;
  }

  private static String ref(ArtifactRef ref) {
    return new String(Jcs.write(ref.toJson()).value(), StandardCharsets.UTF_8);
  }

  private Order order(Path job, Definition... definitions) {
    StringBuilder statements = new StringBuilder();
    for (Definition d : definitions) {
      if (!statements.isEmpty()) {
        statements.append(',');
      }
      String id = d.ref().id().substring(d.ref().id().lastIndexOf('/') + 1);
      statements
          .append("{\"id\":\"")
          .append(id)
          .append("\",\"definition\":")
          .append(ref(d.ref()))
          .append(",\"parameters\":{\"layer\":\"roads\"}}");
    }
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{\"assetId\":\"https://data.example/a\","
            + "\"representationId\":\"https://data.example/a/csv\","
            + "\"snapshotId\":\"https://data.example/a/1\",\"location\":{\"path\":\""
            + job.resolve(JobVolume.IN).resolve("data.csv")
            + "\"}},\"statements\":["
            + statements
            + "]}";
    EngineValidation<Order> order =
        Order.read(json.getBytes(StandardCharsets.UTF_8), temp.resolve("work"));
    assertThat(order.violations()).isEmpty();
    return order.value();
  }

  private static final Definition[] ALL = {ACCEPT, REJECT, THROW, PLAIN};

  /** Starts the real runner with plug-in classes and an OFE without them. */
  private OffEngine remoteEngine(Duration grace) throws InterruptedException {
    CheckRegistry runnerRegistry = registry(PluginLoading.LOAD_CLASSES);
    CheckRegistry ofeRegistry = registry(PluginLoading.MANIFEST_ONLY);
    RunnerHello hello = RunnerHello.of(runnerRegistry, null);
    assertThat(RunnerHello.of(ofeRegistry, null)).isEqualTo(hello);
    AssessmentSetup setup = setup(ofeRegistry);
    RunnerServer server =
        RunnerServer.start(
            volume,
            runnerRegistry,
            new LocalChecks(
                runnerRegistry, setup.execution(), Clock.systemUTC(), ArtifactAccess.none()),
            hello,
            privateRoot,
            null);
    open.add(server);
    return remoteEngineWith(setup, hello, grace);
  }

  private OffEngine remoteEngineWith(AssessmentSetup setup, RunnerHello hello, Duration grace)
      throws InterruptedException {
    RemoteChecks remote =
        RemoteChecks.start(
            volume, hello, setup.execution(), Duration.ofSeconds(10), Clock.systemUTC(), grace);
    open.add(remote);
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    return OffEngine.create(setup, remote);
  }

  private static List<AssertionRecord> records(AssessmentResult result, AssessmentSetup setup) {
    AssessFixture.verify(result.report(), setup);
    return result.report().credential().offReport().assertions();
  }

  private List<String> lines() {
    synchronized (log) {
      return log.list.stream()
          .map(e -> e.getFormattedMessage() + " " + e.getKeyValuePairs())
          .toList();
    }
  }

  @Test
  void theRunnerJudgesThePluginRecordsAndTheRecordsEqualLocalMode() throws Exception {
    OffEngine remote = remoteEngine(Duration.ofSeconds(5));
    Path job = job(volume);
    AssessmentResult fromRunner = remote.assess(order(job, ALL), null, job).value();

    AssessmentSetup localSetup = setup(registry(PluginLoading.LOAD_CLASSES));
    Path localJob = job(Files.createDirectories(temp.resolve("local")));
    AssessmentResult local =
        OffEngine.create(localSetup).assess(order(localJob, ALL), null, localJob).value();

    List<AssertionRecord> remoteRecords =
        records(fromRunner, setup(registry(PluginLoading.MANIFEST_ONLY)));
    List<AssertionRecord> localRecords = records(local, localSetup);
    // AC-14: identical records
    assertThat(remoteRecords).isEqualTo(localRecords);
    assertThat(remoteRecords).hasSize(4);
    assertThat(remoteRecords.get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    // AC-11: a rejection replaces the record as an in-process rejection does
    assertThat(remoteRecords.get(1).result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(remoteRecords.get(1).limitations().get(0))
        .startsWith("CHECK_OUTPUT_INVALID")
        .contains("INVALID_VALUE");
    // AC-13: a throwing plug-in replaces only its record
    assertThat(remoteRecords.get(2).result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(remoteRecords.get(2).limitations().get(0))
        .startsWith("CHECK_OUTPUT_INVALID")
        .contains("DEFINITION_PLUGIN_FAILED")
        .doesNotContain("PLUGIN_FAILURE");
    // EC-12: no plug-in, generic checks only
    assertThat(remoteRecords.get(3).result().outcome()).isEqualTo(Outcome.PASSED);

    List<String> lines = lines();
    assertThat(lines).anySatisfy(l -> assertThat(l).contains("runner.validate_sent"));
    assertThat(lines)
        .anySatisfy(l ->
            assertThat(l)
                .contains("report.plugin_failed")
                .contains("https://example.org/checks/pv/throw")
                .contains("IllegalStateException"));
    assertThat(lines).noneSatisfy(l -> assertThat(l).contains("secret plug-in message"));
  }

  @Test
  void onlyRecordsOfDeclaredDefinitionPluginsAreSent() throws Exception {
    // EC-7, EC-12, AC-15: no validate without such records; validate carries only them
    OffEngine remote = remoteEngine(Duration.ofSeconds(5));
    Path job = job(volume);
    assertThat(remote.assess(order(job, PLAIN), null, job).isValid()).isTrue();
    assertThat(lines()).noneSatisfy(l -> assertThat(l).contains("runner.validate_sent"));
  }

  // ------------------------------------------------------------------------- forged runners

  private OffEngine forged(Function<RunnerMessages.Validate, String> answer, Duration grace)
      throws Exception {
    return forged(answer, grace, Map.of());
  }

  private OffEngine forged(
      Function<RunnerMessages.Validate, String> answer,
      Duration grace,
      Map<ConfigKey, String> extra)
      throws Exception {
    CheckRegistry ofeRegistry = registry(PluginLoading.MANIFEST_ONLY);
    RunnerHello hello = RunnerHello.of(ofeRegistry, null);
    FakeRunner fake =
        new FakeRunner(
            RunnerProtocol.socket(volume),
            hello,
            run -> {
              List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
              for (RunnerMessages.RunStatement s : run.statements()) {
                entries.add(
                    new RunnerMessages.ResultEntry(
                        s.id(),
                        org.openfitnessframework.off.engine.runner.internal.Responses.write(
                            org.openfitnessframework.off.engine.spi.CheckResult.test(
                                Outcome.PASSED)),
                        null,
                        1L));
              }
              return json(RunnerMessages.result(new RunnerMessages.Result(run.jobId(), entries)));
            },
            answer);
    open.add(fake);
    return remoteEngineWith(setup(ofeRegistry, extra), hello, grace);
  }

  private static String json(JsonObject message) {
    return new String(Jcs.write(message).value(), StandardCharsets.UTF_8);
  }

  private static String validated(String jobId, List<RunnerMessages.Verdict> verdicts) {
    return json(RunnerMessages.validated(new RunnerMessages.Validated(jobId, verdicts)));
  }

  private void assertRunnerFailed(OffEngine engine) throws IOException {
    Path job = job(volume);
    Order order = order(job, ACCEPT, REJECT);
    assertThatThrownBy(() -> engine.assess(order, null, job))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_FAILED));
  }

  @Test
  void aForgedRejectionReplacesOnlyTheRecordsAskedAbout() throws Exception {
    OffEngine engine =
        forged(
            v ->
                validated(
                    v.jobId(),
                    v.records().stream()
                        .map(r -> new RunnerMessages.Verdict(r.id(), List.of("OUT_OF_RANGE")))
                        .toList()),
            Duration.ofSeconds(5));
    Path job = job(volume);
    AssessmentResult result = engine.assess(order(job, ACCEPT, PLAIN), null, job).value();
    List<AssertionRecord> records = records(result, setup(registry(PluginLoading.MANIFEST_ONLY)));
    assertThat(records.get(0).limitations().get(0)).contains("OUT_OF_RANGE");
    assertThat(records.get(1).result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void anAnswerNamingARecordNotSentFailsTheJob() throws Exception {
    // AC-11
    assertRunnerFailed(
        forged(
            v -> {
              List<RunnerMessages.Verdict> verdicts = new ArrayList<>();
              v.records().forEach(r -> verdicts.add(new RunnerMessages.Verdict(r.id(), List.of())));
              verdicts.add(new RunnerMessages.Verdict("not-sent", List.of()));
              return validated(v.jobId(), verdicts);
            },
            Duration.ofSeconds(5)));
  }

  @Test
  void anAnswerMissingARecordFailsTheJob() throws Exception {
    assertRunnerFailed(
        forged(
            v ->
                validated(
                    v.jobId(),
                    List.of(new RunnerMessages.Verdict(v.records().get(0).id(), List.of()))),
            Duration.ofSeconds(5)));
  }

  @Test
  void aMalformedAnswerFailsTheJob() throws Exception {
    assertRunnerFailed(
        forged(
            v ->
                "{\"protocol\":\""
                    + RunnerProtocol.ID
                    + "\",\"type\":\"validated\",\"jobId\":\""
                    + v.jobId()
                    + "\",\"records\":[{\"id\":\""
                    + v.records().get(0).id()
                    + "\",\"verdict\":\"rejected\",\"violations\":[\"MADE_UP_CODE\"]}]}",
            Duration.ofSeconds(5)));
  }

  @Test
  void noAnswerInTimeFailsTheJob() throws Exception {
    // AC-12, EC-9: checkTimeout (default) plus the grace; the grace is shortened for the test
    long started = System.nanoTime();
    assertRunnerFailed(
        forged(v -> null, Duration.ofMillis(200), Map.of(ConfigKey.CHECK_TIMEOUT, "PT1S")));
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(30));
    assertThat(lines())
        .anySatisfy(l -> assertThat(l).contains("runner.failed").contains("plus 30 s"));
  }

  @Test
  void aRunnerThatGoesAwayDuringValidateFailsTheJob() throws Exception {
    // EC-8
    assertRunnerFailed(
        forged(
            v -> {
              throw new IllegalStateException("the runner dies");
            },
            Duration.ofSeconds(5)));
  }

  @Test
  void validateCarriesTheContextButNoEvidenceContents() throws Exception {
    // AC-10, AC-15
    List<RunnerMessages.Validate> seen = new ArrayList<>();
    OffEngine engine =
        forged(
            v -> {
              seen.add(v);
              return validated(
                  v.jobId(),
                  v.records().stream()
                      .map(r -> new RunnerMessages.Verdict(r.id(), List.of()))
                      .toList());
            },
            Duration.ofSeconds(5));
    Path job = job(volume);
    assertThat(engine.assess(order(job, ACCEPT, REJECT, PLAIN), null, job).isValid()).isTrue();
    assertThat(seen).hasSize(1);
    RunnerMessages.Validate v = seen.get(0);
    assertThat(v.records()).extracting(AssertionRecord::id).containsExactly("accept", "reject");
    assertThat(v.context().subject().assetId()).isEqualTo("https://data.example/a");
    String message = json(RunnerMessages.validate(v));
    assertThat(message)
        .doesNotContain("id,height")
        .doesNotContain("signing")
        .doesNotContain("\"d\":");
  }
}
