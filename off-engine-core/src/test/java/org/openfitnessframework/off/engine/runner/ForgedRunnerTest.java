package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.runner.RunnerFixture.statement;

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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.evidence.EvidenceSettings;
import org.openfitnessframework.off.engine.evidence.internal.EvidenceAssembly;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.Responses;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/**
 * A forged runner gets exactly the records a misbehaving check gets (PROJ-14 AC-8), and a runner
 * that breaks the protocol or stays silent fails the job (AC-14, AC-16, EC-5).
 */
@SuppressWarnings("NullAway") // records of known kinds
class ForgedRunnerTest {

  private static final Definition T1 = TestDefinitions.test("https://example.org/def/t1");
  private static final Definition M1 = TestDefinitions.measurement("https://example.org/def/m1");
  private static final Definition MISSING = TestDefinitions.test("https://example.org/def/none");
  private static final ExecutionSettings SETTINGS =
      new ExecutionSettings(2, Duration.ofMillis(300));

  @TempDir Path volume;
  @TempDir Path privateRoot;
  @TempDir Path local;

  /** What the local check returns, so local and forged results can be compared. */
  private volatile CheckResult localResult = CheckResult.test(Outcome.PASSED);

  private RunnerFixture fixture;
  private FakeRunner fake;

  @BeforeEach
  void setUp() {
    fixture =
        new RunnerFixture(
            volume,
            privateRoot,
            SETTINGS,
            new TestCheck("urn:test:t", "1", c -> localResult, T1),
            new TestCheck("urn:test:m", "1", c -> localResult, M1));
  }

  @AfterEach
  void tearDown() throws Exception {
    fixture.close();
    if (fake != null) {
      fake.close();
    }
  }

  /** A runner that says the right hello and answers each run with {@code answer}. */
  private RemoteChecks forged(Function<RunnerMessages.Run, String> answer) throws Exception {
    fake =
        new FakeRunner(
            RunnerProtocol.socket(volume), fixture.hello.withSettings(fixture.settings), answer);
    RemoteChecks remote =
        fixture.remote(fixture.hello, Duration.ofSeconds(5), Duration.ofMillis(500));
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    return remote;
  }

  private static String json(JsonObject message) {
    return new String(
        org.openfitnessframework.off.core.canon.Jcs.write(message).value(), StandardCharsets.UTF_8);
  }

  /** Answers every statement with the same raw response. */
  private static Function<RunnerMessages.Run, String> answering(JsonValue response) {
    return run -> {
      List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
      for (RunnerMessages.RunStatement s : run.statements()) {
        entries.add(new RunnerMessages.ResultEntry(s.id(), response, null, 1L));
      }
      return json(RunnerMessages.result(new RunnerMessages.Result(run.jobId(), entries)));
    };
  }

  private StatementResult forgedAndLocal(CheckResult result, CheckStatement statement)
      throws Exception {
    localResult = result;
    RemoteChecks remote = forged(answering(Responses.write(result)));
    StatementResult forged = fixture.run(remote, fixture.job(), statement).get(0);
    StatementResult expected = fixture.runLocally(fixture.localJob(local), statement).get(0);
    assertThat(forged.record()).isEqualTo(expected.record());
    return forged;
  }

  @Test
  void aWrongKindIsInvalidLikeFromACheck() throws Exception {
    StatementResult r = forgedAndLocal(CheckResult.test(Outcome.PASSED), statement("m", M1));
    assertThat(r.record().limitations().get(0))
        .startsWith("CHECK_OUTPUT_INVALID")
        .contains("KIND_MISMATCH");
  }

  @Test
  void evidenceOutsideTheOutputDirectoryIsInvalidLikeFromACheck() throws Exception {
    Files.writeString(volume.resolve("outside.txt"), "secret");
    CheckResult escaping =
        CheckResult.test(Outcome.PASSED)
            .withEvidence(
                List.of(
                    new EvidenceFile(
                        "../../../outside.txt", "text/plain", EvidenceRole.LOG, null)));
    StatementResult r = forgedAndLocal(escaping, statement("a", T1));
    assertThat(r.record().limitations().get(0)).startsWith("CHECK_OUTPUT_INVALID");
    assertThat(r.evidence()).isEmpty();
  }

