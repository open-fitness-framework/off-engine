package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerServer;
import tools.jackson.databind.JsonNode;

/** The service with {@code checks.runner=remote} (PROJ-14 AC-1, AC-3, AC-12, AC-13, EC-4). */
@SuppressWarnings("NullAway") // runner and remote are set by the test that uses them
class RemoteRunnerServiceTest {

  @TempDir Path root;
  @TempDir Path runnerTemp;
  private ServerFixture fixture;
  private @Nullable RemoteChecks remote;
  private @Nullable RunnerServer runner;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    Files.createDirectories(root.resolve("jobs"));
  }

  @AfterEach
  void tearDown() throws IOException {
    fixture.close();
    if (runner != null) {
      runner.close();
    }
    if (remote != null) {
      remote.close();
    }
  }

  private static ServiceSettings settings(Duration wait) {
    return new ServiceSettings(
        "127.0.0.1",
        null,
        null,
        ServiceSettings.RUNNER_REMOTE,
        10,
        2,
        10,
        Duration.ofHours(1),
        Duration.ZERO,
        wait);
  }

  private AssessmentSetup start(Duration wait) {
    AssessmentSetup setup = fixture.assessmentSetup();
    RunnerHello hello = RunnerHello.of(setup.registry(), setup.checkConfiguration());
    remote =
        RemoteChecks.start(root.resolve("jobs"), hello, setup.execution(), wait, Clock.systemUTC());
    fixture.startRemote(settings(wait), setup, remote);
    return setup;
  }

  private void startRunner(AssessmentSetup setup) {
    runner =
        RunnerServer.start(
            root.resolve("jobs"),
            setup.registry(),
            new LocalChecks(
                setup.registry(),
                setup.execution(),
                Clock.systemUTC(),
                setup.artifactDirectories().artifactAccess()),
            RunnerHello.of(setup.registry(), setup.checkConfiguration()),
            runnerTemp,
            null);
  }

  private void awaitReady(boolean ready) throws InterruptedException {
    long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
    while ((fixture.get("/readyz").statusCode() == 200) != ready && System.nanoTime() < until) {
      Thread.sleep(50);
    }
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(ready ? 200 : 503);
  }

  private void assertOnlyTheSocketDirectoryIsLeft() throws IOException {
    try (Stream<Path> left = Files.list(root.resolve("jobs"))) {
      assertThat(left.map(p -> p.getFileName().toString()).filter(n -> !n.equals("run"))).isEmpty();
    }
  }

  @Test
  void withoutARunnerTheServiceIsNotReadyAndJobsFailWithoutAReport() throws Exception {
    start(Duration.ofSeconds(1));
    awaitReady(false);
    assertThat(fixture.get("/livez").statusCode()).isEqualTo(200);

    String id = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    JsonNode failed = fixture.await(id, "failed");

    assertThat(failed.path("problem").path("code").asString()).isEqualTo("RUNNER_UNAVAILABLE");
    assertThat(failed.has("report")).isFalse();
    assertThat(fixture.get("/v1/jobs/" + id + "/report").statusCode()).isEqualTo(409);
    assertOnlyTheSocketDirectoryIsLeft();
  }

  @Test
  void aJobRunsThroughTheRunnerOnceItsHelloMatches() throws Exception {
    AssessmentSetup setup = start(Duration.ofSeconds(30));
    awaitReady(false);
    startRunner(setup);
    awaitReady(true);

    String id = ServerFixture.json(fixture.post(fixture.order())).path("id").asString();
    JsonNode done = fixture.await(id, "succeeded");

    assertThat(done.path("report").path("id").asString()).isNotEmpty();
    assertThat(fixture.get("/v1/jobs/" + id + "/report").statusCode()).isEqualTo(200);
    assertOnlyTheSocketDirectoryIsLeft();

    runner.close(); // AC-14/AC-17: the runner goes away, the service is not ready
    runner = null;
    awaitReady(false);
  }

  @Test
  void theRunnerComponentFollowsTheRunnerConnection() throws Exception {
    String kid = fixture.kid();
    fixture.health = new HealthSetup("test-health-token", "1.2.3", "abc", () -> kid);
    AssessmentSetup setup = start(Duration.ofSeconds(30));
    awaitReady(false);

    JsonNode down = health(503);
    assertThat(down.path("status").asString()).isEqualTo("down");
    assertThat(down.path("checksRunner").asString()).isEqualTo("remote");
    assertThat(down.path("checks").path("runner").path("critical").asBoolean()).isTrue();
    assertThat(down.path("checks").path("runner").path("error").asString())
        .isEqualTo("not connected");

    startRunner(setup);
    awaitReady(true);
    JsonNode up = health(200);
    assertThat(up.path("status").asString()).isEqualTo("up");
    assertThat(up.path("checks").propertyNames())
        .containsExactlyInAnyOrder("signing-key", "storage", "runner");
    assertThat(up.path("checks").path("runner").path("status").asString()).isEqualTo("up");

    runner.close();
    runner = null;
    awaitReady(false);
    assertThat(health(503).path("checks").path("runner").path("status").asString())
        .isEqualTo("down");
  }

  private JsonNode health(int status) throws InterruptedException {
    long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    var response = fixture.get("/health", "Authorization", "Bearer test-health-token");
    while (response.statusCode() != status && System.nanoTime() < until) {
      Thread.sleep(100);
      response = fixture.get("/health", "Authorization", "Bearer test-health-token");
    }
    assertThat(response.statusCode()).isEqualTo(status);
    return ServerFixture.json(response);
  }

  @Test
  void leftoverJobDirectoriesAreDeletedAtStartup() throws Exception {
    Path leftover =
        Files.createDirectories(root.resolve("jobs/0b0e6a51-4b8a-4d37-9a54-6c1b2f0f9c11/in"));
    Files.writeString(leftover.resolve("data.csv"), "x");
    leftover.toFile().setWritable(false);
    start(Duration.ofSeconds(1));
    assertThat(leftover.getParent()).doesNotExist();
  }
}
