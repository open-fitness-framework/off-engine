package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.engine.runner.RunnerFixture.statement;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.OutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.slf4j.LoggerFactory;

/**
 * Runner protocol v5 (PROJ-27 AC-1 to AC-10): the job deadline and the OFE's waits come from the
 * runner's {@code checkParallelism} and {@code checkTimeout}, never from the OFE's own settings.
 */
@SuppressWarnings("NullAway") // records of known kinds
class RunnerDeadlineTest {

  /** The check timeout T of the timing tests: a few seconds, so that they are not flaky. */
  private static final Duration T = Duration.ofSeconds(3);

  /** About 0.7 T. */
  private static final long SLEEP_MS = T.toMillis() * 7 / 10;

  private static final Definition SLEEPY = TestDefinitions.test("https://example.org/def/sleepy");
  private static final Definition QUICK = TestDefinitions.test("https://example.org/def/quick");
  private static final Definition EXTERNAL =
      TestDefinitions.test("https://example.org/def/sleepy-external");
  private static final String V4 = "https://open-fitness-framework.org/ofe/runner-protocol/v4";

  @TempDir Path volume;
  @TempDir Path privateRoot;
  @TempDir Path checks;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final List<AutoCloseable> open = new ArrayList<>();

  @BeforeEach
  void setUp() {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
  }