  @Test
  void oversizedDetailsHitTheEvidenceLimitsLikeFromACheck() throws Exception {
    JsonObject big = TestDefinitions.json("{\"note\":\"" + "x".repeat(70 * 1024) + "\"}");
    StatementResult r =
        forgedAndLocal(CheckResult.test(Outcome.PASSED).withDetails(big), statement("a", T1));
    EvidenceAssembly assembly = new EvidenceAssembly(EvidenceSettings.off());
    assertThat(assembly.limitCodes(r.record(), r.evidence()).codes()).contains("DETAILS_TOO_LARGE");
  }

  @Test
  void aResultForAStatementWithoutACheckIsIgnored() throws Exception {
    RemoteChecks remote = forged(answering(Responses.write(CheckResult.test(Outcome.PASSED))));
    List<StatementResult> results =
        fixture.run(remote, fixture.job(), statement("a", T1), statement("x", MISSING));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(results.get(1).record().limitations().get(0)).startsWith("NO_CHECK");
    assertThat(fake.runs.get(0).statements())
        .extracting(RunnerMessages.RunStatement::id)
        .containsExactly("a");
  }

  @Test
  void anInvalidResponseOrMissingEntryMakesOnlyThatRecordInconclusive() throws Exception {
    RemoteChecks remote =
        forged(run ->
            json(
                RunnerMessages.result(
                    new RunnerMessages.Result(
                        run.jobId(),
                        List.of(
                            new RunnerMessages.ResultEntry(
                                "a", TestDefinitions.json("{\"protocol\":\"other\"}"), null, 1L),
                            new RunnerMessages.ResultEntry("unknown", null, "crashed", null))))));
    List<StatementResult> results =
        fixture.run(remote, fixture.job(), statement("a", T1), statement("m", M1));
    assertThat(results.get(0).record().limitations().get(0)).startsWith("CHECK_OUTPUT_INVALID");
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(results.get(1).record().limitations())
        .containsExactly("CHECK_OUTPUT_INVALID: the check returned an invalid result (NO_RESULT)");
  }

  @Test
  void markersMapToTheFailureCodes() throws Exception {
    RemoteChecks remote =
        forged(run ->
            json(
                RunnerMessages.result(
                    new RunnerMessages.Result(
                        run.jobId(),
                        List.of(
                            new RunnerMessages.ResultEntry("a", null, "crashed", null),
                            new RunnerMessages.ResultEntry("b", null, "timedOut", null),
                            new RunnerMessages.ResultEntry("c", null, "noResult", null))))));
    List<StatementResult> results =
        fixture.run(
            remote, fixture.job(), statement("a", T1), statement("b", T1), statement("c", T1));
    assertThat(results.get(0).record().limitations().get(0)).startsWith("CHECK_FAILED");
    assertThat(results.get(1).record().limitations().get(0)).startsWith("CHECK_TIMEOUT");
    assertThat(results.get(2).record().limitations().get(0)).startsWith("CHECK_OUTPUT_INVALID");
  }

  @Test
  void aMalformedMessageFailsTheJob() throws Exception {
    RemoteChecks remote = forged(run -> "this is not json");
    assertRunnerFailed(remote);
  }

  @Test
  void aMessageLargerThan16MiBFailsTheJob() throws Exception {
    RemoteChecks remote = forged(run -> "\"" + "x".repeat(RunnerProtocol.MAX_MESSAGE_BYTES + 10));
    assertRunnerFailed(remote);
  }

