package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * Where the check runner runs the checks of its jobs (PROJ-20): in fresh worker processes per job
 * ({@code ofe runner}), or in its own process (protocol tests). The {@link RunnerServer} calls it
 * for one job at a time: {@link #run}, optionally {@link #validate}, then {@link #endJob} before
 * the next job.
 */
public interface JobChecks extends AutoCloseable {

  /**
   * Runs the checks of one job.
   *
   * @param jobId the job id
   * @param snapshot the snapshot the checks read
   * @param tasks the statements, in statement order
   * @param privateDirectory an existing, writable directory of this job only, deleted after the job
   * @param deadline the job's deadline
   * @return one {@code result} entry per task, in task order, with sealed evidence (protocol v4)
   * @throws IOException if the job cannot run at all (a worker that cannot be started or is not
   *     ready in time, PROJ-20 AC-12): the job then fails without a result
   */
  List<RunnerMessages.ResultEntry> run(
      String jobId,
      CheckSnapshot snapshot,
      List<CheckTask> tasks,
      Path privateDirectory,
      Instant deadline)
      throws IOException;

  /**
   * The execution settings this runner runs its jobs with: the {@code checkParallelism} and {@code
   * checkTimeout} it announces in its {@code hello} (runner protocol v5, PROJ-27 AC-1).
   *
   * @return the settings
   */
  ExecutionSettings settings();

  /**
   * Judges the records of a {@code validate} of the last job with the plug-ins' {@code
   * DefinitionPlugin}s.
   *
   * @param records the records
   * @param context the report's subject, assessment and evidence items
   * @return one verdict per record, in record order
   */
  List<RunnerMessages.Verdict> validate(List<AssertionRecord> records, ReportContext context);

  /**
   * The start times of the worker processes of the last {@link #run}, sent with its {@code result}
   * (PROJ-20 AC-16).
   *
   * @return the starts; empty when the checks run in this process
   */
  default List<RunnerMessages.WorkerStart> workerStarts() {
    return List.of();
  }

  /**
   * Whether the last job may still get a {@code validate} that needs something of it (a worker with
   * {@code DefinitionPlugin}s); if not, {@link #endJob} may run right after the result.
   *
   * @return {@code true} if the job is kept for a {@code validate}
   */
  boolean keepsJob();

  /**
   * Ends the last job: every process of it is gone and its private directories are deleted (PROJ-20
   * AC-2). Called before the next job, after {@code validated}, and when the OFE goes away.
   */
  void endJob();

  /** Ends the last job and releases everything. */
  @Override
  void close();
}