  @AfterEach
  void tearDown() throws Exception {
    for (int i = open.size() - 1; i >= 0; i--) {
      open.get(i).close();
    }
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  // ------------------------------------------------------------------------------------ helpers

  private static CheckResult sleepy(org.openfitnessframework.off.engine.spi.CheckContext c)
      throws InterruptedException {
    Thread.sleep(SLEEP_MS);
    return CheckResult.test(Outcome.PASSED);
  }

  private RunnerFixture fixture(ExecutionSettings runner, List<ExternalCheck> external) {
    RunnerFixture fixture =
        new RunnerFixture(
            volume,
            privateRoot,
            runner,
            external,
            new TestCheck("urn:test:sleepy", "1", RunnerDeadlineTest::sleepy, SLEEPY),
            new TestCheck("urn:test:quick", "1", c -> CheckResult.test(Outcome.PASSED), QUICK));
    open.add(fixture);
    return fixture;
  }

  private ExternalCheck sleepyExternal() throws IOException {
    ExternalTestChecks.python(
        checks,
        "sleepy",
        "https://example.org/checks/sleepy",
        List.of(EXTERNAL),
        "time.sleep("
            + (SLEEP_MS / 1000.0)
            + ")\n"
            + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'}})");
    return ExternalTestChecks.load(checks, LaunchSettings.defaults());
  }

  private static RemoteChecks ready(RunnerFixture fixture) throws InterruptedException {
    RemoteChecks remote = fixture.remote();
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    return remote;
  }

  private static CheckStatement[] four(Definition definition) {
    return new CheckStatement[] {
      statement("s1", definition),
      statement("s2", definition),
      statement("s3", definition),
      statement("s4", definition)
    };
  }

  private static List<AssertionRecord> records(List<StatementResult> results) {
    return results.stream().map(StatementResult::record).toList();
  }

  private static void assertAllPassed(List<StatementResult> results) {
    assertThat(results)
        .allSatisfy(r -> {
          assertThat(r.record().result().outcome()).isEqualTo(Outcome.PASSED);
          assertThat(r.record().limitations()).noneMatch(l -> l.startsWith("CHECK_TIMEOUT"));
        });
  }

  private List<String> lines() {
    synchronized (log) {
      return log.list.stream()
          .map(e -> e.getFormattedMessage() + " " + e.getKeyValuePairs())
          .toList();
    }
  }

  private boolean logged(String... parts) {
    return lines().stream().anyMatch(l -> List.of(parts).stream().allMatch(l::contains));
  }

  /** The records of a run in which both processes have {@code checkParallelism} 1. */
  private List<AssertionRecord> sequentialRecords(
      List<ExternalCheck> external, CheckStatement... statements) throws Exception {
    try (RunnerFixture sequential = fixture(new ExecutionSettings(1, T), external)) {
      RunnerServer server = sequential.server();
      RemoteChecks remote = ready(sequential);
      List<StatementResult> results =
          sequential.run(remote, new ExecutionSettings(1, T), sequential.job(), statements);
      assertAllPassed(results);
      remote.close();
      server.close();
      return records(results);
    }
  }

  // -------------------------------------------------------------------- AC-6, AC-7, AC-8, AC-10

  @Test
  void theExampleOf97GivesNoTimeoutAndTheRecordsOfASequentialRun() throws Exception {
    // AC-6: the ofe process allows 4 at once, the runner 2, same T, four statements of 0.7 T
    RunnerFixture fixture = fixture(new ExecutionSettings(2, T), List.of());
    RunnerServer server = fixture.server();
    RemoteChecks remote = ready(fixture);
    List<StatementResult> results =
        fixture.run(remote, new ExecutionSettings(4, T), fixture.job(), four(SLEEPY));
    assertAllPassed(results);
    remote.close();
    server.close();
    assertThat(records(results)).isEqualTo(sequentialRecords(List.of(), four(SLEEPY)));
  }

  @Test
  void theExampleOf97HoldsForExternalChecks() throws Exception {
    // AC-6 and EC-5: a job of external checks only, no worker
    ExternalCheck external = sleepyExternal();
    RunnerFixture fixture = fixture(new ExecutionSettings(2, T), List.of(external));
    RunnerServer server = fixture.server();
    RemoteChecks remote = ready(fixture);
    List<StatementResult> results =
        fixture.run(remote, new ExecutionSettings(4, T), fixture.job(), four(EXTERNAL));
    assertAllPassed(results);
    remote.close();
    server.close();
    assertThat(records(results)).isEqualTo(sequentialRecords(List.of(external), four(EXTERNAL)));
  }

  @Test
  void aShorterTimeoutOfTheOfeProcessCutsNothingShort() throws Exception {
    // AC-7 and AC-10: the ofe process's T/2 has no effect on a remote job
    RunnerFixture fixture = fixture(new ExecutionSettings(1, T), List.of());
    fixture.server();
    RemoteChecks remote = ready(fixture);
    List<StatementResult> results =
        fixture.run(
            remote,
            new ExecutionSettings(1, T.dividedBy(2)),
            fixture.job(),
            statement("s1", SLEEPY));
    assertAllPassed(results);
  }

  @Test
  void aStatementLongerThanTheRunnersTimeoutIsCheckTimeoutAndTheJobGoesOn() throws Exception {
    // AC-8: the runner's checkTimeout (here 1 s) is shorter than the statement (0.7 T)
    RunnerFixture fixture = fixture(new ExecutionSettings(1, Duration.ofSeconds(1)), List.of());
    fixture.server();
    RemoteChecks remote = ready(fixture);
    List<StatementResult> results =
        fixture.run(
            remote,
            new ExecutionSettings(8, Duration.ofMinutes(10)),
            fixture.job(),
            statement("slow", SLEEPY),
            statement("fast", QUICK));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(results.get(0).record().limitations()).anyMatch(l -> l.startsWith("CHECK_TIMEOUT"));
    assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.PASSED);
    // the OFE logs the timeout that applied: the runner's, not its own 10 minutes
    assertThat(logged("check.timeout", "timeoutSeconds=\"1\"")).as("%s", lines()).isTrue();
  }

  // -------------------------------------------------------------------- AC-4, AC-9, EC-2, EC-3

  /** The result of a fake runner: no result for any statement. */
  private static String noResults(RunnerMessages.Run run) {
    List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
    for (RunnerMessages.RunStatement s : run.statements()) {
      entries.add(new RunnerMessages.ResultEntry(s.id(), null, RunnerProtocol.NO_RESULT, 0L, null));
    }
    return line(RunnerMessages.result(new RunnerMessages.Result(run.jobId(), entries, List.of())));
  }

  private static String line(JsonObject message) {
    return new String(Jcs.write(message).value(), StandardCharsets.UTF_8);
  }

  @Test
  void theDeadlineFollowsTheRunnersHelloAndANewHelloAfterAReconnect() throws Exception {
    RunnerFixture fixture = fixture(new ExecutionSettings(1, T), List.of());
    ExecutionSettings first = new ExecutionSettings(2, Duration.ofSeconds(40));
    ForgedRunnerTest.FakeRunner runner =
        new ForgedRunnerTest.FakeRunner(
            RunnerProtocol.socket(volume),
            fixture.hello.withSettings(first),
            RunnerDeadlineTest::noResults);
    open.add(runner);
    RemoteChecks remote = ready(fixture);
    ExecutionSettings ofe = new ExecutionSettings(64, Duration.ofSeconds(1));
    // AC-4: five statements, runner parallelism 2 → three rounds of the runner's 40 s
    Instant before = Instant.now();
    fixture.run(
        remote,
        ofe,
        fixture.job(),
        four(QUICK)[0],
        four(QUICK)[1],
        four(QUICK)[2],
        four(QUICK)[3],
        statement("s5", QUICK));
    Instant after = Instant.now();
    assertThat(runner.runs.get(0).deadline())
        .isBetween(before.plusSeconds(120), after.plusSeconds(120));
    // EC-2: fewer statements than the runner's parallelism → one round
    before = Instant.now();
    fixture.run(remote, ofe, fixture.job(), statement("s1", QUICK));
    after = Instant.now();
    assertThat(runner.runs.get(1).deadline())
        .isBetween(before.plusSeconds(40), after.plusSeconds(40));
    assertThat(logged("runner.connected", "parallelism=\"2\"", "timeoutSeconds=\"40\""))
        .as("%s", lines())
        .isTrue();

    // AC-9 / EC-3: the runner restarts with other values; the next job uses them
    runner.close();
    open.remove(runner);
    RunnerFixture.await(() -> !remote.isReady(), Duration.ofSeconds(30));
    ExecutionSettings second = new ExecutionSettings(4, Duration.ofSeconds(7));
    ForgedRunnerTest.FakeRunner restarted =
        new ForgedRunnerTest.FakeRunner(
            RunnerProtocol.socket(volume),
            fixture.hello.withSettings(second),
            RunnerDeadlineTest::noResults);
    open.add(restarted);
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(30));
    before = Instant.now();
    fixture.run(
        remote,
        ofe,
        fixture.job(),
        statement("s1", QUICK),
        statement("s2", QUICK),
        statement("s3", QUICK),
        statement("s4", QUICK),
        statement("s5", QUICK));
    after = Instant.now();
    assertThat(restarted.runs.get(0).deadline())
        .isBetween(before.plusSeconds(14), after.plusSeconds(14));
    assertThat(logged("runner.connected", "parallelism=\"4\"", "timeoutSeconds=\"7\""))
        .as("%s", lines())
        .isTrue();
  }