  @Test
  void noAnswerByTheDeadlineFailsTheJobAndDropsIt() throws Exception {
    RemoteChecks remote = forged(run -> null);
    long start = System.nanoTime();
    assertRunnerFailed(remote);
    // deadline (300 ms, one round) plus the grace (500 ms here, 30 s in production)
    assertThat(Duration.ofNanos(System.nanoTime() - start))
        .isGreaterThanOrEqualTo(Duration.ofMillis(700));
    assertThat(fake.disconnected.await(5, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void theRunMessageCarriesRelativePathsAndTheDeadline() throws Exception {
    RemoteChecks remote = forged(answering(Responses.write(CheckResult.test(Outcome.PASSED))));
    Path job = fixture.job();
    fixture.run(remote, job, statement("a", T1));
    RunnerMessages.Run run = fake.runs.get(0);
    String jobId = job.getFileName().toString();
    assertThat(run.jobId()).isEqualTo(jobId);
    assertThat(run.snapshotRoot()).isEqualTo(jobId + "/in");
    assertThat(run.files()).containsExactly("data.csv", "docs/readme.txt");
    assertThat(run.statements().get(0).outputDir()).isEqualTo(jobId + "/out/a");
    assertThat(run.statements().get(0).definition()).isEqualTo(T1.ref());
    assertThat(run.deadline()).isAfter(java.time.Instant.now().minusSeconds(5));
  }

  private void assertRunnerFailed(RemoteChecks remote) throws IOException {
    Path job = fixture.job();
    assertThatThrownBy(() -> fixture.run(remote, job, statement("a", T1)))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_FAILED));
  }

  /** A runner that follows the handshake and answers runs with whatever the test wants. */
  static final class FakeRunner implements AutoCloseable {

    final List<RunnerMessages.Run> runs = new CopyOnWriteArrayList<>();
    final List<RunnerMessages.Validate> validations = new CopyOnWriteArrayList<>();
    final CountDownLatch disconnected = new CountDownLatch(1);
    private final ServerSocketChannel server;
    private final Thread thread;
    private final Function<RunnerMessages.Validate, String> validateAnswer;
    private volatile @Nullable MessageChannel active;

    FakeRunner(Path socket, RunnerHello hello, Function<RunnerMessages.Run, String> answer)
        throws IOException {
      this(socket, hello, answer, v -> null);
    }

    /**
     * A fake runner that also answers {@code validate} (protocol v3) with {@code validateAnswer};
     * {@code null} from it means no answer.
     */
    FakeRunner(
        Path socket,
        RunnerHello hello,
        Function<RunnerMessages.Run, String> answer,
        Function<RunnerMessages.Validate, String> validateAnswer)
        throws IOException {
      this.validateAnswer = validateAnswer;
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
                    serve(new MessageChannel(connection), hello, answer);
                  } catch (IOException e) {
                    return;
                  }
                }
              });
    }

    private void serve(
        MessageChannel channel, RunnerHello hello, Function<RunnerMessages.Run, String> answer) {
      active = channel;
      try (channel) {
        OutputStream out = Channels.newOutputStream(channel.channel());
        while (true) {
          JsonObject message = channel.read();
          switch (RunnerMessages.type(message)) {
            case RunnerProtocol.HELLO -> channel.send(RunnerMessages.hello(hello));
            case RunnerProtocol.PING -> channel.send(RunnerMessages.ping());
            case RunnerProtocol.RUN -> {
              RunnerMessages.Run run = RunnerMessages.readRun(message);
              runs.add(run);
              String line = answer.apply(run);
              if (line != null) {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
              }
            }
            case RunnerProtocol.VALIDATE -> {
              RunnerMessages.Validate validate = RunnerMessages.readValidate(message);
              validations.add(validate);
              String line = validateAnswer.apply(validate);
              if (line != null) {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
              }
            }
            default -> throw new IOException("unexpected");
          }
        }
      } catch (IOException e) {
        disconnected.countDown();
      }
    }

    @Override
    public void close() throws IOException {
      server.close();
      MessageChannel current = active;
      if (current != null) {
        current.close(); // a stopped runner drops its connection
      }
      try {
        thread.join(5000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
