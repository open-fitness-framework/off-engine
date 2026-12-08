package org.openfitnessframework.off.engine.runner.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;

/** PROJ-20: the worker pool between jobs. */
class WorkerChecksTest {

  @TempDir Path temp;

  @Test
  void withoutAJobThereIsNothingToKeepAndEndingWipes() {
    AtomicInteger wipes = new AtomicInteger();
    WorkerChecks checks =
        new WorkerChecks(
            CheckRegistry.load(List.of(), null).value(),
            PluginBytes.none(),
            WorkerTesting.settings(),
            new ExecutionSettings(1, Duration.ofSeconds(1)),
            Clock.systemUTC(),
            ArtifactDirectories.none(),
            temp,
            wipes::incrementAndGet);
    assertThat(checks.keepsJob()).isFalse();
    assertThat(checks.workerStarts()).isEmpty();
    assertThat(checks.workerPids()).isEmpty();
    checks.endJob();
    checks.close();
    assertThat(wipes.get()).isEqualTo(2);
  }
}