  @Test
  void aDeadlineBeyondAHundredYearsIsCapped() {
    Instant now = Instant.parse("2026-12-09T00:00:00Z");
    ExecutionSettings huge = new ExecutionSettings(1, Duration.ofSeconds(Long.MAX_VALUE));
    assertThat(RemoteChecks.deadline(now, huge, 3)).isEqualTo(now.plus(RemoteChecks.MAX_WAIT));
    assertThat(RemoteChecks.capped(huge.timeout())).isEqualTo(RemoteChecks.MAX_WAIT);
    assertThat(RemoteChecks.capped(T)).isEqualTo(T);
    ExecutionSettings normal = new ExecutionSettings(3, Duration.ofMinutes(10));
    assertThat(RemoteChecks.deadline(now, normal, 0)).isEqualTo(now.plus(Duration.ofMinutes(10)));
    assertThat(RemoteChecks.deadline(now, normal, 3)).isEqualTo(now.plus(Duration.ofMinutes(10)));
    assertThat(RemoteChecks.deadline(now, normal, 4)).isEqualTo(now.plus(Duration.ofMinutes(20)));
  }

  // ------------------------------------------------------------------------------- AC-2, AC-3

  /** A runner that answers the OFE's hello with a fixed line and then stays silent. */
  private static final class RawRunner implements AutoCloseable {

    private final ServerSocketChannel server;
    private final Thread thread;

    RawRunner(Path socket, String hello) throws IOException {
      Files.createDirectories(socket.getParent());
      Files.deleteIfExists(socket);
      server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
      server.bind(UnixDomainSocketAddress.of(socket));
      thread =
          Thread.ofVirtual()
              .start(() -> {
                while (true) {
                  try {
                    SocketChannel connection = server.accept();
                    Thread.ofVirtual().start(() -> serve(new MessageChannel(connection), hello));
                  } catch (IOException e) {
                    return;
                  }
                }
              });
    }

