package org.openfitnessframework.off.engine.runner;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.DefinitionPluginPass;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * Runs a job's checks inside the runner's own process with {@link LocalChecks}, as the runner did
 * before PROJ-20. {@code ofe runner} never uses it (its checks run in workers); it keeps the
 * protocol tests independent of worker processes. The evidence is sealed all the same.
 */
public final class InProcessChecks implements JobChecks {

  private final CheckRegistry registry;
  private final LocalChecks checks;

  /**
   * Creates the in-process checks.
   *
   * @param registry the registry with loaded plug-in classes
   * @param checks the local check runner of that registry
   */
  public InProcessChecks(CheckRegistry registry, LocalChecks checks) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.checks = Objects.requireNonNull(checks, "checks");
  }

  @Override
  public List<RunnerMessages.ResultEntry> run(
      String jobId,
      CheckSnapshot snapshot,
      List<CheckTask> tasks,
      Path privateDirectory,
      Instant deadline) {
    List<TimedOutcome> outcomes = checks.run(snapshot, tasks, privateDirectory, deadline);
    List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
    for (int i = 0; i < tasks.size(); i++) {
      CheckTask task = tasks.get(i);
      entries.add(
          RunnerServer.sealedEntry(
              task.statement().recordId(), outcomes.get(i), task.outputDirectory()));
    }
    return entries;
  }

  @Override
  public List<RunnerMessages.Verdict> validate(
      List<AssertionRecord> records, ReportContext context) {
    List<RunnerMessages.Verdict> verdicts = new ArrayList<>();
    for (AssertionRecord record : records) {
      String checkId = registry.find(record.definition()).map(RegisteredCheck::id).orElse("?");
      verdicts.add(
          new RunnerMessages.Verdict(
              record.id(),
              DefinitionPluginPass.judge(
                  registry.definitionsWithPlugins(), record, context, checkId)));
    }
    return verdicts;
  }

  @Override
  public ExecutionSettings settings() {
    return checks.settings();
  }

  @Override
  public boolean keepsJob() {
    return false;
  }

  @Override
  public void endJob() {
    // nothing outlives a job here
  }

  @Override
  public void close() {
    // nothing is held
  }
}
