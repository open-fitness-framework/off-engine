package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.runner.RunnerFixture.statement;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.EventListener;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.MisbehavingChecks;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.slf4j.LoggerFactory;

/** OFE and check runner over the real socket (PROJ-14 AC-4 to AC-18), one user. */
@SuppressWarnings("NullAway") // records of known kinds
class RunnerRoundTripTest {

  private static final Definition T1 = TestDefinitions.test("https://example.org/def/t1");
  private static final Definition T2 = TestDefinitions.test("https://example.org/def/t2");
  private static final Definition T3 = TestDefinitions.test("https://example.org/def/t3");
  private static final Definition T4 = TestDefinitions.test("https://example.org/def/t4");
  private static final Definition M1 = TestDefinitions.measurement("https://example.org/def/m1");
  private static final ExecutionSettings SETTINGS = new ExecutionSettings(2, Duration.ofSeconds(5));

  @TempDir Path volume;
  @TempDir Path privateRoot;
  @TempDir Path local;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();
  private final Map<String, String> seen = new ConcurrentHashMap<>();
  private final AtomicInteger concurrent = new AtomicInteger();
  private final AtomicInteger maxConcurrent = new AtomicInteger();
  private final CountDownLatch blocking = new CountDownLatch(1);
  private final CountDownLatch blocked = new CountDownLatch(1);
  private RunnerFixture fixture;

  @BeforeEach
  void setUp() {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
    fixture =
        new RunnerFixture(
            volume,
            privateRoot,
            SETTINGS,
            new TestCheck("urn:test:passing", "1", this::passing, T1),
            new TestCheck("urn:test:measuring", "1", this::measuring, M1),
            new TestCheck("urn:test:hostile", "1", this::hostile, T2),
            new TestCheck("urn:test:blocking", "1", this::blockingCheck, T3),
            MisbehavingChecks.crashing(T4));
  }

