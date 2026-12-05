package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.runner.RunnerClient;
import org.openfitnessframework.off.engine.runner.RunnerEndpoint;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import picocli.CommandLine;

class OfeTest {

  @TempDir Path jobs;

  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  private int run(String... args) {
    CommandLine cli = Ofe.commandLine(new Ofe());
    cli.setOut(new PrintWriter(out, true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  @Test
  void versionPrintsEngineAndSpecificationVersion() {
    assertThat(run("version")).isZero();
    assertThat(out.toString()).startsWith("ofe ").contains("OFF specification 0.3-draft");
  }

  @Test
  void versionOptionMatchesVersionCommand() {
    assertThat(run("--version")).isZero();
    assertThat(out.toString().strip()).isEqualTo(Ofe.versionLine());
  }

  @Test
  void helpListsTheCommands() {
    assertThat(run("--help")).isZero();
    assertThat(out.toString()).contains("serve", "runner", "version");
  }

  @Test
  void unknownCommandIsAUsageError() {
    assertThat(Ofe.run("no-such-command")).isEqualTo(2);
  }

  @Test
  void runnerPingFailsWithoutRunner() {
    assertThat(run("runner", "--ping", "--job-dir", jobs.toString())).isEqualTo(1);
    assertThat(out.toString()).contains("no runner answered");
  }

  @Test
  void runnerPingSucceedsWithRunner() {
    try (RunnerEndpoint endpoint =
        RunnerEndpoint.start(jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME))) {
      assertThat(run("runner", "--ping", "--job-dir", jobs.toString())).isZero();
      assertThat(out.toString().strip()).isEqualTo("pong");
      assertThat(endpoint.socket()).exists();
    }
  }

  @Test
  void runnerListensOnTheJobDirectory() throws InterruptedException {
    Thread runner = Thread.ofVirtual().start(() -> run("runner", "--job-dir", jobs.toString()));
    Path socket = jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME);
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (!RunnerClient.ping(socket) && Instant.now().isBefore(deadline)) {
      Thread.sleep(50);
    }
    assertThat(RunnerClient.ping(socket)).isTrue();
    assertThat(runner.isAlive()).isTrue();
  }

  @Test
  void runnerReportsAMissingJobDirectoryAsInternalError() {
    assertThat(Ofe.run("runner", "--job-dir", jobs.resolve("missing").toString())).isEqualTo(3);
  }
}
