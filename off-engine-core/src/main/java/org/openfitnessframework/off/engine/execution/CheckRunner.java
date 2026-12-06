package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.util.List;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.TimedOutcome;

/**
 * Where the checks of one call run (PROJ-14): in the engine's process ({@link LocalChecks}) or in
 * the check runner ({@code RemoteChecks}). A runner only runs checks and reports their raw
 * outcomes; the {@link CheckExecutor} judges every outcome (validation, failure mapping, evidence
 * checks) the same way, wherever it came from.
 */
public interface CheckRunner {

  /**
   * The output directory of one statement inside the call's work directory; the executor creates it
   * (and its parents) before {@link #run} is called.
   *
   * @param workDirectory the call's work directory (for the HTTP service the job directory)
   * @param index the statement's index
   * @param statement the statement
   * @return the output directory
   */
  Path outputDirectory(Path workDirectory, int index, CheckStatement statement);

  /**
   * Runs the checks of the tasks.
   *
   * @param snapshot the snapshot the checks read
   * @param tasks the statements with a registered check, in statement order, never empty
   * @param workDirectory the call's work directory
   * @return one raw outcome per task, in task order: {@link LaunchOutcome.Completed} with the
   *     check's unvalidated result, {@link LaunchOutcome.Failed}, {@link LaunchOutcome.TimedOut} or
   *     {@link LaunchOutcome.OutputInvalid}, each with the check's run time when it is known
   * @throws org.openfitnessframework.off.engine.AssessmentFailedException if the checks could not
   *     run at all ({@code RUNNER_UNAVAILABLE}, {@code RUNNER_FAILED}); then no report may be
   *     issued
   */
  List<TimedOutcome> run(CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory);
}
