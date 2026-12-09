package org.openfitnessframework.off.engine.runner.worker;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.runner.JobChecks;
import org.openfitnessframework.off.engine.runner.internal.ProcessTree;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * The check runner's {@link JobChecks} with fresh workers per job (PROJ-20): each job gets its own
 * {@link WorkerJob}; {@link #endJob} stops its workers, ends every process the runner gained during
 * the job (in the container the runner is PID 1, so orphans of a worker become its children),
 * deletes the private directories and wipes the runner's writable locations, so nothing a check
 * wrote survives into the next job (AC-2, AC-6, AC-7, EC-5).
 */
public final class WorkerChecks implements JobChecks {

  private final CheckRegistry registry;
  private final PluginBytes jars;
  private final WorkerSettings settings;
  private final ExecutionSettings execution;
  private final Clock clock;
  private final ArtifactDirectories artifacts;
  private final LocalChecks external;
  private final Path workerRoot;
  private final Runnable wipe;
  private @Nullable WorkerJob current;
  private Set<Long> before = Set.of();

  /**
   * Creates the worker pool.
   *
   * @param registry the runner's registry (from manifests only)
   * @param jars the registered JAR bytes
   * @param settings how workers start
   * @param execution parallelism and timeout
   * @param clock the clock for deadlines
   * @param artifacts the artifact directories checks read through their context
   * @param workerRoot the existing directory below which each job's workers get their private
   *     directories
   * @param wipe deletes whatever a job left in the runner's own writable locations; runs after the
   *     workers of every job are gone
   */
  public WorkerChecks(
      CheckRegistry registry,
      PluginBytes jars,
      WorkerSettings settings,
      ExecutionSettings execution,
      Clock clock,
      ArtifactDirectories artifacts,
      Path workerRoot,
      Runnable wipe) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.jars = Objects.requireNonNull(jars, "jars");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.execution = Objects.requireNonNull(execution, "execution");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
    this.workerRoot = Objects.requireNonNull(workerRoot, "workerRoot");
    this.wipe = Objects.requireNonNull(wipe, "wipe");
    this.external = new LocalChecks(registry, execution, clock, artifacts.artifactAccess());
  }

  @Override
  public synchronized List<RunnerMessages.ResultEntry> run(
      String jobId,
      CheckSnapshot snapshot,
      List<CheckTask> tasks,
      Path privateDirectory,
      Instant deadline)
      throws IOException {
    if (current != null) {
      // normally ended by the server already; the wipe runs only then, never during this run,
      // whose private directory below the state directory exists already
      endJob();
    }
    before = descendants();
    long started = System.nanoTime();
    WorkerJob job =
        new WorkerJob(
            jobId,
            registry,
            jars,
            settings,
            execution,
            external,
            clock,
            artifacts.directories(),
            workerRoot.resolve("w-" + jobId),
            WorkerMessages.JOB);
    current = job;
    try {
      job.start(tasks, snapshot);
    } catch (IOException | RuntimeException e) {
      endJob(); // AC-12: the job fails, its other workers are stopped
      throw e;
    }
    // the workers' start never counts against a statement's timeout (AC-16); the job deadline
    // moves with it, at most so far that the result still arrives within the OFE's grace
    Duration startup = Duration.ofNanos(System.nanoTime() - started);
    Duration shift =
        startup.compareTo(WorkerJob.MAX_DEADLINE_SHIFT) > 0
            ? WorkerJob.MAX_DEADLINE_SHIFT
            : startup;
    List<RunnerMessages.ResultEntry> entries =
        job.execute(snapshot, tasks, privateDirectory, deadline.plus(shift));
    job.stopUnneeded();
    return entries;
  }

  @Override
  public synchronized List<RunnerMessages.Verdict> validate(
      List<AssertionRecord> records, ReportContext context) {
    WorkerJob job = current;
    if (job == null) {
      List<RunnerMessages.Verdict> verdicts = new ArrayList<>();
      for (AssertionRecord record : records) {
        verdicts.add(
            new RunnerMessages.Verdict(
                record.id(), List.of(OfeCode.DEFINITION_PLUGIN_FAILED.name())));
      }
      return verdicts;
    }
    return job.validate(records, context);
  }

  @Override
  public synchronized List<RunnerMessages.WorkerStart> workerStarts() {
    WorkerJob job = current;
    return job == null ? List.of() : job.starts();
  }

  @Override
  public ExecutionSettings settings() {
    return execution;
  }

  @Override
  public synchronized boolean keepsJob() {
    WorkerJob job = current;
    return job != null && job.hasDefinitionPlugins();
  }

  @Override
  public synchronized void endJob() {
    WorkerJob job = current;
    current = null;
    if (job != null) {
      job.stop();
    }
    reap(before);
    wipe.run();
  }

  /**
   * The pids of the current job's workers (tests).
   *
   * @return the pids; empty between jobs
   */
  public synchronized List<Long> workerPids() {
    WorkerJob job = current;
    return job == null ? List.of() : job.pids();
  }

  @Override
  public void close() {
    endJob();
  }

  private static Set<Long> descendants() {
    return ProcessHandle.current()
        .descendants()
        .map(ProcessHandle::pid)
        .collect(Collectors.toUnmodifiableSet());
  }

  /** Ends every descendant of the runner that appeared during the job (EC-5). */
  private static void reap(Set<Long> before) {
    List<ProcessHandle> left =
        ProcessHandle.current().descendants().filter(p -> !before.contains(p.pid())).toList();
    if (left.isEmpty()) {
      return;
    }
    left.forEach(ProcessHandle::destroy);
    long until = System.nanoTime() + ProcessTree.GRACE.toNanos();
    while (System.nanoTime() < until && left.stream().anyMatch(ProcessHandle::isAlive)) {
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
    left.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
  }
}
