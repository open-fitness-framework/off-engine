package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.CheckRunner;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.Responses;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * The OFE's end of the runner protocol (PROJ-14): a {@link CheckRunner} that hands each job to the
 * check runner.
 *
 * <p>A background thread keeps one connection to {@code run/runner.sock}: it connects, sends {@code
 * hello}, and marks the runner ready only if the runner's {@code hello} names the same protocol,
 * registry digest and check-configuration digest (its execution settings are never compared);
 * otherwise it logs {@code RUNNER_MISMATCH} and tries again later. An idle or busy connection is
 * pinged every {@link #PING_INTERVAL}; when the connection drops or stops answering, the runner is
 * not ready until a new connection matches (AC-17).
 *
 * <p>{@link #run} sends one job at a time (AC-18): a job waits for a ready runner at most {@code
 * wait} ({@code RUNNER_UNAVAILABLE}, AC-13); time spent behind another job does not count. Just
 * before its {@code run} is sent the job directory is opened to the runner ({@link
 * JobVolume#openToRunner}). A lost connection, a malformed message, or no {@code result} by the
 * job's deadline plus {@link RunnerProtocol#RESULT_GRACE} fail the job with {@code RUNNER_FAILED}
 * (AC-14, AC-16, EC-5); in the last case the connection is closed, which tells the runner to drop
 * the job, and a late result is never used. Every raw result is returned unjudged: the executor
 * validates it like the result of a local check (AC-8).
 *
 * <p>Protocol v5 (PROJ-27): a job's deadline and the waits for its {@code result} and {@code
 * validated} come from the {@code checkParallelism} and {@code checkTimeout} in the {@code hello}
 * of the runner the job is handed to, never from the OFE's own execution settings.
 *
 * <p>Protocol v3 (PROJ-19): a {@link #job()} keeps the connection reserved from its {@code run}
 * until it is closed, so that the records whose plug-in {@code DefinitionPlugin}s are not loaded in
 * the OFE are judged by the runner ({@code validate}) before any other job is sent.
 */
public final class RemoteChecks implements CheckRunner, AutoCloseable {

  /** How often the connection is pinged. */
  public static final Duration PING_INTERVAL = Duration.ofSeconds(5);

  /** A connection that sent nothing for this long is dead. */
  public static final Duration SILENCE_LIMIT = Duration.ofSeconds(15);

  /** How long the runner may take to answer {@code hello}. */
  public static final Duration HELLO_TIMEOUT = Duration.ofSeconds(10);

  /** The pause between connection attempts. */
  public static final Duration RETRY_INTERVAL = Duration.ofSeconds(1);

  /** The pause after a mismatching {@code hello}. */
  public static final Duration MISMATCH_RETRY_INTERVAL = Duration.ofSeconds(5);

  /**
   * The longest span a job's deadline or a wait may have (100 years): a runner may announce any
   * positive {@code checkTimeout}, and every wait must still fit in nanoseconds.
   */
  static final Duration MAX_WAIT = Duration.ofDays(36_500);

  /** The violation code in the limitation line of a statement without a usable raw result. */
  public static final String NO_RESULT_CODE = "NO_RESULT";

  private static final Pattern JOB_ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

  private final Path jobVolume;
  private final Path socket;
  private final RunnerHello hello;
  private final Duration wait;
  private final Clock clock;
  private final Duration resultGrace;
  private final ReentrantLock state = new ReentrantLock();
  private final Condition changed = state.newCondition();
  private final ReentrantLock jobs = new ReentrantLock(true);
  private final Thread linker;
  private @Nullable Link ready;
  private volatile boolean closed;
  private volatile boolean mismatched;

  /** The state of the runner connection as seen by {@link #probe(Duration)} (PROJ-3 AC-7). */
  public enum Probe {
    /** Connected, the last {@code hello} matched, and a {@code ping} sent now was answered. */
    READY,
    /** No connection, or the runner did not answer {@code hello}. */
    NOT_CONNECTED,
    /** The runner's last {@code hello} differs from the OFE's ({@code RUNNER_MISMATCH}). */
    HELLO_MISMATCH,
    /** Connected and matching, but the {@code ping} sent for the probe got no answer in time. */
    PING_UNANSWERED
  }

  private RemoteChecks(
      Path jobVolume, RunnerHello hello, Duration wait, Clock clock, Duration resultGrace) {
    this.jobVolume = jobVolume.toAbsolutePath().normalize();
    this.socket = RunnerProtocol.socket(this.jobVolume);
    this.hello = hello;
    this.wait = wait;
    this.clock = clock;
    this.resultGrace = resultGrace;
    this.linker = Thread.ofVirtual().name("runner-link").unstarted(this::linkLoop);
  }

  /**
   * Starts connecting to the runner in the background.
   *
   * @param jobVolume the job volume shared with the runner
   * @param hello the OFE's hello (its registry and check configuration)
   * @param wait how long a job waits for a ready runner
   * @param clock the clock
   * @return the runner, not ready until the first matching {@code hello}
   */
  public static RemoteChecks start(Path jobVolume, RunnerHello hello, Duration wait, Clock clock) {
    return start(jobVolume, hello, wait, clock, RunnerProtocol.RESULT_GRACE);
  }

  /** As {@link #start(Path, RunnerHello, Duration, Clock)}, for tests. */
  static RemoteChecks start(
      Path jobVolume, RunnerHello hello, Duration wait, Clock clock, Duration resultGrace) {
    RemoteChecks checks =
        new RemoteChecks(
            Objects.requireNonNull(jobVolume, "jobVolume"),
            Objects.requireNonNull(hello, "hello"),
            Objects.requireNonNull(wait, "wait"),
            Objects.requireNonNull(clock, "clock"),
            Objects.requireNonNull(resultGrace, "resultGrace"));
    checks.linker.start();
    return checks;
  }

  /**
   * Whether a runner with a matching {@code hello} is connected ({@code /readyz}).
   *
   * @return {@code true} if jobs can be handed over
   */
  public boolean isReady() {
    state.lock();
    try {
      return ready != null;
    } finally {
      state.unlock();
    }
  }

  /**
   * Checks the runner now (the health check, PROJ-3 AC-7): it must be connected with a matching
   * {@code hello}, and a {@code ping} sent now must be answered within {@code timeout}. The
   * background pings go on unchanged.
   *
   * @param timeout how long to wait for the answer to the {@code ping}
   * @return the state
   * @throws InterruptedException if interrupted while waiting
   */
  public Probe probe(Duration timeout) throws InterruptedException {
    Link link;
    state.lock();
    try {
      link = ready;
    } finally {
      state.unlock();
    }
    if (link == null || !link.isOpen()) {
      return mismatched ? Probe.HELLO_MISMATCH : Probe.NOT_CONNECTED;
    }
    return link.ping(timeout) ? Probe.READY : Probe.PING_UNANSWERED;
  }

  /** {@code <work directory>/out/<recordId>}. */
  @Override
  public Path outputDirectory(Path workDirectory, int index, CheckStatement statement) {
    return workDirectory.resolve(JobVolume.OUT).resolve(statement.recordId());
  }

  /**
   * Hands one job to the runner and returns its raw outcomes.
   *
   * @param snapshot the snapshot, below {@code <work directory>/in}
   * @param tasks the statements with a registered check
   * @param workDirectory the job directory {@code <job volume>/<jobId>}
   * @return one raw outcome per task, with the run time the runner reported when it is plausible
   * @throws AssessmentFailedException with {@code RUNNER_UNAVAILABLE} or {@code RUNNER_FAILED}
   */
  @Override
  public List<TimedOutcome> run(CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory) {
    try (RemoteJob job = new RemoteJob()) {
      return job.run(snapshot, tasks, workDirectory);
    }
  }

  /**
   * Opens one job (PROJ-19 AC-10): after its {@code run} the connection stays reserved for it, so
   * that its {@code validate} follows before any other job is sent; {@link Job#close()} releases
   * it.
   *
   * @return the job
   */
  @Override
  public Job job() {
    return new RemoteJob();
  }

  /** One job on the runner connection; holds the job lock from {@code run} until closed. */
  private final class RemoteJob implements Job {

    private @Nullable Link link;
    private @Nullable String jobId;
    private boolean holding;

    @Override
    public List<TimedOutcome> run(
        CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory) {
      if (holding || link != null) {
        throw new IllegalStateException("a job runs its checks once");
      }
      Path job = workDirectory.toAbsolutePath().normalize();
      String id = String.valueOf(job.getFileName());
      if (!jobVolume.equals(job.getParent()) || !JOB_ID.matcher(id).matches()) {
        throw new IllegalStateException(
            "the work directory is not a job directory on the job volume");
      }
      if (!snapshot.root().toAbsolutePath().normalize().startsWith(job.resolve(JobVolume.IN))) {
        throw new IllegalStateException("the snapshot is not in the job directory");
      }
      String current = LogContext.requestId();
      String requestId = current == null ? LogContext.newRequestId() : current;
      while (true) {
        Link acquired = acquire();
        holding = true;
        boolean keep = false;
        try {
          // built only now: the deadline starts when the job is handed over, not while it queued
          RunnerMessages.Run run = message(acquired.settings(), snapshot, tasks, id, requestId);
          List<TimedOutcome> outcomes = send(acquired, run, tasks);
          if (outcomes != null) {
            link = acquired;
            jobId = id;
            keep = true;
            return outcomes;
          }
          // the job never reached the runner: it waits for the reconnect like any other (AC-13)
        } finally {
          if (!keep) {
            holding = false;
            jobs.unlock();
          }
        }
      }
    }

    @Override
    public Map<String, List<String>> validate(
        List<AssertionRecord> records, ReportContext context) {
      Link current = link;
      String id = jobId;
      if (!holding || current == null || id == null) {
        throw new IllegalStateException("validate needs the job's run first");
      }
      return RemoteChecks.this.validate(current, id, records, context);
    }

    @Override
    public void close() {
      if (holding) {
        holding = false;
        jobs.unlock();
      }
    }
  }

  /**
   * Sends {@code validate} on the job's connection and checks the {@code validated} answer strictly
   * (PROJ-19 AC-10 to AC-12, EC-8): it must name exactly the records sent; otherwise, or without an
   * answer within the check timeout plus {@link RunnerProtocol#RESULT_GRACE}, the connection is
   * closed and the job fails with {@code RUNNER_FAILED}.
   */
  private Map<String, List<String>> validate(
      Link link, String jobId, List<AssertionRecord> records, ReportContext context) {
    CompletableFuture<RunnerMessages.Validated> pending = link.expectValidated(jobId);
    if (pending.isDone()) {
      link.expectNothing();
      throw failed("the connection to the check runner was lost");
    }
    try {
      link.channel.send(
          RunnerMessages.validate(new RunnerMessages.Validate(jobId, context, records)));
    } catch (IOException e) {
      link.expectNothing();
      link.close();
      throw failed("the validate message could not be sent");
    }
    OfeEvent.RUNNER_VALIDATE_SENT.line().with("records", records.size()).log();
    Duration limit = capped(link.settings().timeout()).plus(resultGrace);
    RunnerMessages.Validated validated;
    try {
      validated = pending.get(Math.max(1, limit.toNanos()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      link.close(); // a late answer is never read
      throw failed("no validated answer within the check timeout plus 30 s");
    } catch (ExecutionException e) {
      throw failed("the connection to the check runner was lost or its answer was malformed");
    } catch (InterruptedException e) {
      link.close();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while the check runner validated records", e);
    } finally {
      link.expectNothing();
    }
    Map<String, List<String>> verdicts = new LinkedHashMap<>();
    for (RunnerMessages.Verdict verdict : validated.records()) {
      verdicts.put(verdict.id(), verdict.violations());
    }
    Set<String> sent = new HashSet<>();
    records.forEach(r -> sent.add(r.id()));
    if (!verdicts.keySet().equals(sent)) {
      OfeEvent.RUNNER_PROTOCOL_ERROR
          .line()
          .with("peer", "runner")
          .with("reason", "validated does not name exactly the records sent")
          .log();
      link.close();
      throw failed("the validated answer does not name exactly the records sent");
    }
    long rejected = verdicts.values().stream().filter(v -> !v.isEmpty()).count();
    OfeEvent.RUNNER_VALIDATED
        .line()
        .with("records", records.size())
        .with("rejected", rejected)
        .log();
    return verdicts;
  }

  /**
   * The {@code run} of a job, with its deadline from the runner's execution settings (PROJ-27
   * AC-4): {@code checkTimeout × ceil(statements / checkParallelism)} from now.
   */
  private RunnerMessages.Run message(
      ExecutionSettings runner,
      CheckSnapshot snapshot,
      List<CheckTask> tasks,
      String jobId,
      String requestId) {
    Path root = snapshot.root().toAbsolutePath().normalize();
    List<RunnerMessages.RunStatement> statements = new ArrayList<>();
    for (CheckTask task : tasks) {
      CheckStatement s = task.statement();
      statements.add(
          new RunnerMessages.RunStatement(
              s.recordId(),
              s.definition(),
              s.parameters(),
              s.configuration(),
              relative(task.outputDirectory())));
    }
    return new RunnerMessages.Run(
        jobId,
        requestId,
        deadline(clock.instant(), runner, tasks.size()),
        relative(root),
        snapshot.files(),
        statements);
  }

  /**
   * A job's deadline: {@code checkTimeout × ceil(statements / checkParallelism)} after {@code now}
   * (at least one round), at most {@link #MAX_WAIT}.
   *
   * @param now when the job is handed over
   * @param runner the runner's execution settings from its {@code hello}
   * @param statements the number of statements
   * @return the deadline
   */
  static Instant deadline(Instant now, ExecutionSettings runner, int statements) {
    int rounds = Math.max(1, (statements + runner.parallelism() - 1) / runner.parallelism());
    Duration span =
        MAX_WAIT.dividedBy(rounds).compareTo(runner.timeout()) < 0
            ? MAX_WAIT
            : runner.timeout().multipliedBy(rounds);
    return now.plus(span);
  }

  /** A wait capped at {@link #MAX_WAIT}, so that it fits in nanoseconds. */
  static Duration capped(Duration wait) {
    return wait.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : wait;
  }

  private String relative(Path path) {
    return jobVolume.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
  }

  /**
   * Waits for a ready runner and the job lock; returns holding the job lock. The wait for a ready
   * runner is limited to {@code wait} (AC-13); it starts again when the job reaches the front of
   * the line and finds no runner, so time spent behind another job does not count.
   */
  private Link acquire() {
    while (true) {
      Instant until = clock.instant().plus(wait);
      state.lock();
      try {
        while (usable() == null) {
          Duration left = Duration.between(clock.instant(), until);
          if (closed || left.isNegative() || left.isZero()) {
            OfeEvent.RUNNER_UNAVAILABLE.log();
            throw new AssessmentFailedException(
                OfeCode.RUNNER_UNAVAILABLE,
                "no ready check runner within " + wait + "; nothing was signed");
          }
          try {
            changed.awaitNanos(Math.min(left.toNanos(), RETRY_INTERVAL.toNanos()));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the check runner", e);
          }
        }
      } finally {
        state.unlock();
      }
      try {
        jobs.lockInterruptibly();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted while waiting for the check runner", e);
      }
      state.lock();
      try {
        Link link = usable();
        if (link != null) {
          return link;
        }
      } finally {
        state.unlock();
      }
      jobs.unlock();
    }
  }

  /** The ready link if it is still open; a closed one is dropped at once. Holds {@code state}. */
  private @Nullable Link usable() {
    Link link = ready;
    if (link != null && !link.isOpen()) {
      ready = null;
      changed.signalAll();
      return null;
    }
    return link;
  }

  /** Called when a link closes: a dead link is never handed to the next job (F-1). */
  private void dropped(Link link) {
    state.lock();
    try {
      if (ready == link) {
        ready = null;
        changed.signalAll();
      }
    } finally {
      state.unlock();
    }
  }

  /**
   * Sends the job and waits for its result.
   *
   * @return the raw outcomes, or {@code null} if the job could not be sent (it never reached the
   *     runner and may wait for the next one)
   */
  private @Nullable List<TimedOutcome> send(
      Link link, RunnerMessages.Run run, List<CheckTask> tasks) {
    String jobId = run.jobId();
    CompletableFuture<RunnerMessages.Result> pending = link.expect(jobId);
    if (pending.isDone()) {
      link.expectNothing();
      return null; // the link closed after it was handed out; nothing was sent
    }
    JobVolume.openToRunner(jobVolume.resolve(jobId));
    long sent = System.nanoTime();
    try {
      link.channel.send(RunnerMessages.run(run));
    } catch (IOException e) {
      link.expectNothing();
      link.close();
      OfeEvent.RUNNER_NOT_SENT.line().exception(e).log();
      return null;
    }
    OfeEvent.RUNNER_JOB_SENT.line().with("statements", tasks.size()).log();
    Duration left = Duration.between(clock.instant(), run.deadline().plus(resultGrace));
    RunnerMessages.Result result;
    try {
      result = pending.get(Math.max(1, left.toNanos()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      link.close(); // tells the runner to drop the job; a late result is never read
      throw failed("no result by the job's deadline plus 30 s");
    } catch (ExecutionException e) {
      throw failed("the connection to the check runner was lost");
    } catch (InterruptedException e) {
      link.close(); // the job is cancelled: the runner drops it
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while the check runner ran the job", e);
    } finally {
      link.expectNothing();
    }
    Duration waited = Duration.ofNanos(Math.max(0, System.nanoTime() - sent));
    List<TimedOutcome> outcomes = outcomes(result, tasks, waited, link.settings().timeout());
    long ignored = outcomes.stream().filter(o -> o.runTime() == null).count();
    OfeEvent.RUNNER_JOB_RESULT.line().with("runTimesIgnored", ignored).log();
    for (RunnerMessages.WorkerStart start :
        plausibleStarts(result.workerStarts(), tasks.size(), waited)) {
      // the runner's worker starts, logged here as well so the OFE's metrics see them (PROJ-20)
      OfeEvent.RUNNER_WORKER_STARTED
          .line()
          .with("source", start.source())
          .with("durationMs", start.durationMs())
          .log();
    }
    return outcomes;
  }

  private static AssessmentFailedException failed(String why) {
    OfeEvent.RUNNER_FAILED.line().with("reason", why).log();
    return new AssessmentFailedException(OfeCode.RUNNER_FAILED, why + "; nothing was signed");
  }

  /**
   * Maps each task to its raw outcome; missing entries are {@code noResult} (AC-8). A reported run
   * time is kept only if it is present, not negative and not longer than the time the OFE waited
   * for the result (PROJ-15 EC-5).
   *
   * @param result the runner's result
   * @param tasks the tasks sent
   * @param waited the time between sending {@code run} and receiving {@code result}
   * @param timeout the runner's {@code checkTimeout}, the timeout of a timed-out statement
   * @return one timed outcome per task
   */
  static List<TimedOutcome> outcomes(
      RunnerMessages.Result result, List<CheckTask> tasks, Duration waited, Duration timeout) {
    Map<String, RunnerMessages.ResultEntry> byId = new HashMap<>();
    for (RunnerMessages.ResultEntry entry : result.statements()) {
      byId.putIfAbsent(entry.id(), entry);
    }
    List<TimedOutcome> outcomes = new ArrayList<>();
    for (CheckTask task : tasks) {
      RunnerMessages.ResultEntry entry = byId.get(task.statement().recordId());
      outcomes.add(
          entry == null
              ? TimedOutcome.untimed(new LaunchOutcome.OutputInvalid(List.of(NO_RESULT_CODE)))
              : new TimedOutcome(outcome(entry, timeout), plausible(entry.runTimeMs(), waited)));
    }
    return outcomes;
  }

  /** A reported run time, or {@code null} if it is missing, negative or too long (EC-5). */
  static @Nullable Duration plausible(@Nullable Long runTimeMs, Duration waited) {
    if (runTimeMs == null || runTimeMs < 0) {
      return null;
    }
    Duration runTime = Duration.ofMillis(runTimeMs);
    return runTime.compareTo(waited) > 0 ? null : runTime;
  }

  /**
   * The reported worker starts the OFE records (PROJ-20 AC-16), treated as untrusted like the run
   * times (PROJ-15 EC-5): a start longer than the time the OFE waited is left out, a source is
   * counted once, and there are never more starts than tasks (each worker runs at least one).
   *
   * @param starts the reported starts
   * @param tasks the number of tasks sent
   * @param waited the time between sending {@code run} and receiving {@code result}
   * @return the plausible starts
   */
  static List<RunnerMessages.WorkerStart> plausibleStarts(
      List<RunnerMessages.WorkerStart> starts, int tasks, Duration waited) {
    Map<String, RunnerMessages.WorkerStart> bySource = new LinkedHashMap<>();
    for (RunnerMessages.WorkerStart start : starts) {
      if (bySource.size() < tasks
          && plausible(start.durationMs(), waited) != null
          && !bySource.containsKey(start.source())) {
        bySource.put(start.source(), start);
      }
    }
    return List.copyOf(bySource.values());
  }

  private static LaunchOutcome outcome(RunnerMessages.ResultEntry entry, Duration timeout) {
    if (entry.response() != null) {
      Validation<byte[]> bytes = Jcs.write(entry.response());
      if (!bytes.isValid()) {
        return new LaunchOutcome.OutputInvalid(List.of("INVALID_VALUE"));
      }
      LaunchOutcome read = Responses.read(bytes.value());
      Map<String, String> seals = entry.evidenceSha256();
      // protocol v4: every evidence file of a response is sealed (an absent member seals nothing)
      return read instanceof LaunchOutcome.Completed completed
          ? new LaunchOutcome.Completed(completed.result(), seals == null ? Map.of() : seals)
          : read;
    }
    return switch (Objects.requireNonNull(entry.status())) {
      case RunnerProtocol.CRASHED -> new LaunchOutcome.Failed("runner: crashed");
      case RunnerProtocol.TIMED_OUT -> new LaunchOutcome.TimedOut(timeout);
      default -> new LaunchOutcome.OutputInvalid(List.of(NO_RESULT_CODE));
    };
  }

  // ---------------------------------------------------------------------------------- connection

  private void linkLoop() {
    while (!closed) {
      SocketChannel connection;
      try {
        connection = SocketChannel.open(StandardProtocolFamily.UNIX);
        try {
          connection.connect(UnixDomainSocketAddress.of(socket));
        } catch (IOException e) {
          connection.close();
          throw e;
        }
      } catch (IOException e) {
        pause(RETRY_INTERVAL);
        continue;
      }
      Link link = new Link(new MessageChannel(connection));
      try {
        serve(link);
      } finally {
        link.close();
        setReady(null);
      }
    }
  }

  private void serve(Link link) {
    link.startReading();
    RunnerHello theirs;
    try {
      link.channel.send(RunnerMessages.hello(hello));
      theirs = link.hello.get(HELLO_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (IOException | ExecutionException | TimeoutException e) {
      OfeEvent.RUNNER_NOT_CONNECTED.log();
      pause(RETRY_INTERVAL);
      return;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    if (!theirs.matches(hello)) {
      mismatched = true;
      mismatch("runner", theirs, hello);
      link.close();
      pause(MISMATCH_RETRY_INTERVAL);
      return;
    }
    ExecutionSettings runner = theirs.settings();
    if (runner == null) {
      // a matching hello names this protocol version, whose reader requires the settings
      throw new IllegalStateException("a matching runner hello without execution settings");
    }
    mismatched = false;
    link.settings = runner;
    OfeEvent.RUNNER_CONNECTED
        .line()
        .with("registryDigest", hello.registryDigest())
        .with("parallelism", runner.parallelism())
        .with("timeoutSeconds", runner.timeout().toSeconds())
        .log();
    setReady(link);
    while (!closed && link.isOpen()) {
      pause(PING_INTERVAL);
      if (Duration.ofNanos(System.nanoTime() - link.lastHeard).compareTo(SILENCE_LIMIT) > 0) {
        OfeEvent.RUNNER_LOST.line().with("reason", "silent").log();
        return;
      }
      try {
        link.channel.send(RunnerMessages.ping());
      } catch (IOException e) {
        OfeEvent.RUNNER_LOST.line().with("reason", "disconnected").log();
        return;
      }
    }
    if (!closed) {
      OfeEvent.RUNNER_LOST.line().with("reason", "disconnected").log();
    }
  }

  /**
   * {@code runner.mismatch}: which parts of the other side's hello differ ({@code
   * RUNNER_MISMATCH}).
   *
   * @param peer the other side: {@code runner} or {@code ofe}
   * @param theirs the other side's hello
   * @param ours this side's hello
   */
  public static void mismatch(String peer, RunnerHello theirs, RunnerHello ours) {
    OfeEvent.RUNNER_MISMATCH
        .line()
        .with("peer", peer)
        .with("protocol", theirs.protocol())
        .with("protocolMatches", theirs.protocol().equals(ours.protocol()))
        .with("registryMatches", theirs.registryDigest().equals(ours.registryDigest()))
        .with(
            "checkConfigurationMatches",
            theirs.checkConfigurationDigest().equals(ours.checkConfigurationDigest()))
        .log();
  }

  private void setReady(@Nullable Link link) {
    state.lock();
    try {
      ready = link;
      changed.signalAll();
    } finally {
      state.unlock();
    }
  }

  private void pause(Duration duration) {
    try {
      Thread.sleep(duration);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      closed = true;
    }
  }

  /** Stops connecting and closes the connection; waiting and running jobs fail. */
  @Override
  public void close() {
    closed = true;
    state.lock();
    try {
      Link link = ready;
      if (link != null) {
        link.close();
      }
      changed.signalAll();
    } finally {
      state.unlock();
    }
    linker.interrupt();
    try {
      linker.join(Duration.ofSeconds(5));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** One connection and its reader. */
  private final class Link {

    final MessageChannel channel;
    final CompletableFuture<RunnerHello> hello = new CompletableFuture<>();
    private volatile @Nullable ExecutionSettings settings;
    volatile long lastHeard = System.nanoTime();
    private final ReentrantLock lock = new ReentrantLock();
    private final Object pongs = new Object();
    private long pongCount;
    private @Nullable String expectedJob;
    private @Nullable CompletableFuture<RunnerMessages.Result> pending;
    private @Nullable String expectedValidation;
    private @Nullable CompletableFuture<RunnerMessages.Validated> pendingValidation;
    private volatile boolean open = true;

    Link(MessageChannel channel) {
      this.channel = channel;
    }

    boolean isOpen() {
      return open;
    }

    /** The execution settings of the runner's matching {@code hello} (protocol v5). */
    ExecutionSettings settings() {
      ExecutionSettings current = settings;
      if (current == null) {
        throw new IllegalStateException("the runner's hello has not matched");
      }
      return current;
    }

    /** Sends a {@code ping} and waits for a {@code ping} that arrives after it. */
    boolean ping(Duration timeout) throws InterruptedException {
      long before;
      synchronized (pongs) {
        before = pongCount;
      }
      try {
        channel.send(RunnerMessages.ping());
      } catch (IOException e) {
        return false;
      }
      long deadline = System.nanoTime() + timeout.toNanos();
      synchronized (pongs) {
        while (pongCount == before && open) {
          long left = deadline - System.nanoTime();
          if (left <= 0) {
            return false;
          }
          TimeUnit.NANOSECONDS.timedWait(pongs, left);
        }
        return pongCount != before;
      }
    }

    private void pong() {
      synchronized (pongs) {
        pongCount++;
        pongs.notifyAll();
      }
    }

    void startReading() {
      Thread.ofVirtual().name("runner-reader").start(this::read);
    }

    CompletableFuture<RunnerMessages.Result> expect(String jobId) {
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Result> future = new CompletableFuture<>();
        if (!open) {
          future.completeExceptionally(new IOException("closed"));
        }
        expectedJob = jobId;
        pending = future;
        return future;
      } finally {
        lock.unlock();
      }
    }

    CompletableFuture<RunnerMessages.Validated> expectValidated(String jobId) {
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Validated> future = new CompletableFuture<>();
        if (!open) {
          future.completeExceptionally(new IOException("closed"));
        }
        expectedValidation = jobId;
        pendingValidation = future;
        return future;
      } finally {
        lock.unlock();
      }
    }

    void expectNothing() {
      lock.lock();
      try {
        expectedJob = null;
        pending = null;
        expectedValidation = null;
        pendingValidation = null;
      } finally {
        lock.unlock();
      }
    }

    private void read() {
      try {
        while (true) {
          JsonObject message = channel.read();
          lastHeard = System.nanoTime();
          switch (RunnerMessages.type(message)) {
            case RunnerProtocol.HELLO -> {
              if (!hello.complete(RunnerMessages.readRunnerHello(message))) {
                throw new MessageChannel.ProtocolException("a second hello");
              }
            }
            case RunnerProtocol.PING -> {
              RunnerMessages.readPing(message);
              pong();
            }
            case RunnerProtocol.RESULT -> deliver(RunnerMessages.readResult(message));
            case RunnerProtocol.VALIDATED -> deliver(RunnerMessages.readValidated(message));
            default -> throw new MessageChannel.ProtocolException("unexpected message type");
          }
        }
      } catch (MessageChannel.ProtocolException e) {
        OfeEvent.RUNNER_PROTOCOL_ERROR
            .line()
            .with("peer", "runner")
            .with("reason", String.valueOf(e.getMessage()))
            .log();
        fail(e);
      } catch (IOException e) {
        fail(e);
      }
    }

    private void deliver(RunnerMessages.Result result) {
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Result> future = pending;
        if (future != null && result.jobId().equals(expectedJob)) {
          future.complete(result);
        } else {
          OfeEvent.RUNNER_RESULT_IGNORED.line().with("resultJobId", result.jobId()).log();
        }
      } finally {
        lock.unlock();
      }
    }

    private void deliver(RunnerMessages.Validated validated) {
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Validated> future = pendingValidation;
        if (future != null && validated.jobId().equals(expectedValidation)) {
          future.complete(validated);
        } else {
          OfeEvent.RUNNER_RESULT_IGNORED.line().with("resultJobId", validated.jobId()).log();
        }
      } finally {
        lock.unlock();
      }
    }

    private void fail(IOException cause) {
      close();
      hello.completeExceptionally(cause);
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Result> future = pending;
        if (future != null) {
          future.completeExceptionally(cause);
        }
        CompletableFuture<RunnerMessages.Validated> validation = pendingValidation;
        if (validation != null) {
          validation.completeExceptionally(cause);
        }
      } finally {
        lock.unlock();
      }
    }

    void close() {
      open = false;
      synchronized (pongs) {
        pongs.notifyAll();
      }
      channel.close();
      dropped(this);
      lock.lock();
      try {
        CompletableFuture<RunnerMessages.Result> future = pending;
        if (future != null) {
          future.completeExceptionally(new IOException("closed"));
        }
        CompletableFuture<RunnerMessages.Validated> validation = pendingValidation;
        if (validation != null) {
          validation.completeExceptionally(new IOException("closed"));
        }
      } finally {
        lock.unlock();
      }
    }
  }
}