  @AfterEach
  void tearDown() throws Exception {
    fixture.close();
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  // ------------------------------------------------------------------------------------- checks

  private CheckResult passing(org.openfitnessframework.off.engine.spi.CheckContext c)
      throws Exception {
    int now = concurrent.incrementAndGet();
    maxConcurrent.accumulateAndGet(now, Math::max);
    try {
      Thread.sleep(200);
      seen.put("snapshot", c.snapshot().getFileName() + " " + c.files());
      seen.put("data", Files.readString(c.snapshot().resolve("data.csv")));
      Path job = c.snapshot().getParent();
      seen.put("job", perms(job));
      seen.put("in-file", perms(c.snapshot().resolve("data.csv")));
      seen.put("in-dir", perms(c.snapshot()));
      seen.put("out", perms(c.outputDirectory()));
      seen.put("out-name", c.outputDirectory().getFileName().toString());
      return CheckResult.test(Outcome.PASSED);
    } finally {
      concurrent.decrementAndGet();
    }
  }

  private CheckResult measuring(org.openfitnessframework.off.engine.spi.CheckContext c)
      throws IOException {
    Path dir = Files.createDirectories(c.outputDirectory().resolve("logs"));
    Files.writeString(dir.resolve("count.txt"), "42");
    Files.setPosixFilePermissions(
        dir.resolve("count.txt"), PosixFilePermissions.fromString("rw-------"));
    return new CheckResult.Measurement(
        ExecutionStatus.COMPLETED,
        new TypedValue(ValueType.INTEGER, "42", TestDefinitions.UNIT),
        TestDefinitions.json("{\"count\":42}"),
        List.of(new EvidenceFile("logs/count.txt", "text/plain", EvidenceRole.LOG, "the count")),
        List.of("only roads"));
  }

  /** Tries to change the snapshot (AC-9); passes only if every attempt fails. */
  private CheckResult hostile(org.openfitnessframework.off.engine.spi.CheckContext c) {
    Path file = c.snapshot().resolve("data.csv");
    int succeeded = 0;
    succeeded += attempt(() -> Files.writeString(file, "changed"));
    succeeded += attempt(() -> Files.delete(file));
    succeeded += attempt(() -> Files.writeString(c.snapshot().resolve("new.txt"), "x"));
    succeeded += attempt(() -> Files.move(file, c.snapshot().resolve("moved.csv")));
    // writing next to in/ is refused by the shared group's permissions; here OFE and runner are
    // the same user, so that attempt is part of the two-user end-to-end test (AC-21)
    seen.put("hostile", Integer.toString(succeeded));
    return CheckResult.test(succeeded == 0 ? Outcome.PASSED : Outcome.FAILED);
  }

  private CheckResult blockingCheck(org.openfitnessframework.off.engine.spi.CheckContext c)
      throws InterruptedException {
    blocked.countDown();
    try {
      blocking.await();
    } catch (InterruptedException e) {
      seen.put("interrupted", "yes");
      throw e;
    }
    return CheckResult.test(Outcome.PASSED);
  }

  private interface Attempt {
    void run() throws IOException;
  }

  private static int attempt(Attempt attempt) {
    try {
      attempt.run();
      return 1;
    } catch (IOException e) {
      return 0;
    }
  }

  private static String perms(Path path) {
    try {
      return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    } catch (IOException e) {
      return "?";
    }
  }

  private List<ILoggingEvent> lines() {
    synchronized (log) { // AppenderBase appends while holding the appender's lock
      return List.copyOf(log.list);
    }
  }

  private boolean logged(String text) {
    return lines().stream()
        .anyMatch(e -> (e.getFormattedMessage() + " " + e.getKeyValuePairs()).contains(text));
  }

  private RemoteChecks readyRemote() throws InterruptedException {
    RemoteChecks remote = fixture.remote();
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    return remote;
  }

  // -------------------------------------------------------------------------------------- tests

  @Test
  void aJobRunsInTheRunnerAndIsJudgedLikeALocalOne() throws Exception {
    fixture.server();
    RemoteChecks remote = readyRemote();
    Path job = fixture.job();
    assertThat(perms(job)).isEqualTo("rwx------");

    List<StatementResult> remoteResults =
        fixture.run(remote, job, statement("a", T1), statement("m", M1), statement("c", T4));
    Map<String, String> inRunner = Map.copyOf(seen);
    List<StatementResult> localResults =
        fixture.runLocally(
            fixture.localJob(local), statement("a", T1), statement("m", M1), statement("c", T4));

    assertThat(remoteResults).hasSize(3);
    for (int i = 0; i < 3; i++) {
      assertThat(remoteResults.get(i).record()).isEqualTo(localResults.get(i).record());
    }
    assertThat(remoteResults.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(remoteResults.get(1).record().value().value()).isEqualTo("42");
    assertThat(remoteResults.get(1).evidence()).hasSize(1);
    assertThat(Files.readString(remoteResults.get(1).evidence().get(0).file())).isEqualTo("42");
    assertThat(remoteResults.get(2).record().limitations())
        .containsExactly("CHECK_FAILED: the check failed without returning a result");
    // AC-6, AC-9, AC-10: the snapshot under in/, opened for the run, one directory per record
    assertThat(inRunner)
        .containsEntry("snapshot", "in [data.csv, docs/readme.txt]")
        .containsEntry("data", RunnerFixture.DATA)
        .containsEntry("job", "rwxr-x---")
        .containsEntry("in-file", "r--r--r--")
        .containsEntry("in-dir", "r-xr-xr-x")
        .containsEntry("out", "rwxrwx---")
        .containsEntry("out-name", "a");
    // the runner made the check's private file readable for the OFE's group
    assertThat(perms(job.resolve("out/m/logs/count.txt"))).isEqualTo("rw-rw----");
    assertThat(JobVolume.delete(job)).isTrue();
    assertThat(job).doesNotExist();
  }

  @Test
  void runTimesComeFromTheRunnerAndItsLinesCarryTheRequestId() throws Exception {
    // PROJ-15 AC-5, AC-13, AC-14
    fixture.server();
    RemoteChecks remote = readyRemote();
    Path job = fixture.job();
    List<Map<String, Object>> finished = new java.util.concurrent.CopyOnWriteArrayList<>();
    EventListener listener =
        (event, fields) -> {
          if (event == OfeEvent.CHECK_FINISHED) {
            finished.add(fields);
          }
        };
    OfeEvent.addListener(listener);
    try {
      LogContext.within(
          "req-roundtrip.1",
          null,
          () -> {
            try {
              fixture.run(remote, job, statement("a", T1), statement("c", T4));
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          });
    } finally {
      OfeEvent.removeListener(listener);
    }
    assertThat(finished).hasSize(2);
    assertThat(finished).allSatisfy(f -> assertThat(f.get("durationMs")).isInstanceOf(Long.class));
    assertThat(lines())
        .filteredOn(e -> e.getMessage().equals("runner.job_started"))
        .singleElement()
        .satisfies(e ->
            assertThat(e.getMDCPropertyMap())
                .containsEntry(LogContext.REQUEST_ID, "req-roundtrip.1")
                .containsEntry(LogContext.JOB_ID, String.valueOf(job.getFileName())));
  }

  @Test
  void implausibleRunTimesAreIgnored() {
    // PROJ-15 EC-5
    Duration waited = Duration.ofMillis(500);
    assertThat(RemoteChecks.plausible(null, waited)).isNull();
    assertThat(RemoteChecks.plausible(-1L, waited)).isNull();
    assertThat(RemoteChecks.plausible(501L, waited)).isNull();
    assertThat(RemoteChecks.plausible(500L, waited)).isEqualTo(waited);
    assertThat(RemoteChecks.plausible(0L, waited)).isEqualTo(Duration.ZERO);
  }

  @Test
  void implausibleWorkerStartsAreIgnored() {
    // PROJ-20 AC-16: worker start times are untrusted like run times (PROJ-15 EC-5)
    Duration waited = Duration.ofMillis(500);
    List<RunnerMessages.WorkerStart> starts =
        List.of(
            new RunnerMessages.WorkerStart("built-in", 400),
            new RunnerMessages.WorkerStart("built-in", 100),
            new RunnerMessages.WorkerStart("slow.jar", 501),
            new RunnerMessages.WorkerStart("negative.jar", -1),
            new RunnerMessages.WorkerStart("a.jar", 0),
            new RunnerMessages.WorkerStart("b.jar", 10));

    assertThat(RemoteChecks.plausibleStarts(starts, 2, waited))
        .containsExactly(
            new RunnerMessages.WorkerStart("built-in", 400),
            new RunnerMessages.WorkerStart("a.jar", 0));
    assertThat(RemoteChecks.plausibleStarts(starts, 0, waited)).isEmpty();
  }

  @Test
  void aCheckCannotModifyTheSnapshot() throws Exception {
    fixture.server();
    RemoteChecks remote = readyRemote();
    Path job = fixture.job();
    byte[] before = Files.readAllBytes(job.resolve("in/data.csv"));

    List<StatementResult> results = fixture.run(remote, job, statement("h", T2));

    assertThat(seen).containsEntry("hostile", "0");
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(Digests.sha256(Files.readAllBytes(job.resolve("in/data.csv"))))
        .isEqualTo(Digests.sha256(before));
    try (var files = Files.list(job.resolve("in"))) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder("data.csv", "docs");
    }
  }

  @Test
  void theRunnerRunsOneJobAtATime() throws Exception {
    fixture.server();
    RemoteChecks remote = readyRemote();
    Path first = fixture.job();
    Path second = fixture.job();
    Thread other = Thread.ofVirtual().start(() -> fixture.run(remote, first, statement("a", T1)));
    fixture.run(remote, second, statement("a", T1));
    other.join();
    assertThat(maxConcurrent.get()).isEqualTo(1);
  }

  @Test
  void aMismatchingRunnerIsNotReadyAndGetsNoJob() throws Exception {
    fixture.server();
    RunnerHello other =
        new RunnerHello(
            RunnerProtocol.ID, "sha-256:" + "0".repeat(64), RunnerProtocol.NO_CHECK_CONFIGURATION);
    RemoteChecks remote = fixture.remote(other, Duration.ofMillis(500), Duration.ofSeconds(5));
    RunnerFixture.await(() -> logged("runner.mismatch"), Duration.ofSeconds(10));
    assertThat(remote.isReady()).isFalse();
    Path job = fixture.job();
    assertThatThrownBy(() -> fixture.run(remote, job, statement("a", T1)))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_UNAVAILABLE));
    assertThat(seen).doesNotContainKey("data");
    assertThat(perms(job)).isEqualTo("rwx------");
  }

