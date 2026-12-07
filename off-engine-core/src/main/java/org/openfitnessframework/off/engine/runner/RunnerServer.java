package org.openfitnessframework.off.engine.runner;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import jdk.net.ExtendedSocketOptions;
import jdk.net.UnixDomainPrincipal;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.DefinitionPluginPass;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;
import org.openfitnessframework.off.engine.runner.internal.Responses;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * The check runner's end of the runner protocol (PROJ-14): listens on {@code run/runner.sock} on
 * the job volume, serves one client at a time, and only a client running as the OFE's user.
 *
 * <p>A client must send {@code hello} first; the runner answers with its own {@code hello} and
 * accepts {@code run} only when both are equal. Each {@code ping} is answered with a {@code ping}.
 * A {@code run} is executed with {@link LocalChecks} (PROJ-6 rules, PROJ-11 launcher), one job at a
 * time; afterwards everything the checks wrote is made readable and deletable for the shared group,
 * and the raw outcomes are sent as {@code result}. When the client goes away, the running job is
 * dropped: its checks are interrupted (external checks killed) and no result is sent. After the
 * result, a {@code validate} for that job (protocol v3, PROJ-19) is judged with the plug-ins'
 * {@code DefinitionPlugin}s and answered with {@code validated}.
 *
 * <p>The socket file is accessible for the group only, so the runner's own user (and with it every
 * check) cannot connect; in addition, the peer's user is checked (SO_PEERCRED). When the OFE runs
 * as the runner's own user (local development), the socket is accessible for that user only.
 */
public final class RunnerServer implements AutoCloseable {

  private final Path jobVolume;
  private final Path socket;
  private final ServerSocketChannel server;
  private final CheckRegistry registry;
  private final LocalChecks checks;
  private final RunnerHello hello;
  private final Path privateRoot;
  private final String clientUser;
  private final Thread acceptor;
  private final AtomicReference<@Nullable MessageChannel> active = new AtomicReference<>();
  private final AtomicReference<@Nullable Thread> job = new AtomicReference<>();

  /**
   * Whether a job of the current connection has not yet sent its result; cleared just before the
   * result is sent, so the OFE's next {@code run} is never mistaken for a second concurrent job.
   */
  private final java.util.concurrent.atomic.AtomicBoolean busy =
      new java.util.concurrent.atomic.AtomicBoolean();

  /** The last job of the current connection whose result was sent: the only one to validate. */
  private final AtomicReference<RunnerMessages.@Nullable Run> lastJob = new AtomicReference<>();

  private RunnerServer(
      Path jobVolume,
      Path socket,
      ServerSocketChannel server,
      CheckRegistry registry,
      LocalChecks checks,
      RunnerHello hello,
      Path privateRoot,
      String clientUser) {
    this.jobVolume = jobVolume;
    this.socket = socket;
    this.server = server;
    this.registry = registry;
    this.checks = checks;
    this.hello = hello;
    this.privateRoot = privateRoot;
    this.clientUser = clientUser;
    this.acceptor = Thread.ofPlatform().daemon().name("runner-acceptor").start(this::acceptLoop);
  }

  /**
   * Binds the socket and starts serving.
   *
   * @param jobVolume the existing job volume; {@code run/} is created if missing
   * @param registry the loaded registry (the same {@code checks} uses)
   * @param checks the local check runner
   * @param hello this runner's hello
   * @param privateRoot an existing, writable directory for the private directories of external
   *     checks (the runner's temporary directory, not the job volume)
   * @param clientUser the user name of the only user allowed to connect, or {@code null} for the
   *     owner of the job volume (the OFE's user)
   * @return the running server
   * @throws UncheckedIOException if the socket cannot be bound
   */
  public static RunnerServer start(
      Path jobVolume,
      CheckRegistry registry,
      LocalChecks checks,
      RunnerHello hello,
      Path privateRoot,
      @Nullable String clientUser) {
    Objects.requireNonNull(jobVolume, "jobVolume");
    Path socket = RunnerProtocol.socket(jobVolume);
    try {
      if (!Files.isDirectory(jobVolume)) {
        throw new java.nio.file.NoSuchFileException("the job volume does not exist");
      }
      String client = clientUser != null ? clientUser : Files.getOwner(jobVolume).getName();
      Files.createDirectories(socket.getParent());
      Files.deleteIfExists(socket);
      ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
      try {
        server.bind(UnixDomainSocketAddress.of(socket));
        UserPrincipal self = Files.getOwner(socket);
        JobVolume.permissions(
            socket,
            PosixFilePermissions.fromString(
                self.getName().equals(client) ? "rw-------" : "---rw----"));
      } catch (IOException e) {
        server.close();
        throw e;
      }
      OfeEvent.RUNNER_LISTENING.line().with("clientUser", client).log();
      return new RunnerServer(
          jobVolume,
          socket,
          server,
          Objects.requireNonNull(registry, "registry"),
          Objects.requireNonNull(checks, "checks"),
          Objects.requireNonNull(hello, "hello"),
          Objects.requireNonNull(privateRoot, "privateRoot"),
          client);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot bind the runner socket", e);
    }
  }

