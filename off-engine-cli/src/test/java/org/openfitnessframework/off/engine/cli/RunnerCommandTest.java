package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.runner.RunnerProbe;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import picocli.CommandLine;

/** {@code ofe runner}: settings it refuses (AC-2), the probe (AC-19) and the socket. */
class RunnerCommandTest {

  @TempDir Path jobs;
  @TempDir Path state;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  private int run(Map<String, String> environment, String... args) {
    CommandLine cli =
        Ofe.commandLine(
            new Ofe(
                new ByteArrayOutputStream(), environment, Clock.systemUTC(), new SecureRandom()));
    cli.setOut(new PrintWriter(out, true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  @Test
  void issuerKeyGatewayAndEvidenceSettingsAreRefused() {
    for (List<String> option :
        List.of(
            List.of("--issuer", "https://ofe.test.example/issuer"),
            List.of("--signing-key", "/tmp/key.jwk"),
            List.of("--key-history", "/tmp/history.json"),
            List.of("--evidence-base-url", "https://ofe.test.example/evidence/"),
            List.of("--max-details-bytes", "100"))) {
      String[] args = {"runner", "--job-dir", jobs.toString(), option.get(0), option.get(1)};
      assertThat(run(Map.of(), args)).as(option.get(0)).isEqualTo(2);
      assertThat(err.toString()).contains("RUNNER_CONFIG_NOT_ALLOWED");
    }
    assertThat(RunnerProtocol.socket(jobs)).doesNotExist();
  }

  @Test
  void settingsFromTheEnvironmentAreRefusedToo() {
    Map<String, String> env = new HashMap<>();
    env.put("OFE_SIGNING_KEY_FILE", "/run/secrets/key.jwk");
    env.put("OFE_GATEWAY_ISSUER", "https://gateway.test.example");
    env.put("OFE_CHECKS_RUNNER", "remote");
    assertThat(run(env, "runner", "--job-dir", jobs.toString())).isEqualTo(2);
    assertThat(err.toString())
        .contains("RUNNER_CONFIG_NOT_ALLOWED")
        .contains("signingKey")
        .contains("gatewayIssuer")
        .contains("checksRunner");
  }

  @Test
  void probeFailsWithoutARunner() {
    assertThat(run(Map.of(), "runner", "--probe", "--state-dir", state.toString())).isEqualTo(1);
    assertThat(out.toString()).contains("no runner ready");
  }

  @Test
  void runnerListensAndProbeSucceeds() throws Exception {
    Map<String, String> env = Map.of("OFE_JOB_DIR", jobs.toString(), "OFE_CHECK_PARALLELISM", "2");
    Thread runner =
        Thread.ofVirtual().start(() -> run(env, "runner", "--state-dir", state.toString()));
    Path ready = RunnerProbe.file(state);
    Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
    while (!Files.exists(ready) && Instant.now().isBefore(deadline)) {
      Thread.sleep(50);
    }
    assertThat(RunnerProtocol.socket(jobs)).exists();
    assertThat(run(Map.of(), "runner", "--probe", "--state-dir", state.toString())).isZero();
    assertThat(out.toString()).contains("runner alive");
    assertThat(runner.isAlive()).isTrue();
  }

  @Test
  void anInvalidWorkerHeapStopsTheRunnerWithInvalidConfig() {
    // PROJ-20 AC-15: a permitted runner setting; not a positive number of bytes stops startup
    assertThat(
            run(
                Map.of("OFE_JOB_DIR", jobs.toString(), "OFE_CHECK_WORKER_MAX_HEAP", "0"),
                "runner",
                "--state-dir",
                state.toString()))
        .isEqualTo(2);
    assertThat(err.toString())
        .contains("INVALID_CONFIG")
        .contains("checkWorkerMaxHeap")
        .doesNotContain("RUNNER_CONFIG_NOT_ALLOWED");
    assertThat(
            run(
                Map.of("OFE_JOB_DIR", jobs.toString()),
                "runner",
                "--check-worker-max-heap",
                "1g",
                "--state-dir",
                state.toString()))
        .isEqualTo(2);
  }

  @Test
  void aMissingJobDirectoryIsAnInternalError() {
    assertThat(run(Map.of(), "runner", "--job-dir", jobs.resolve("missing").toString()))
        .isEqualTo(3);
  }

  private Path plugins() throws java.io.IOException {
    Path plugins = Files.createDirectories(state.resolve("plugins"));
    org.openfitnessframework.off.engine.testchecks.TestJars.pluginJar(
        plugins,
        "topology.jar",
        List.of("org.example.rtopo.TopologyCheck"),
        new org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck(
            "org.example.rtopo.TopologyCheck",
            "https://example.org/checks/topology",
            org.openfitnessframework.off.engine.testchecks.TestDefinitions.test(
                "https://example.org/def/rtopology")));
    return plugins;
  }

  @Test
  void thePluginAllowlistIsACheckSettingAndEnforced() throws Exception {
    // PROJ-21 AC-11, EC-7: permitted, never RUNNER_CONFIG_NOT_ALLOWED; an unlisted JAR stops it
    Path plugins = plugins();
    Map<String, String> env = new HashMap<>();
    env.put("OFE_PLUGIN_DIR", plugins.toString());
    env.put("OFE_PLUGIN_ALLOWLIST", "sha-256:" + "c".repeat(64));
    assertThat(run(env, "runner", "--job-dir", jobs.toString(), "--state-dir", state.toString()))
        .isEqualTo(2);
    assertThat(err.toString())
        .contains("PLUGIN_NOT_ALLOWED")
        .contains("topology.jar")
        .doesNotContain("RUNNER_CONFIG_NOT_ALLOWED");
    assertThat(RunnerProtocol.socket(jobs)).doesNotExist();
    env.put("OFE_PLUGIN_ALLOWLIST", "");
    assertThat(run(env, "runner", "--job-dir", jobs.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG");
  }

  @Test
  void theRunnerWarnsWithoutAllowlistAndCountsTheEntriesWithOne() throws Exception {
    // PROJ-21 AC-4, AC-11, AC-13
    ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs =
        new ch.qos.logback.core.read.ListAppender<>();
    logs.start();
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger)
            org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.addAppender(logs);
    try {
      Path plugins = plugins();
      Map<String, String> env =
          Map.of("OFE_JOB_DIR", jobs.toString(), "OFE_PLUGIN_DIR", plugins.toString());
      Thread runner =
          Thread.ofVirtual().start(() -> run(env, "runner", "--state-dir", state.toString()));
      Path ready = RunnerProbe.file(state);
      Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
      while (!Files.exists(ready) && Instant.now().isBefore(deadline)) {
        Thread.sleep(50);
      }
      assertThat(runner.isAlive()).isTrue();
      List<String> missing =
          logs.list.stream()
              .filter(e -> e.getFormattedMessage().startsWith("checks.allowlist_missing"))
              .map(e -> String.valueOf(e.getKeyValuePairs()))
              .toList();
      assertThat(missing).hasSize(1);
      assertThat(missing.get(0)).contains("jars=\"1\"");
      assertThat(
              logs.list.stream()
                  .filter(e -> e.getFormattedMessage().startsWith("checks.loaded"))
                  .map(e -> String.valueOf(e.getKeyValuePairs()))
                  .toList())
          .hasSize(1)
          .allSatisfy(line -> assertThat(line).doesNotContain("allowlistEntries"));
    } finally {
      root.detachAppender(logs);
    }
  }
}