    private static void serve(MessageChannel channel, String hello) {
      try (channel) {
        OutputStream out = Channels.newOutputStream(channel.channel());
        while (true) {
          JsonObject message = channel.read();
          if (RunnerMessages.type(message).equals(RunnerProtocol.HELLO)) {
            out.write((hello + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
          }
        }
      } catch (IOException e) {
        // closed
      }
    }

    @Override
    public void close() throws IOException {
      server.close();
      try {
        thread.join(5000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private static String helloLine(String protocol, @Nullable String settingsMembers) {
    return "{\"protocol\":\""
        + protocol
        + "\",\"type\":\"hello\",\"registryDigest\":\"%s\",\"checkConfigurationDigest\":\"none\""
        + (settingsMembers == null ? "" : settingsMembers)
        + "}";
  }

  @Test
  void aV4RunnerIsAMismatch() throws Exception {
    RunnerFixture fixture = fixture(new ExecutionSettings(1, T), List.of());
    open.add(
        new RawRunner(
            RunnerProtocol.socket(volume),
            helloLine(V4, null).formatted(fixture.hello.registryDigest())));
    RemoteChecks remote = fixture.remote();
    RunnerFixture.await(
        () -> logged("runner.mismatch", "peer=\"runner\"", "protocolMatches=\"false\""),
        Duration.ofSeconds(10));
    assertThat(remote.isReady()).isFalse();
    assertThat(remote.probe(Duration.ofMillis(200))).isEqualTo(RemoteChecks.Probe.HELLO_MISMATCH);
    assertThat(logged("runner.protocol_error")).isFalse();
  }

  @Test
  void aV5RunnerHelloWithAMissingOrBadValueIsAProtocolErrorNamingTheMember() throws Exception {
    RunnerFixture fixture = fixture(new ExecutionSettings(1, T), List.of());
    String[][] cases = {
      {",\"checkTimeout\":\"PT10M\"", "checkParallelism"},
      {",\"checkParallelism\":2", "checkTimeout"},
      {",\"checkParallelism\":0,\"checkTimeout\":\"PT10M\"", "checkParallelism"},
      {",\"checkParallelism\":2,\"checkTimeout\":\"PT0S\"", "checkTimeout"},
      {",\"checkParallelism\":2,\"checkTimeout\":\"-PT1M\"", "checkTimeout"}
    };
    for (String[] c : cases) {
      synchronized (log) {
        log.list.clear();
      }
      RawRunner runner =
          new RawRunner(
              RunnerProtocol.socket(volume),
              helloLine(RunnerProtocol.ID, c[0]).formatted(fixture.hello.registryDigest()));
      RemoteChecks remote = fixture.remote();
      RunnerFixture.await(
          () -> logged("runner.protocol_error", "peer=\"runner\"", "reason=\"" + c[1]),
          Duration.ofSeconds(10));
      assertThat(remote.isReady()).as(c[0]).isFalse();
      assertThat(logged("runner.connected")).as(c[0]).isFalse();
      remote.close();
      runner.close();
    }
  }

  @Test
  void aV5RunnerAnswersAV4OfeAndAcceptsNoJob() throws Exception {
    RunnerFixture fixture = fixture(new ExecutionSettings(2, T), List.of());
    fixture.server();
    try (SocketChannel connection = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      connection.connect(UnixDomainSocketAddress.of(RunnerProtocol.socket(volume)));
      MessageChannel channel = new MessageChannel(connection);
      channel.send(
          RunnerMessages.hello(new RunnerHello(V4, fixture.hello.registryDigest(), "none")));
      RunnerHello answer = RunnerMessages.readRunnerHello(channel.read());
      assertThat(answer.protocol()).isEqualTo(RunnerProtocol.ID);
      assertThat(answer.settings()).isEqualTo(new ExecutionSettings(2, T));
      RunnerFixture.await(
          () -> logged("runner.mismatch", "peer=\"ofe\"", "protocolMatches=\"false\""),
          Duration.ofSeconds(10));
      // a run after the mismatch is refused and ends the connection
      String run =
          "{\"protocol\":\""
              + RunnerProtocol.ID
              + "\",\"type\":\"run\",\"jobId\":\"0b0e6a51-4b8a-4d37-9a54-6c1b2f0f9c11\","
              + "\"requestId\":\"r\",\"deadline\":\"2030-01-01T00:00:00Z\","
              + "\"snapshot\":{\"root\":\"x/in\",\"files\":[]},\"statements\":[]}";
      OutputStream out = Channels.newOutputStream(connection);
      out.write((run + "\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
      RunnerFixture.await(
          () -> logged("runner.protocol_error", "peer=\"ofe\"", "run without a matching hello"),
          Duration.ofSeconds(10));
    }
  }

  @Test
  void aDifferentParallelismAndTimeoutAreNoMismatch() throws Exception {
    // AC-1: the runner's 3 × 90 s against the OFE's own (unknown to RemoteChecks) values
    RunnerFixture fixture = fixture(new ExecutionSettings(3, Duration.ofSeconds(90)), List.of());
    fixture.server();
    RemoteChecks remote = ready(fixture);
    assertThat(remote.probe(Duration.ofSeconds(5))).isEqualTo(RemoteChecks.Probe.READY);
    assertThat(logged("runner.connected", "parallelism=\"3\"", "timeoutSeconds=\"90\"")).isTrue();
    assertThat(logged("runner.mismatch")).isFalse();
  }
}
