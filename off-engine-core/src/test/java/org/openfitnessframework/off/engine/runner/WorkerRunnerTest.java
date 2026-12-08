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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.runner.worker.PluginBytes;
import org.openfitnessframework.off.engine.runner.worker.WorkerChecks;
import org.openfitnessframework.off.engine.runner.worker.WorkerSettings;
import org.openfitnessframework.off.engine.runner.worker.WorkerTestChecks;
import org.openfitnessframework.off.engine.runner.worker.WorkerTesting;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.slf4j.LoggerFactory;

/**
 * PROJ-20 with real worker processes: the OFE, the runner over the real socket and the job's
 * workers; built-in test checks only (plug-in JARs: {@code PluginWorkerTest}).
 */
@SuppressWarnings("NullAway") // records of known kinds
class WorkerRunnerTest {

  private static final ExecutionSettings SETTINGS = new ExecutionSettings(4, Duration.ofSeconds(5));

  @TempDir Path volume;
  @TempDir Path privateRoot;
  @TempDir Path workers;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final AtomicInteger wipes = new AtomicInteger();
  private RunnerFixture fixture;
  private WorkerChecks checks;
  private RemoteChecks remote;

  @BeforeEach
  void setUp() throws InterruptedException {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
    start(SETTINGS);
  }

  private void start(ExecutionSettings settings) throws InterruptedException {
    start(settings, WorkerTesting.settings());
  }

  private void start(
      ExecutionSettings settings, WorkerSettings workerSettings, ExternalCheck... external)
      throws InterruptedException {
    List<Check> all =
        new java.util.ArrayList<>(
            List.of(
                new WorkerTestChecks.Pass(),
                new WorkerTestChecks.Exit(),
                new WorkerTestChecks.Hang(),
                new WorkerTestChecks.Counter(),
                new WorkerTestChecks.Spawn(),
                new WorkerTestChecks.Noisy(),
                new WorkerTestChecks.Tamper()));
    fixture =
        new RunnerFixture(
            volume, privateRoot, settings, List.of(external), all.toArray(new Check[0]));
    checks =
        new WorkerChecks(
            fixture.registry,
            PluginBytes.none(),
            workerSettings,
            settings,
            Clock.systemUTC(),
            ArtifactDirectories.none(),
            workers,
            () -> {
              wipes.incrementAndGet();
              // the real wipe of the runner's state directory (here: the private root)
              RunnerHost.wipe(privateRoot, java.util.Set.of());
            });
    RunnerServer server =
        RunnerServer.start(volume, fixture.registry, checks, fixture.hello, privateRoot, null);
    remote = fixture.remote();
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    assertThat(server).isNotNull();
  }

