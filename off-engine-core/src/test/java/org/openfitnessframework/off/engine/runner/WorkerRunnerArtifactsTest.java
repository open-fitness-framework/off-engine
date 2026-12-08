package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.runner.worker.PluginBytes;
import org.openfitnessframework.off.engine.runner.worker.WorkerChecks;
import org.openfitnessframework.off.engine.runner.worker.WorkerTesting;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks.Artifacts;

/**
 * PROJ-24 in the check runner (AC-10, AC-12, AC-13): the OFE, the runner over the real socket with
 * its own artifact directories, the Java twin in a fresh worker JVM and the v2 test check launched
 * by the runner. The records equal those of a local run (the CLI).
 */
@EnabledOnOs(OS.LINUX)
@SuppressWarnings("NullAway") // records of known kinds
class WorkerRunnerArtifactsTest {

  private static final ExecutionSettings SETTINGS =
      new ExecutionSettings(2, Duration.ofSeconds(30));

  @TempDir static Path shared;
  private static Artifacts artifacts;

  @TempDir Path volume;
  @TempDir Path privateRoot;
  @TempDir Path workers;
  @TempDir Path checksDirectory;

  private RunnerFixture fixture;
  private WorkerChecks checks;

  @BeforeAll
  static void artifactDirectory() throws IOException {
    artifacts = ArtifactReaderChecks.artifacts(shared.resolve("artifacts"));
  }

  @AfterEach
  void tearDown() {
    if (fixture != null) {
      fixture.close();
    }
    if (checks != null) {
      checks.close();
    }
  }

  private static CheckStatement statement(String id, ArtifactReaderChecks.Artifacts a, boolean v2) {
    var d = v2 ? ArtifactReaderChecks.V2 : ArtifactReaderChecks.JAVA;
    return new CheckStatement(id, d.definition().kind(), d.ref(), a.parameters(), null);
  }

  @Test
  void theRunnerCopiesFromItsOwnDirectoriesAndGivesTheSameRecordsAsTheCli() throws Exception {
    ArtifactReaderChecks.v2Check(checksDirectory);
    ExternalCheck external =
        ExternalChecks.load(checksDirectory, LaunchSettings.defaults()).value().get(0);
    fixture =
        new RunnerFixture(
            volume,
            privateRoot,
            SETTINGS,
            List.of(external),
            new ArtifactReaderChecks.JavaReader());
    ArtifactDirectories directories =
        ArtifactDirectories.open(List.of(artifacts.directory()), "test").value();
    checks =
        new WorkerChecks(
            fixture.registry,
            PluginBytes.none(),
            WorkerTesting.settings(),
            SETTINGS,
            Clock.systemUTC(),
            directories,
            workers,
            () -> RunnerHost.wipe(privateRoot, java.util.Set.of()));
    RunnerServer.start(volume, fixture.registry, checks, fixture.hello, privateRoot, null);
    RemoteChecks remote = fixture.remote();
    RunnerFixture.await(remote::isReady, Duration.ofSeconds(10));

    // the OFE side has no artifact access at all: everything comes from the runner (AC-10)
    List<StatementResult> inRunner =
        fixture.run(
            remote,
            fixture.job(),
            statement("v2", artifacts, true),
            statement("java", artifacts, false));
    JsonObject v2 = inRunner.get(0).record().details();
    JsonObject java = inRunner.get(1).record().details();
    assertThat(inRunner.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(inRunner.get(1).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(v2.get("hasArtifacts")).hasValue(JsonBoolean.TRUE);
    List<Map<String, Object>> reported = ArtifactReaderChecks.reported(v2);
    // AC-12 in the runner: available with the right digest, the three failure cases not
    // available, both references under * listed, each once
    assertThat(reported).hasSize(7);
    assertThat(reported)
        .filteredOn(m -> Boolean.TRUE.equals(m.get("available")))
        .extracting(m -> (String) m.get("id"))
        .containsExactlyInAnyOrderElementsOf(
            artifacts.available().stream().map(r -> r.id()).toList());
    assertThat(reported)
        .filteredOn(m -> Boolean.TRUE.equals(m.get("available")))
        .allSatisfy(m -> assertThat(m.get("sha256")).isEqualTo(m.get("digest")));
    // AC-13 in the runner: the Java check in its worker sees the same
    assertThat(ArtifactReaderChecks.reported(java)).isEqualTo(reported);

    // AC-10: the same records as in the CLI (a local run with the same directories)
    Path local = Files.createDirectories(privateRoot.resolve("local"));
    Validation<List<StatementResult>> locally =
        new CheckExecutor(
                fixture.registry, SETTINGS, Clock.systemUTC(), directories.artifactAccess())
            .execute(
                RunnerFixture.snapshot(fixture.localJob(local)),
                List.of(statement("v2", artifacts, true), statement("java", artifacts, false)),
                local);
    assertThat(locally.isValid()).as("%s", locally).isTrue();
    for (int i = 0; i < 2; i++) {
      assertThat(locally.value().get(i).record().details())
          .isEqualTo(inRunner.get(i).record().details());
      assertThat(locally.value().get(i).record().result())
          .isEqualTo(inRunner.get(i).record().result());
      assertThat(locally.value().get(i).record().limitations())
          .isEqualTo(inRunner.get(i).record().limitations());
    }
  }
}