  /**
   * The socket this server listens on.
   *
   * @return the socket path
   */
  public Path socket() {
    return socket;
  }

  /**
   * Blocks until the server is closed.
   *
   * @throws InterruptedException if the calling thread is interrupted while waiting
   */
  public void awaitClose() throws InterruptedException {
    acceptor.join();
  }

  // ------------------------------------------------------------------------------- connections

  private void acceptLoop() {
    while (true) {
      SocketChannel connection;
      try {
        connection = server.accept();
      } catch (ClosedChannelException e) {
        return;
      } catch (IOException e) {
        continue; // affects only that client
      }
      String peer = peerUser(connection);
      if (!clientUser.equals(peer)) {
        OfeEvent.RUNNER_CLIENT_REFUSED.line().with("reason", "other_user").log();
        closeQuietly(connection);
        continue;
      }
      MessageChannel channel = new MessageChannel(connection);
      if (!active.compareAndSet(null, channel)) {
        OfeEvent.RUNNER_CLIENT_REFUSED.line().with("reason", "busy").log();
        channel.close();
        continue;
      }
      Thread.ofVirtual().name("runner-connection").start(() -> serve(channel));
    }
  }

  private static @Nullable String peerUser(SocketChannel connection) {
    try {
      UnixDomainPrincipal principal = connection.getOption(ExtendedSocketOptions.SO_PEERCRED);
      return principal.user().getName();
    } catch (IOException | UnsupportedOperationException e) {
      return null;
    }
  }

  private void serve(MessageChannel channel) {
    OfeEvent.RUNNER_CLIENT_CONNECTED.log();
    boolean greeted = false;
    boolean matched = false;
    Thread running = null;
    try {
      while (true) {
        JsonObject message = channel.read();
        String type = RunnerMessages.type(message);
        switch (type) {
          case RunnerProtocol.HELLO -> {
            RunnerHello theirs = RunnerMessages.readHello(message);
            channel.send(RunnerMessages.hello(hello));
            greeted = true;
            matched = theirs.equals(hello);
            if (!matched) {
              RemoteChecks.mismatch("ofe", theirs, hello);
            }
          }
          case RunnerProtocol.PING -> {
            RunnerMessages.readPing(message);
            if (!greeted) {
              throw new ProtocolException("ping before hello");
            }
            channel.send(RunnerMessages.ping());
          }
          case RunnerProtocol.RUN -> {
            if (!matched) {
              throw new ProtocolException("run without a matching hello");
            }
            if (running != null && running.isAlive() && busy.get()) {
              throw new ProtocolException("run while a job is running");
            }
            RunnerMessages.Run run = RunnerMessages.readRun(message);
            lastJob.set(null);
            running = startJob(run, channel);
          }
          case RunnerProtocol.VALIDATE -> {
            if (!matched) {
              throw new ProtocolException("validate without a matching hello");
            }
            if (running != null && running.isAlive() && busy.get()) {
              throw new ProtocolException("validate while a job is running");
            }
            RunnerMessages.Validate validate = RunnerMessages.readValidate(message);
            RunnerMessages.Run last = lastJob.get();
            if (last == null || !last.jobId().equals(validate.jobId())) {
              throw new ProtocolException("validate for another job than the last one");
            }
            running = startValidation(last, validate, channel);
          }
          default -> throw new ProtocolException("unexpected message type");
        }
      }
    } catch (EOFException e) {
      OfeEvent.RUNNER_CLIENT_DISCONNECTED.log();
    } catch (ProtocolException e) {
      OfeEvent.RUNNER_PROTOCOL_ERROR
          .line()
          .with("peer", "ofe")
          .with("reason", String.valueOf(e.getMessage()))
          .log();
    } catch (IOException e) {
      OfeEvent.RUNNER_CLIENT_DISCONNECTED.line().exception(e).log();
    } finally {
      lastJob.set(null);
      channel.close();
      if (running != null && running.isAlive()) {
        OfeEvent.RUNNER_JOB_DROPPED.line().with("reason", "client_gone").log();
        running.interrupt();
      }
      active.compareAndSet(channel, null);
    }
  }