  @Test
  void withoutARunnerJobsWaitAndThenFail() throws Exception {
    RemoteChecks remote =
        fixture.remote(fixture.hello, Duration.ofMillis(300), Duration.ofSeconds(5));
    assertThat(remote.isReady()).isFalse();
    long start = System.nanoTime();
    assertThatThrownBy(() -> fixture.run(remote, fixture.job(), statement("a", T1)))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_UNAVAILABLE));
    assertThat(Duration.ofNanos(System.nanoTime() - start))
        .isGreaterThanOrEqualTo(Duration.ofMillis(300));
    assertThat(logged("runner.unavailable")).isTrue();
  }

  @Test
  void aJobWaitsForARunnerThatStartsLater() throws Exception {
    RemoteChecks remote =
        fixture.remote(fixture.hello, Duration.ofSeconds(20), Duration.ofSeconds(5));
    Path job = fixture.job();
    Thread starter =
        Thread.ofVirtual()
            .start(() -> {
              try {
                Thread.sleep(500);
              } catch (InterruptedException e) {
                return;
              }
              fixture.server();
            });
    List<StatementResult> results = fixture.run(remote, job, statement("a", T1));
    starter.join();
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void aRunnerThatDiesFailsTheJobAndARestartedRunnerIsUsedAgain() throws Exception {
    RunnerServer server = fixture.server();
    RemoteChecks remote = readyRemote();
    Path job = fixture.job();
    Thread killer =
        Thread.ofVirtual()
            .start(() -> {
              try {
                if (blocked.await(10, TimeUnit.SECONDS)) {
                  server.close();
                }
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    assertThatThrownBy(() -> fixture.run(remote, job, statement("b", T3)))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_FAILED));
    killer.join();
    RunnerFixture.await(() -> "yes".equals(seen.get("interrupted")), Duration.ofSeconds(10));
    RunnerFixture.await(() -> !remote.isReady(), Duration.ofSeconds(10));

    fixture.server(); // AC-17: restarted
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));
    List<StatementResult> results = fixture.run(remote, fixture.job(), statement("a", T1));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void aJobWaitingBehindAFailedJobWaitsForTheRestartedRunner() throws Exception {
    RunnerServer server = fixture.server();
    RemoteChecks remote = readyRemote();
    Path first = fixture.job();
    Path second = fixture.job();
    AtomicReference<Throwable> firstFailure = new AtomicReference<>();
    Thread running =
        Thread.ofVirtual()
            .start(() -> {
              try {
                fixture.run(remote, first, statement("b", T3));
              } catch (RuntimeException e) {
                firstFailure.set(e);
              }
            });
    assertThat(blocked.await(10, TimeUnit.SECONDS)).isTrue();
    AtomicReference<List<StatementResult>> secondResults = new AtomicReference<>();
    AtomicReference<Throwable> secondFailure = new AtomicReference<>();
    Thread waiting =
        Thread.ofVirtual()
            .start(() -> {
              try {
                secondResults.set(fixture.run(remote, second, statement("a", T1)));
              } catch (RuntimeException e) {
                secondFailure.set(e);
              }
            });
    Thread.sleep(300); // the second job queues behind the first

    server.close(); // EC-1: the runner dies during the first job
    running.join(Duration.ofSeconds(10));
    assertThat(firstFailure.get())
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.RUNNER_FAILED));
    Thread.sleep(1500); // no runner for a while: the second job keeps waiting (AC-13)
    assertThat(secondFailure.get()).isNull();
    assertThat(remote.isReady()).isFalse();

    fixture.server(); // AC-17: restarted
    waiting.join(Duration.ofSeconds(20));
    assertThat(secondFailure.get()).isNull();
    assertThat(secondResults.get()).isNotNull();
    assertThat(secondResults.get().get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void theRunnerDropsTheJobWhenTheOfeGoesAway() throws Exception {
    fixture.server();
    RemoteChecks remote = readyRemote();
    Path job = fixture.job();
    Thread closer =
        Thread.ofVirtual()
            .start(() -> {
              try {
                if (blocked.await(10, TimeUnit.SECONDS)) {
                  remote.close(); // EC-4: the OFE restarts while the runner executes a job
                }
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    assertThatThrownBy(() -> fixture.run(remote, job, statement("b", T3)))
        .isInstanceOf(AssessmentFailedException.class);
    closer.join();
    RunnerFixture.await(() -> logged("runner.job_dropped"), Duration.ofSeconds(10));
    RunnerFixture.await(() -> "yes".equals(seen.get("interrupted")), Duration.ofSeconds(10));

    RemoteChecks next = fixture.remote(); // the restarted OFE is served again
    RunnerFixture.await(next::isReady, Duration.ofSeconds(10));
    List<StatementResult> results = fixture.run(next, fixture.job(), statement("a", T1));
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void aClientOfAnotherUserIsRefused() throws Exception {
    RunnerServer server = fixture.server("someone-else");
    RemoteChecks remote = fixture.remote();
    Thread.sleep(1500);
    // the socket is group-only, so this user (the runner's own) cannot even connect
    assertThat(remote.isReady()).isFalse();
    // with the file permission out of the way, the peer check refuses the connection
    Files.setPosixFilePermissions(server.socket(), PosixFilePermissions.fromString("rw-------"));
    RunnerFixture.await(() -> logged("runner.client_refused"), Duration.ofSeconds(5));
    assertThat(remote.isReady()).isFalse();
  }

  @Test
  void theRunnerServesOneClientAtATime() throws Exception {
    RunnerServer server = fixture.server();
    readyRemote();
    try (SocketChannel second = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      second.connect(UnixDomainSocketAddress.of(server.socket()));
      int read;
      try {
        second.write(
            ByteBuffer.wrap(
                ("{\"protocol\":\"" + RunnerProtocol.ID + "\",\"type\":\"ping\"}\n")
                    .getBytes(StandardCharsets.UTF_8)));
        read = second.read(ByteBuffer.allocate(64));
      } catch (IOException e) {
        read = -1; // closed by the runner
      }
      assertThat(read).isEqualTo(-1);
    }
    RunnerFixture.await(() -> logged("reason=\"busy\""), Duration.ofSeconds(5));
  }

  @Test
  void theSocketIsOnlyForTheOfesUser() throws Exception {
    RunnerServer server = fixture.server();
    assertThat(server.socket()).isEqualTo(volume.resolve("run/runner.sock"));
    // the OFE runs as this user here, so the socket is owner-only
    assertThat(perms(server.socket())).isEqualTo("rw-------");
    server.close();
    RunnerServer refusing = fixture.server("someone-else");
    assertThat(perms(refusing.socket())).isEqualTo("---rw----");
  }
}
