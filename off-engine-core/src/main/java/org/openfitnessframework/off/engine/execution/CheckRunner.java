package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.AssertionRecord;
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

  /**
   * Opens one job (PROJ-19): its checks run once with {@link Job#run}, then records may be judged
   * by {@code DefinitionPlugin}s that are not loaded in this process ({@link Job#validate}); no
   * other job uses the runner in between. The default runs the checks with {@link #run} and has no
   * remote {@code DefinitionPlugin}s.
   *
   * @return the job; close it when the report is built
   */
  default Job job() {
    CheckRunner runner = this;
    return new Job() {
      @Override
      public List<TimedOutcome> run(
          CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory) {
        return runner.run(snapshot, tasks, workDirectory);
      }

      @Override
      public Map<String, List<String>> validate(
          List<AssertionRecord> records, ReportContext context) {
        throw new IllegalStateException(
            "the DefinitionPlugins of these records are not loaded and there is no check runner");
      }

      @Override
      public void close() {
        // nothing is held
      }
    };
  }

  /** One job of a {@link CheckRunner}, from running its checks to the end of its report. */
  interface Job extends AutoCloseable {

    /**
     * Runs the checks of the tasks, as {@link CheckRunner#run}.
     *
     * @param snapshot the snapshot the checks read
     * @param tasks the statements with a registered check, never empty
     * @param workDirectory the call's work directory
     * @return one raw outcome per task, in task order
     */
    List<TimedOutcome> run(CheckSnapshot snapshot, List<CheckTask> tasks, Path workDirectory);

    /**
     * Judges records with the {@code DefinitionPlugin}s of their plug-in checks where those run
     * (PROJ-19 AC-10): the check runner's {@code validate}.
     *
     * @param records the records, never empty, ids unique
     * @param context the report's subject, assessment and evidence items
     * @return for every record id, the violation codes (empty when accepted)
     * @throws org.openfitnessframework.off.engine.AssessmentFailedException with {@code
     *     RUNNER_FAILED} if the runner fails, answers too late or answers wrongly; then no report
     *     may be issued
     */
    Map<String, List<String>> validate(List<AssertionRecord> records, ReportContext context);

    /** Releases the runner for the next job. */
    @Override
    void close();
  }
}