  // ------------------------------------------------------------------------------------- jobs

  private Thread startJob(RunnerMessages.Run run, MessageChannel channel) throws IOException {
    Thread previous = job.get();
    if (previous != null && previous.isAlive()) {
      // the job of an earlier connection is still being dropped; one job at a time
      try {
        previous.join();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted", e);
      }
    }
    Prepared prepared = prepare(run);
    Thread thread =
        Thread.ofPlatform()
            .daemon()
            .name("runner-job")
            .unstarted(() -> {
              LogContext.Scope scope = LogContext.open(run.requestId(), run.jobId());
              try {
                execute(run, prepared, channel);
              } finally {
                scope.close();
              }
            });
    busy.set(true);
    job.set(thread);
    thread.start();
    return thread;
  }

  /** The job's snapshot and tasks with paths resolved inside the job's directory. */
  private record Prepared(CheckSnapshot snapshot, List<CheckTask> tasks) {}

  private Prepared prepare(RunnerMessages.Run run) throws ProtocolException {
    Path jobDirectory = jobVolume.resolve(run.jobId());
    Path root = inside(jobDirectory.resolve(JobVolume.IN), run.snapshotRoot(), true);
    List<CheckTask> tasks = new ArrayList<>();
    for (int i = 0; i < run.statements().size(); i++) {
      RunnerMessages.RunStatement s = run.statements().get(i);
      Path output = inside(jobDirectory.resolve(JobVolume.OUT), s.outputDir(), false);
      RecordKind kind =
          registry
              .definition(s.definition())
              .map(AssertionDefinition::kind)
              .orElse(RecordKind.TEST);
      tasks.add(
          new CheckTask(
              i,
              new CheckStatement(s.id(), kind, s.definition(), s.parameters(), s.configuration()),
              output));
    }
    return new Prepared(new CheckSnapshot(root, run.files()), tasks);
  }

  /**
   * Resolves a path of a {@code run} (relative to the job volume) and keeps it below {@code base}.
   */
  private Path inside(Path base, String relative, boolean mayBeBase) throws ProtocolException {
    Path given = Path.of(relative);
    if (given.isAbsolute()) {
      throw new ProtocolException("a path is absolute");
    }
    Path resolved = jobVolume.resolve(given).normalize();
    Path normalizedBase = base.normalize();
    boolean ok =
        resolved.startsWith(normalizedBase) && (mayBeBase || !resolved.equals(normalizedBase));
    if (!ok) {
      throw new ProtocolException("a path is outside the job's directory");
    }
    return resolved;
  }

  private void execute(RunnerMessages.Run run, Prepared prepared, MessageChannel channel) {
    OfeEvent.RUNNER_JOB_STARTED.line().with("statements", prepared.tasks().size()).log();
    long started = System.nanoTime();
    Path privateDirectory = privateRoot.resolve("job-" + run.jobId());
    List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
    try {
      Files.createDirectories(privateDirectory);
      List<TimedOutcome> outcomes =
          checks.run(prepared.snapshot(), prepared.tasks(), privateDirectory, run.deadline());
      for (int i = 0; i < prepared.tasks().size(); i++) {
        CheckTask task = prepared.tasks().get(i);
        JobVolume.shareWithGroup(task.outputDirectory());
        entries.add(entry(task.statement().recordId(), outcomes.get(i)));
      }
    } catch (IOException | RuntimeException e) {
      if (Thread.currentThread().isInterrupted()) {
        OfeEvent.RUNNER_JOB_DROPPED.line().with("reason", "cancelled").log();
      } else {
        OfeEvent.RUNNER_JOB_ERROR.line().exception(e).log();
        channel.close();
      }
      return;
    } finally {
      JobVolume.delete(privateDirectory);
    }
    if (Thread.currentThread().isInterrupted()) {
      OfeEvent.RUNNER_JOB_DROPPED.line().with("reason", "cancelled").log();
      return;
    }
    try {
      lastJob.set(run);
      busy.set(false);
      channel.send(RunnerMessages.result(new RunnerMessages.Result(run.jobId(), entries)));
      OfeEvent.RUNNER_JOB_FINISHED
          .line()
          .with("durationMs", Duration.ofNanos(System.nanoTime() - started).toMillis())
          .log();
    } catch (IOException e) {
      OfeEvent.RUNNER_RESULT_NOT_SENT.line().exception(e).log();
      channel.close();
    }
  }

