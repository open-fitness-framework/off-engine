package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/** A job volume, a registry and helpers to run jobs through a runner over the real socket. */
final class RunnerFixture implements AutoCloseable {

  static final JsonObject PARAMS = TestDefinitions.json("{\"layer\":\"roads\"}");
  static final String DATA = "id,height\n1,10\n";

  final Path volume;
  final Path privateRoot;
  final CheckRegistry registry;
  final ExecutionSettings settings;
  final RunnerHello hello;
  private final List<AutoCloseable> open = new ArrayList<>();

  RunnerFixture(Path volume, Path privateRoot, ExecutionSettings settings, Check... checks) {
    this(volume, privateRoot, settings, List.of(), checks);
  }

  /** With external checks registered as such (PROJ-11), next to the built-in test checks. */
  RunnerFixture(
      Path volume,
      Path privateRoot,
      ExecutionSettings settings,
      List<ExternalCheck> external,
      Check... checks) {
    this.volume = volume;
    this.privateRoot = privateRoot;
    this.registry = CheckRegistry.load(List.of(checks), null, external, java.util.Set.of()).value();
    this.settings = settings;
    this.hello = RunnerHello.of(registry, null);
  }

  RunnerServer server() {
    return server(null);
  }

  RunnerServer server(@Nullable String clientUser) {
    RunnerServer server =
        RunnerServer.start(
            volume,
            registry,
            new LocalChecks(registry, settings, Clock.systemUTC(), ArtifactAccess.none()),
            hello,
            privateRoot,
            clientUser);
    open.add(server);
    return server;
  }

  RemoteChecks remote(RunnerHello ofeHello, Duration wait, Duration grace) {
    RemoteChecks remote = RemoteChecks.start(volume, ofeHello, wait, Clock.systemUTC(), grace);
    open.add(remote);
    return remote;
  }

  RemoteChecks remote() {
    return remote(hello, Duration.ofSeconds(10), Duration.ofSeconds(5));
  }

  /**
   * A new job directory with the snapshot {@code in/data.csv}, closed as the service creates it.
   */
  Path job() throws IOException {
    return localJob(volume);
  }

  /** A job directory with the same snapshot below another directory (local comparison runs). */
  Path localJob(Path parent) throws IOException {
    Path job = parent.resolve(UUID.randomUUID().toString());
    JobVolume.createClosed(job);
    Path in = Files.createDirectories(job.resolve(JobVolume.IN));
    Files.writeString(in.resolve("data.csv"), DATA, StandardCharsets.UTF_8);
    Files.createDirectories(in.resolve("docs"));
    Files.writeString(in.resolve("docs/readme.txt"), "readme", StandardCharsets.UTF_8);
    return job;
  }

  static CheckSnapshot snapshot(Path job) {
    return new CheckSnapshot(job.resolve(JobVolume.IN), List.of("data.csv", "docs/readme.txt"));
  }

  static CheckStatement statement(String id, Definition d) {
    return new CheckStatement(id, d.definition().kind(), d.ref(), PARAMS, null);
  }

  List<StatementResult> run(RemoteChecks remote, Path job, CheckStatement... statements) {
    Validation<List<StatementResult>> result =
        new CheckExecutor(registry, settings, remote)
            .execute(snapshot(job), List.of(statements), job);
    assertThat(result.isValid()).as("%s", result).isTrue();
    return result.value();
  }

  /** As {@link #run(RemoteChecks, Path, CheckStatement...)}, with the OFE's own settings. */
  List<StatementResult> run(
      RemoteChecks remote, ExecutionSettings ofe, Path job, CheckStatement... statements) {
    Validation<List<StatementResult>> result =
        new CheckExecutor(registry, ofe, remote).execute(snapshot(job), List.of(statements), job);
    assertThat(result.isValid()).as("%s", result).isTrue();
    return result.value();
  }

  List<StatementResult> runLocally(Path work, CheckStatement... statements) {
    Validation<List<StatementResult>> result =
        new CheckExecutor(registry, settings, Clock.systemUTC())
            .execute(snapshot(work), List.of(statements), work);
    assertThat(result.isValid()).as("%s", result).isTrue();
    return result.value();
  }

  static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
    Instant until = Instant.now().plus(timeout);
    while (!condition.getAsBoolean() && Instant.now().isBefore(until)) {
      Thread.sleep(20);
    }
    assertThat(condition.getAsBoolean()).as("condition within " + timeout).isTrue();
  }

  @Override
  public void close() {
    for (int i = open.size() - 1; i >= 0; i--) {
      try {
        open.get(i).close();
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
