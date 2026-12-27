package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.TimedOutcome;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * Runs checks in this process (PROJ-6, PROJ-11): Java plug-ins on their own daemon threads,
 * external checks through their launcher, in parallel up to the configured limit.
 *
 * <p>Each statement gets a deadline of now plus the configured timeout (for an external check the
 * smaller of its declared timeout and the configured one), and never later than the deadline of the
 * whole call when one is given (the check runner's job deadline, PROJ-14). A Java check that is
 * still running at its deadline is interrupted and abandoned; its late result is ignored.
 *
 * <p>This is the runner of {@code ofe assess}, of {@code ofe serve} with {@code
 * checks.runner=local}, and the runner the check runner ({@code ofe runner}) uses inside its own
 * process.
 */
public final class LocalChecks implements CheckRunner {

  private final CheckRegistry registry;
  private final ExecutionSettings settings;
  private final Clock clock;
  private final ArtifactAccess artifacts;

  /**
   * Creates the runner.
   *
   * @param registry the registered checks
   * @param settings parallelism and timeout
   * @param clock the clock for deadlines
   * @param artifacts the read-only artifact access every check gets in its context
   */
  public LocalChecks(
      CheckRegistry registry, ExecutionSettings settings, Clock clock, ArtifactAccess artifacts) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
  }

  /**
   * The execution settings the checks run with.
   *
   * @return parallelism and timeout
   */
  public ExecutionSettings settings() {
    return settings;
  }

  /** {@code <work directory>/statement-<index>}. */
  @Override
  public Path outputDirectory(Path workDirectory, int index, CheckStatement statement) {
    return workDirectory.resolve("statement-" + index);
  }

  /** The private directory of an external check is {@code <work directory>/external-<index>}. */
  @Override
  public List<TimedOutcome> run(CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory) {
    return run(snapshot, tasks, workDirectory, null);
  }

  /**
   * Runs the checks of the tasks.
   *
   * @param snapshot the snapshot the checks read
   * @param tasks the tasks, in statement order
   * @param privateRoot an existing, writable directory below which each external check gets its
   *     private directory {@code external-<index>} (deleted when the check ends)
   * @param deadline the deadline of the whole call, or {@code null} for none; a statement that
   *     would run past it gets it as its own deadline, and one that has not started by then times
   *     out
   * @return one raw outcome per task with its measured run time, in task order
   */
  public List<TimedOutcome> run(
      CheckSnapshot snapshot, List<CheckTask> tasks, Path privateRoot, @Nullable Instant deadline) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(privateRoot, "privateRoot");
    List<CheckTask> copy = List.copyOf(tasks);
    if (copy.isEmpty()) {
      return List.of();
    }
    int threads = Math.min(settings.parallelism(), copy.size());
    AtomicInteger counter = new AtomicInteger();
    ExecutorService supervisors =
        Executors.newFixedThreadPool(
            threads,
            runnable -> {
              Thread thread =
                  new Thread(runnable, "ofe-check-supervisor-" + counter.incrementAndGet());
              thread.setDaemon(true);
              return thread;
            });
    try {
      List<Future<TimedOutcome>> futures = new ArrayList<>();
      for (CheckTask task : copy) {
        futures.add(
            supervisors.submit(
                LogContext.wrap(() -> timed(task, snapshot, privateRoot, deadline))));
      }
      List<TimedOutcome> outcomes = new ArrayList<>();
      for (Future<TimedOutcome> future : futures) {
        outcomes.add(await(future));
      }
      return List.copyOf(outcomes);
    } finally {
      supervisors.shutdownNow();
    }
  }

  private static TimedOutcome await(Future<TimedOutcome> future) {
    try {
      return future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while executing checks", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("check supervisor failed", e.getCause());
    }
  }

  /**
   * The timeout of one statement's check without a call deadline: the configured timeout, for an
   * external check the smaller of its declared timeout and the configured one.
   *
   * @param check the registered check
   * @return the timeout
   */
  Duration timeout(RegisteredCheck check) {
    return check.check() instanceof ExternalCheck external
        ? external.effectiveTimeout(settings.timeout())
        : settings.timeout();
  }

  /**
   * Runs one statement in this process and measures how long it took (the check runner launches
   * external checks this way between its workers, PROJ-20).
   *
   * @param task the task
   * @param snapshot the snapshot
   * @param privateRoot the existing directory for the private directory of an external check
   * @param deadline the deadline of the whole call, or {@code null}
   * @return the raw outcome with its run time
   */
  public TimedOutcome runTask(
      CheckTask task, CheckSnapshot snapshot, Path privateRoot, @Nullable Instant deadline) {
    return timed(task, snapshot, privateRoot, deadline);
  }

  /** Runs one statement and measures how long it took, on a monotonic clock. */
  private TimedOutcome timed(
      CheckTask task, CheckSnapshot snapshot, Path privateRoot, @Nullable Instant callDeadline) {
    long start = System.nanoTime();
    LaunchOutcome outcome = run(task, snapshot, privateRoot, callDeadline);
    return new TimedOutcome(outcome, Duration.ofNanos(Math.max(0, System.nanoTime() - start)));
  }

  private LaunchOutcome run(
      CheckTask task, CheckSnapshot snapshot, Path privateRoot, @Nullable Instant callDeadline) {
    CheckStatement statement = task.statement();
    RegisteredCheck check = registry.find(statement.definition()).orElse(null);
    AssertionDefinition definition = registry.definition(statement.definition()).orElse(null);
    if (check == null || definition == null) {
      return new LaunchOutcome.Failed("no check for the definition");
    }
    Instant now = clock.instant();
    Instant deadline = now.plus(timeout(check));
    if (callDeadline != null && callDeadline.isBefore(deadline)) {
      deadline = callDeadline;
    }
    Duration timeout = Duration.between(now, deadline);
    if (timeout.isNegative() || timeout.isZero()) {
      return new LaunchOutcome.TimedOut();
    }
    CheckContext context =
        new CheckContext(
            snapshot.root(),
            snapshot.files(),
            statement.parameters(),
            statement.definition(),
            definition,
            statement.configuration(),
            task.outputDirectory(),
            deadline,
            artifacts);
    if (check.check() instanceof ExternalCheck external) {
      return external.launch(context, timeout, privateRoot.resolve("external-" + task.index()));
    }
    CompletableFuture<@Nullable CheckResult> outcome = new CompletableFuture<>();
    Thread worker = null;
    CheckResult result;
    try {
      worker =
          new Thread(
              LogContext.wrap(() -> {
                try {
                  outcome.complete(check.check().execute(context));
                } catch (Throwable t) {
                  outcome.completeExceptionally(t);
                }
              }),
              "ofe-check-" + task.index());
      worker.setDaemon(true);
      worker.start();
      try {
        result = outcome.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        worker.interrupt();
        return new LaunchOutcome.TimedOut();
      }
    } catch (ExecutionException e) {
      Throwable cause = e.getCause() == null ? e : e.getCause();
      return new LaunchOutcome.Failed(cause.getClass().getName());
    } catch (InterruptedException e) {
      // the assessment is cancelled (e.g. a job of the HTTP service): stop the check as well
      if (worker != null) {
        worker.interrupt();
      }
      Thread.currentThread().interrupt();
      return new LaunchOutcome.Failed(e.getClass().getName());
    } catch (RuntimeException | OutOfMemoryError e) {
      // the worker thread could not be started
      return new LaunchOutcome.Failed(e.getClass().getName());
    }
    return result == null
        ? new LaunchOutcome.Failed(NO_RESULT)
        : new LaunchOutcome.Completed(result);
  }

  /** The cause of a Java check that returned {@code null}. */
  public static final String NO_RESULT = "no result";
}
