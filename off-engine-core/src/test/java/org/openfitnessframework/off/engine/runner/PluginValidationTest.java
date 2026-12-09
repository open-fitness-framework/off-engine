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
import java.util.stream.Stream;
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
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.openfitnessframework.off.engine.report.AssessmentResult;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.runner.ForgedRunnerTest.FakeRunner;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.runner.worker.PluginBytes;
import org.openfitnessframework.off.engine.runner.worker.VerificationWorkers;
import org.openfitnessframework.off.engine.runner.worker.WorkerChecks;
import org.openfitnessframework.off.engine.runner.worker.WorkerTesting;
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
  private static final Definition HALT = TestDefinitions.test("https://example.org/pv/halt");

  @TempDir Path temp;
  @TempDir Path volume;
  @TempDir Path privateRoot;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final List<AutoCloseable> open = new ArrayList<>();
  private AssessFixture fixture;
  private Path plugins;
  private Path markers;

  @BeforeEach
  void setUp() throws IOException {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("fixture")));
    plugins = Files.createDirectories(temp.resolve("plugins"));
    markers = Files.createDirectories(temp.resolve("markers"));
    writePluginJar(plugins, markers);
  }

  @AfterEach
  void tearDown() throws Exception {
    for (int i = open.size() - 1; i >= 0; i--) {
      open.get(i).close();
    }
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  /** A mark body that leaves {@code <what>-<pid>} in the marker directory (PROJ-20 AC-3). */
  private static String markBody(Path markers) {
    return "try { java.nio.file.Files.writeString(java.nio.file.Path.of(\""
        + markers.toAbsolutePath()
        + "\").resolve(what + \"-\" + ProcessHandle.current().pid()), what); }"
        + " catch (Exception e) { }";
  }

  private static void writePluginJar(Path dir, Path markers) throws IOException {
    Map<String, String> sources = new LinkedHashMap<>();
    Map<String, byte[]> resources = new LinkedHashMap<>();
    List<TestManifests.Entry> entries = new ArrayList<>();
    String mark = markBody(markers);
    add(sources, resources, entries, "Accept", ACCEPT, "return List.of();", mark);
    add(
        sources,
        resources,
        entries,
        "Reject",
        REJECT,
        "return List.of(new Violation(ViolationCode.INVALID_VALUE, \"/result\", \"no\"));",
        mark);
    add(
        sources,
        resources,
        entries,
        "Throw",
        THROW,
        "throw new IllegalStateException(\"secret plug-in message\");",
        mark);
    add(sources, resources, entries, "Plain", PLAIN, null, mark);
    TestJars.jar(
        dir,
        "pv.jar",
        sources,
        resources,
        sources.keySet().stream().toList(),
        TestManifests.manifest(entries));
    // PROJ-20 AC-11: a plug-in whose DefinitionPlugin ends its process (only ever run in a worker)
    Map<String, String> haltSources = new LinkedHashMap<>();
    Map<String, byte[]> haltResources = new LinkedHashMap<>();
    List<TestManifests.Entry> haltEntries = new ArrayList<>();
    add(
        haltSources,
        haltResources,
        haltEntries,
        "Halt",
        HALT,
        "Runtime.getRuntime().halt(9); return List.of();",
        mark);
    TestJars.jar(
        dir,
        "halt.jar",
        haltSources,
        haltResources,
        haltSources.keySet().stream().toList(),
        TestManifests.manifest(haltEntries));
  }

  private static void add(
      Map<String, String> sources,
      Map<String, byte[]> resources,
      List<TestManifests.Entry> entries,
      String name,
      Definition d,
      @Nullable String pluginBody,
      String markBody) {
    String className = "org.example.pv." + name;
    String resource = "defs/" + name + ".json";
    String id = "https://example.org/checks/pv/" + name.toLowerCase(java.util.Locale.ROOT);
    sources.put(
        className,
        TestJars.checkSource(className, id, "1.0.0", d.ref(), resource, pluginBody, markBody));
    resources.put(resource, d.bytes());
    entries.add(
        new TestManifests.Entry(
            id, "1.0.0", List.of(new TestManifests.Def(d.ref(), resource, pluginBody != null))));
  }

  private CheckRegistry registry(PluginLoading loading) {
    return registry(plugins, loading);
  }

  private static CheckRegistry registry(Path dir, PluginLoading loading) {
    return CheckRegistry.load(List.of(), dir, List.of(), Set.of(), loading).value();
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
        RemoteChecks.start(volume, hello, Duration.ofSeconds(10), Clock.systemUTC(), grace);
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
    AssessmentSetup setup = setup(ofeRegistry, extra);
    FakeRunner fake =
        new FakeRunner(
            RunnerProtocol.socket(volume),
            hello.withSettings(setup.execution()),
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
    return remoteEngineWith(setup, hello, grace);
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

  // ------------------------------------------------------------------------ workers (PROJ-20)

  /**
   * The real runner with check workers, its registry from manifests only, as {@code ofe runner}.
   */
  private OffEngine workerEngine(CheckRegistry runnerRegistry, AssessmentSetup setup)
      throws Exception {
    PluginBytes jars = PluginBytes.capture(runnerRegistry).value();
    return workerEngine(runnerRegistry, jars, setup);
  }

  private OffEngine workerEngine(
      CheckRegistry runnerRegistry, PluginBytes jars, AssessmentSetup setup) throws Exception {
    RunnerHello hello = RunnerHello.of(runnerRegistry, null);
    WorkerChecks checks =
        new WorkerChecks(
            runnerRegistry,
            jars,
            WorkerTesting.settings(),
            setup.execution(),
            Clock.systemUTC(),
            ArtifactDirectories.none(),
            Files.createDirectories(temp.resolve("workers")),
            () -> {});
    open.add(checks);
    open.add(RunnerServer.start(volume, runnerRegistry, checks, hello, privateRoot, null));
    return remoteEngineWith(setup, hello, Duration.ofSeconds(5));
  }

  private List<String> marks() throws IOException {
    try (Stream<Path> files = Files.list(markers)) {
      return files.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  private void assertNoMarkFromThisProcess() throws IOException {
    String me = "-" + ProcessHandle.current().pid();
    assertThat(marks()).isNotEmpty().allSatisfy(m -> assertThat(m).doesNotEndWith(me));
  }

  @Test
  void workersRunThePluginsAndTheRecordsEqualLocalMode() throws Exception {
    // PROJ-20 AC-1, AC-3, AC-5, AC-11
    AssessmentSetup setup = setup(registry(PluginLoading.MANIFEST_ONLY));
    OffEngine engine = workerEngine(registry(PluginLoading.MANIFEST_ONLY), setup);
    Path job = job(volume);
    List<AssertionRecord> records =
        records(
            engine.assess(order(job, REJECT, ACCEPT, THROW, PLAIN, HALT), null, job).value(),
            setup);

    // AC-3: plug-in code ran in worker processes only, including the DefinitionPlugins
    assertNoMarkFromThisProcess();
    assertThat(marks())
        .anySatisfy(m -> assertThat(m).startsWith("static-"))
        .anySatisfy(m -> assertThat(m).startsWith("checkRecord-"));
    // AC-11: the worker that died while judging fails only its own records
    assertThat(records.get(4).result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(records.get(4).limitations().get(0))
        .startsWith("CHECK_OUTPUT_INVALID")
        .contains("DEFINITION_PLUGIN_FAILED");
    assertThat(lines()).anySatisfy(l -> assertThat(l).startsWith("runner.worker_failed"));

    // AC-5: the other records equal local mode
    AssessmentSetup localSetup = setup(registry(PluginLoading.LOAD_CLASSES));
    Path localJob = job(Files.createDirectories(temp.resolve("local")));
    AssessmentResult local =
        OffEngine.create(localSetup)
            .assess(order(localJob, REJECT, ACCEPT, THROW, PLAIN), null, localJob)
            .value();
    assertThat(records.subList(0, 4)).isEqualTo(records(local, localSetup));
  }

  @Test
  void aJarReplacedOnDiskAfterStartupDoesNotChangeWhatWorkersRun() throws Exception {
    // PROJ-20 AC-4: the workers get the bytes the runner registered
    CheckRegistry runnerRegistry = registry(PluginLoading.MANIFEST_ONLY);
    PluginBytes jars = PluginBytes.capture(runnerRegistry).value();
    AssessmentSetup setup = setup(registry(PluginLoading.MANIFEST_ONLY));
    Files.write(plugins.resolve("pv.jar"), "not a JAR any more".getBytes(StandardCharsets.UTF_8));
    OffEngine engine = workerEngine(runnerRegistry, jars, setup);
    Path job = job(volume);
    List<AssertionRecord> records =
        records(engine.assess(order(job, ACCEPT, REJECT), null, job).value(), setup);
    assertThat(records.get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(records.get(1).limitations().get(0)).contains("INVALID_VALUE");
  }

  @Test
  void verificationWorkersCheckEveryJarOutsideTheRunner() throws Exception {
    // PROJ-20 AC-3, AC-15: one short-lived worker per JAR; the runner itself runs no plug-in code
    CheckRegistry runnerRegistry = registry(PluginLoading.MANIFEST_ONLY);
    List<Problem> problems =
        VerificationWorkers.verify(
            runnerRegistry,
            PluginBytes.capture(runnerRegistry).value(),
            WorkerTesting.settings(),
            Files.createDirectories(temp.resolve("verify")));
    assertThat(problems).isEmpty();
    assertNoMarkFromThisProcess();
    assertThat(marks())
        .anySatisfy(m -> assertThat(m).startsWith("static-"))
        .anySatisfy(m -> assertThat(m).startsWith("constructor-"));
    assertThat(lines())
        .anySatisfy(
            l -> assertThat(l).startsWith("runner.plugins_verified").contains("jars=\"2\""));
  }

  /** A JAR with the check Accept; its manifest says {@code version}, its mark body is given. */
  private static CheckRegistry badJar(Path dir, String version, String markBody)
      throws IOException {
    Map<String, String> sources = new LinkedHashMap<>();
    Map<String, byte[]> resources = new LinkedHashMap<>();
    List<TestManifests.Entry> entries = new ArrayList<>();
    add(sources, resources, entries, "Accept", ACCEPT, null, markBody);
    List<TestManifests.Entry> manifest =
        entries.stream()
            .map(e -> new TestManifests.Entry(e.id(), version, e.definitions()))
            .toList();
    TestJars.jar(
        dir,
        "bad.jar",
        sources,
        resources,
        sources.keySet().stream().toList(),
        TestManifests.manifest(manifest));
    return registry(dir, PluginLoading.MANIFEST_ONLY);
  }

  private static List<Problem> verify(CheckRegistry registry, Path root) throws IOException {
    return VerificationWorkers.verify(
        registry,
        PluginBytes.capture(registry).value(),
        WorkerTesting.settings(),
        Files.createDirectories(root));
  }

  @Test
  void aJarWhoseClassesDoNotMatchItsManifestFailsVerification() throws Exception {
    // PROJ-20 AC-3: the same outcome and code as the in-process check of PROJ-19
    CheckRegistry registry = badJar(temp.resolve("mismatch"), "9.9.9", "");
    assertThat(verify(registry, temp.resolve("verify")))
        .extracting(Problem::code)
        .contains(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    Checked<CheckRegistry> inProcess =
        CheckRegistry.load(
            List.of(), temp.resolve("mismatch"), List.of(), Set.of(), PluginLoading.LOAD_CLASSES);
    assertThat(inProcess.problems())
        .extracting(Problem::code)
        .contains(OfeCode.PLUGIN_MANIFEST_MISMATCH);
  }

  @Test
  void aStaticInitialiserThatThrowsFailsVerificationAndItsStatements() throws Exception {
    // PROJ-20 EC-3, AC-10
    String throwing = "if (what.equals(\"static\")) { throw new IllegalStateException(\"boom\"); }";
    CheckRegistry registry = badJar(temp.resolve("throwing"), "1.0.0", throwing);
    assertThat(verify(registry, temp.resolve("verify"))).isNotEmpty();

    AssessmentSetup setup = setup(badJar(temp.resolve("throwing-ofe"), "1.0.0", throwing));
    OffEngine engine = workerEngine(registry, setup);
    Path job = job(volume);
    List<AssertionRecord> records =
        records(engine.assess(order(job, ACCEPT), null, job).value(), setup);
    assertThat(records.get(0).result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(records.get(0).limitations().get(0)).startsWith("CHECK_FAILED");
  }
}