  @AfterEach
  void tearDown() {
    fixture.close();
    checks.close();
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  private List<String> lines() {
    synchronized (log) {
      return log.list.stream()
          .map(e -> e.getFormattedMessage() + " " + e.getKeyValuePairs())
          .toList();
    }
  }

  private List<StatementResult> run(CheckStatement... statements) throws IOException {
    return fixture.run(remote, fixture.job(), statements);
  }

  private static long pidOf(StatementResult result) throws IOException {
    return Long.parseLong(
        Files.readString(result.evidence().get(0).file(), StandardCharsets.UTF_8).strip());
  }

  @Test
  void javaChecksRunInAFreshWorkerPerJobAndTheRecordsEqualLocalMode() throws Exception {
    // AC-1, AC-2, AC-5, AC-6, AC-16
    List<StatementResult> first =
        run(
            RunnerFixture.statement("a", WorkerTestChecks.PASS),
            RunnerFixture.statement("b", WorkerTestChecks.COUNTER));
    List<StatementResult> second =
        run(
            RunnerFixture.statement("a", WorkerTestChecks.PASS),
            RunnerFixture.statement("b", WorkerTestChecks.COUNTER));

    long me = ProcessHandle.current().pid();
    long firstWorker = pidOf(first.get(0));
    long secondWorker = pidOf(second.get(0));
    assertThat(firstWorker).isNotEqualTo(me).isNotEqualTo(secondWorker);
    assertThat(ProcessHandle.of(firstWorker).map(ProcessHandle::isAlive))
        .isIn(Optional.empty(), Optional.of(false));
    assertThat(first.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    // AC-6: static fields are fresh in every job
    assertThat(first.get(1).record().limitations()).containsExactly("count=1");
    assertThat(second.get(1).record().limitations()).containsExactly("count=1");
    // AC-2: the workers are gone and their directories deleted after each job
    assertThat(checks.workerPids()).isEmpty();
    assertThat(workers).isEmptyDirectory();
    assertThat(wipes.get()).isGreaterThanOrEqualTo(2);

    // AC-5: the same records as in local mode
    Path local = Files.createDirectories(privateRoot.resolve("local"));
    List<StatementResult> locally =
        fixture.runLocally(
            fixture.localJob(local), RunnerFixture.statement("b", WorkerTestChecks.COUNTER));
    assertThat(locally.get(0).record().result()).isEqualTo(first.get(1).record().result());

    // AC-16: the start is logged in the runner and again in the OFE from the result
    assertThat(lines())
        .filteredOn(l -> l.startsWith("runner.worker_started"))
        .hasSizeGreaterThanOrEqualTo(4)
        .allSatisfy(l -> assertThat(l).contains("source=\"built-in\"").contains("durationMs="));
  }

  @Test
  void aWorkerThatDiesFailsOnlyItsOpenStatements() throws Exception {
    // AC-10: System.exit in the built-in worker; the statement that reported keeps its result
    List<StatementResult> results =
        run(
            RunnerFixture.statement("a", WorkerTestChecks.PASS),
            RunnerFixture.statement("b", WorkerTestChecks.EXIT));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(results.get(1).record().limitations().get(0)).startsWith("CHECK_FAILED");
    assertThat(lines()).anySatisfy(l -> assertThat(l).startsWith("runner.worker_failed"));

    // the runner keeps running
    List<StatementResult> next = run(RunnerFixture.statement("a", WorkerTestChecks.PASS));
    assertThat(next.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void aTimeoutLeavesTheWorkerRunningTheOtherStatements() throws Exception {
    fixture.close();
    checks.close();
    start(new ExecutionSettings(1, Duration.ofSeconds(1)));
    // AC-13: one statement at a time; the second runs in the same worker after the timeout
    List<StatementResult> results =
        run(
            RunnerFixture.statement("a", WorkerTestChecks.HANG),
            RunnerFixture.statement("b", WorkerTestChecks.PASS));
    assertThat(results.get(0).record().limitations().get(0)).startsWith("CHECK_TIMEOUT");
    assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void childProcessesOfAWorkerAreGoneBeforeTheNextJob() throws Exception {
    // EC-5
    List<StatementResult> results = run(RunnerFixture.statement("a", WorkerTestChecks.SPAWN));
    long child = pidOf(results.get(0));
    run(RunnerFixture.statement("a", WorkerTestChecks.PASS));
    RunnerFixture.await(
        () -> ProcessHandle.of(child).map(p -> !p.isAlive()).orElse(true), Duration.ofSeconds(10));
  }

  @Test
  void stderrIsLoggedEscapedAndAtMost64KiB() throws Exception {
    // AC-14, EC-4
    List<StatementResult> results = run(RunnerFixture.statement("a", WorkerTestChecks.NOISY));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    RunnerFixture.await(
        () -> lines().stream().anyMatch(l -> l.startsWith("runner.worker_stderr")),
        Duration.ofSeconds(10));
    String line =
        lines().stream()
            .filter(l -> l.startsWith("runner.worker_stderr"))
            .findFirst()
            .orElseThrow();
    assertThat(line)
        .contains("source=\"built-in\"")
        .contains("loggedBytes=\"65536\"")
        .contains("noisy\\nforged.line")
        .doesNotContain("\n")
        .doesNotContain("\u001b");
  }

  @Test
  void evidenceChangedAfterItsCheckReportedIsInvalid() throws Exception {
    // AC-20: the runner sealed the file; another statement rewrote it afterwards
    List<StatementResult> results =
        run(
            RunnerFixture.statement("a", WorkerTestChecks.PASS),
            RunnerFixture.statement("b", WorkerTestChecks.TAMPER));
    assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(results.get(0).record().limitations().get(0))
        .startsWith("CHECK_OUTPUT_INVALID")
        .contains("DIGEST_MISMATCH");
  }

  private void assertRunnerFailed() {
    assertThatThrownBy(() ->
            fixture.run(remote, fixture.job(), RunnerFixture.statement("a", WorkerTestChecks.PASS)))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_FAILED));
  }

  @Test
  void aWorkerThatIsNotReadyInTimeFailsTheJob() throws Exception {
    // AC-12: not connected and loaded within the ready limit
    fixture.close();
    checks.close();
    start(SETTINGS, WorkerTesting.settings().withReadyLimit(Duration.ofMillis(1)));
    assertRunnerFailed();
    assertThat(lines()).anySatisfy(l -> assertThat(l).startsWith("runner.worker_not_ready"));
    assertThat(checks.workerPids()).isEmpty();
  }

  @Test
  void aWorkerThatCannotBeStartedFailsTheJob() throws Exception {
    // AC-12: the JVM does not start
    fixture.close();
    checks.close();
    WorkerSettings broken = WorkerTesting.settings();
    start(
        SETTINGS,
        new WorkerSettings(
            workers.resolve("no-java"),
            broken.classPath(),
            broken.maxHeapBytes(),
            broken.readyLimit(),
            broken.jvmOptions(),
            broken.mainClass()));
    assertRunnerFailed();
  }

  @Test
  void aWorkerWhoseJvmExitsAtOnceFailsTheJob() throws Exception {
    // AC-12: the JVM starts but exits before it is ready (an unknown main class)
    fixture.close();
    checks.close();
    start(SETTINGS, WorkerTesting.settings().withLauncher(List.of(), "org.example.Missing"));
    assertRunnerFailed();
    assertThat(lines()).anySatisfy(l -> assertThat(l).startsWith("runner.worker_not_ready"));
  }

  @Test
  void anExternalCheckOfAJobWithWorkersRunsAndItsEvidenceIsSealed(@TempDir Path dir)
      throws Exception {
    // EC-1 / AC-20: external checks run in the runner as before, next to the job's workers; the
    // wipe between jobs never removes the running job's private directory
    Definition ext = TestDefinitions.test("https://example.org/w/external");
    ExternalTestChecks.python(
        dir,
        "ext",
        "https://example.org/checks/w-ext",
        List.of(ext),
        """
        with open(os.path.join(req['outputDir'], 'ext.txt'), 'w') as f:
            f.write('external')
        respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},
                 'evidence': [{'path': 'ext.txt', 'mediaType': 'text/plain', 'role': 'log'}]})
        """);
    fixture.close();
    checks.close();
    start(
        SETTINGS,
        WorkerTesting.settings(),
        ExternalTestChecks.load(dir, LaunchSettings.defaults()));
    for (int i = 0; i < 2; i++) {
      List<StatementResult> results =
          run(
              RunnerFixture.statement("a", WorkerTestChecks.PASS),
              RunnerFixture.statement("b", ext));
      assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
      assertThat(results.get(1).record().result().outcome())
          .as("%s", results.get(1).record())
          .isEqualTo(Outcome.PASSED);
      assertThat(results.get(1).evidence())
          .singleElement()
          .satisfies(e -> assertThat(e.sealedSha256()).isNotNull());
    }
  }
}