  /**
   * Starts judging the records of a {@code validate} with the plug-ins' {@code DefinitionPlugin}s
   * in a thread of its own, so that pings are answered meanwhile (PROJ-19 AC-10).
   */
  private Thread startValidation(
      RunnerMessages.Run run, RunnerMessages.Validate validate, MessageChannel channel)
      throws IOException {
    Thread previous = job.get();
    if (previous != null && previous.isAlive()) {
      try {
        previous.join(); // the job thread is just finishing after its result was sent
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted", e);
      }
    }
    Thread thread =
        Thread.ofPlatform()
            .daemon()
            .name("runner-validate")
            .unstarted(() -> {
              LogContext.Scope scope = LogContext.open(run.requestId(), run.jobId());
              try {
                validate(validate, channel);
              } finally {
                scope.close();
              }
            });
    busy.set(true);
    job.set(thread);
    thread.start();
    return thread;
  }

  private void validate(RunnerMessages.Validate validate, MessageChannel channel) {
    long started = System.nanoTime();
    List<RunnerMessages.Verdict> verdicts = new ArrayList<>();
    long rejected = 0;
    try {
      for (AssertionRecord record : validate.records()) {
        String checkId = registry.find(record.definition()).map(RegisteredCheck::id).orElse("?");
        List<String> codes =
            DefinitionPluginPass.judge(
                registry.definitionsWithPlugins(), record, validate.context(), checkId);
        if (!codes.isEmpty()) {
          rejected++;
        }
        verdicts.add(new RunnerMessages.Verdict(record.id(), codes));
      }
    } catch (RuntimeException e) {
      OfeEvent.RUNNER_JOB_ERROR.line().exception(e).log();
      channel.close();
      return;
    }
    if (Thread.currentThread().isInterrupted()) {
      OfeEvent.RUNNER_JOB_DROPPED.line().with("reason", "cancelled").log();
      return;
    }
    try {
      busy.set(false);
      channel.send(
          RunnerMessages.validated(new RunnerMessages.Validated(validate.jobId(), verdicts)));
      OfeEvent.RUNNER_VALIDATE_FINISHED
          .line()
          .with("records", verdicts.size())
          .with("rejected", rejected)
          .with("durationMs", Duration.ofNanos(System.nanoTime() - started).toMillis())
          .log();
    } catch (IOException e) {
      OfeEvent.RUNNER_RESULT_NOT_SENT.line().exception(e).log();
      channel.close();
    }
  }

  /**
   * The raw outcome of one statement as a {@code result} entry (PROJ-14 AC-7) with its run time
   * (PROJ-15 AC-14), markers included.
   */
  static RunnerMessages.ResultEntry entry(String recordId, TimedOutcome timed) {
    Duration runTime = timed.runTime();
    Long ms = runTime == null ? 0L : runTime.toMillis();
    return switch (timed.outcome()) {
      case LaunchOutcome.Completed completed ->
          new RunnerMessages.ResultEntry(recordId, Responses.write(completed.result()), null, ms);
      case LaunchOutcome.Failed failed ->
          new RunnerMessages.ResultEntry(
              recordId,
              null,
              LocalChecks.NO_RESULT.equals(failed.cause())
                  ? RunnerProtocol.NO_RESULT
                  : RunnerProtocol.CRASHED,
              ms);
      case LaunchOutcome.TimedOut timedOut ->
          new RunnerMessages.ResultEntry(recordId, null, RunnerProtocol.TIMED_OUT, ms);
      case LaunchOutcome.OutputInvalid invalid -> {
        OfeEvent.RUNNER_OUTPUT_INVALID
            .line()
            .with("record", recordId)
            .with("violations", invalid.violationCodes())
            .log();
        yield new RunnerMessages.ResultEntry(recordId, null, RunnerProtocol.NO_RESULT, ms);
      }
    };
  }

  private static void closeQuietly(SocketChannel channel) {
    try {
      channel.close();
    } catch (IOException e) {
      // already closed
    }
  }

  /** Stops serving: closes the socket and the client connection, drops a running job. */
  @Override
  public void close() {
    try {
      server.close();
      MessageChannel channel = active.get();
      if (channel != null) {
        channel.close();
      }
      Thread running = job.get();
      if (running != null) {
        running.interrupt();
      }
      acceptor.join();
      Files.deleteIfExists(socket);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot close the runner socket", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
