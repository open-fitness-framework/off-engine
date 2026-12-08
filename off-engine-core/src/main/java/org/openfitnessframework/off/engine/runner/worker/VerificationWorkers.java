package org.openfitnessframework.off.engine.runner.worker;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.CheckSource;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.runner.JobVolume;

/**
 * The manifest consistency check of PROJ-19 at the check runner's startup, run in short-lived
 * verification workers (PROJ-20 AC-3): one worker per plug-in JAR, one after the other, loads the
 * JAR's classes from the registered bytes, compares them with the manifest and exits. Its problems
 * ({@code PLUGIN_MANIFEST_MISMATCH}, {@code PLUGIN_LOAD_FAILED}, {@code INVALID_CHECK}, …) are the
 * ones the runner reported before it ran workers; the long-lived runner never loads a plug-in
 * class.
 */
public final class VerificationWorkers {

  private VerificationWorkers() {}

  /**
   * Verifies every registered JAR.
   *
   * @param registry the runner's registry (from manifests only)
   * @param jars the registered JAR bytes
   * @param settings how workers start
   * @param root an existing directory for the workers' private directories
   * @return every problem, empty when all JARs match; with problems the runner must not start
   */
  public static List<Problem> verify(
      CheckRegistry registry, PluginBytes jars, WorkerSettings settings, Path root) {
    List<Problem> problems = new ArrayList<>();
    long started = System.nanoTime();
    int n = 0;
    for (String fileName : jars.fileNames()) {
      n++;
      String source = CheckSource.plugin(fileName).toString();
      WorkerJob job =
          new WorkerJob(
              "verify-" + n,
              registry,
              jars,
              settings,
              ExecutionSettings.defaults(),
              new LocalChecks(
                  registry,
                  ExecutionSettings.defaults(),
                  Clock.systemUTC(),
                  ArtifactDirectories.none().artifactAccess()),
              Clock.systemUTC(),
              List.of(),
              root.resolve("verify-" + n),
              WorkerMessages.VERIFY);
      try {
        job.startSources(List.of(source), null);
        List<Problem> found = job.loadProblems(source);
        if (found == null) {
          problems.add(
              new Problem(
                  OfeCode.PLUGIN_LOAD_FAILED,
                  source,
                  "the verification worker ended before it compared the classes with the manifest"
                      + " (a static initialiser that ends the process?)"));
        } else {
          problems.addAll(found);
        }
      } catch (IOException e) {
        problems.add(
            new Problem(
                OfeCode.PLUGIN_LOAD_FAILED,
                source,
                "the verification worker could not be started or was not ready within "
                    + settings.readyLimit().toSeconds()
                    + " s"));
      } finally {
        job.stop();
        JobVolume.delete(root.resolve("verify-" + n));
      }
    }
    if (!problems.isEmpty()) {
      return List.copyOf(problems);
    }
    OfeEvent.RUNNER_PLUGINS_VERIFIED
        .line()
        .with("jars", n)
        .with("durationMs", Duration.ofNanos(System.nanoTime() - started).toMillis())
        .log();
    return List.of();
  }
}
