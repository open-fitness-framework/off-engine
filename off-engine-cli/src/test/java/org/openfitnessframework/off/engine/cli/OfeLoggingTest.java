package org.openfitnessframework.off.engine.cli;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.cli.logging.Logging;
import org.openfitnessframework.off.engine.events.OfeEvent;
import picocli.CommandLine;

/** Where each command logs and at which level (PROJ-15 AC-1, AC-2). */
class OfeLoggingTest {

  @TempDir Path dir;

  private final ByteArrayOutputStream logOut = new ByteArrayOutputStream();
  private final ByteArrayOutputStream logErr = new ByteArrayOutputStream();
  private final StringWriter err = new StringWriter();
  private final Map<String, String> env = new HashMap<>();

  @AfterEach
  void restore() {
    Logging.configure(Logging.Format.TEXT, System.err, Level.INFO);
  }

  private int run(String... args) {
    Ofe ofe = new Ofe(new ByteArrayOutputStream(), env, Clock.systemUTC(), new SecureRandom());
    ofe.logStreams(logOut, logErr);
    CommandLine cli = Ofe.commandLine(ofe);
    cli.setOut(new PrintWriter(new StringWriter(), true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  private static void event() {
    OfeEvent.HEALTH_UP.line().with("component", "storage").log();
  }

  @Test
  void commandsLogTextToStderrByDefault() {
    assertThat(run("version")).isZero();
    event();
    assertThat(logOut.toString(UTF_8)).isEmpty();
    assertThat(logErr.toString(UTF_8)).contains(" INFO  health.up component=storage\n");
  }

  @Test
  void commandsLogJsonToStderrWithLogFormatJson() {
    assertThat(run("--log-format", "JSON", "version")).isZero();
    event();
    assertThat(logOut.toString(UTF_8)).isEmpty();
    assertThat(logErr.toString(UTF_8))
        .startsWith("{\"ts\":\"")
        .contains("\"level\":\"INFO\",\"event\":\"health.up\",\"component\":\"storage\"}\n");
  }

  @Test
  void servicesLogJsonLinesToStdout() {
    // serve without a signing key stops with exit 2, after logging has been set up
    assertThat(run("--log-format", "text", "serve", "--checks-runner", "local")).isEqualTo(2);
    event();
    assertThat(logErr.toString(UTF_8)).isEmpty();
    assertThat(logOut.toString(UTF_8).lines())
        .isNotEmpty()
        .allSatisfy(l -> assertThat(l).startsWith("{\"ts\":\"").contains("\"event\":\""))
        .anySatisfy(l -> assertThat(l).contains("\"event\":\"health.up\""));
  }

  @Test
  void theLevelComesFromTheOptionOrTheEnvironment() {
    assertThat(run("--log-level", "warn", "version")).isZero();
    event();
    OfeEvent.CHECKS_LOCAL.line().log();
    assertThat(logErr.toString(UTF_8)).doesNotContain("health.up").contains("checks.local");

    logErr.reset();
    env.put("OFE_LOG_LEVEL", "ERROR");
    assertThat(run("version")).isZero();
    OfeEvent.CHECKS_LOCAL.line().log();
    assertThat(logErr.toString(UTF_8)).isEmpty();

    logErr.reset();
    assertThat(run("--log-level", "DEBUG", "version")).isZero(); // the option wins
    event();
    assertThat(logErr.toString(UTF_8)).contains("health.up");
  }

  @Test
  void unknownLevelsAndFormatsAreUsageErrors() {
    assertThat(run("--log-level", "verbose", "version")).isEqualTo(2);
    assertThat(err.toString()).contains("log level must be one of ERROR, WARN, INFO, DEBUG");
    assertThat(run("--log-format", "xml", "version")).isEqualTo(2);
    assertThat(err.toString()).contains("--log-format must be text or json");
    env.put("OFE_LOG_LEVEL", "loud");
    assertThat(run("version")).isEqualTo(2);
  }

  @Test
  void theConfigurationFileSetsTheLevelToo() throws IOException {
    Path file = dir.resolve("ofe.yaml");
    Files.writeString(file, "log:\n  level: warn\n");
    assertThat(run("config", "show", "--config", file.toString())).isZero();
    event();
    assertThat(logErr.toString(UTF_8)).doesNotContain("health.up");

    Files.writeString(file, "log:\n  level: chatty\n");
    assertThat(run("config", "show", "--config", file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG").contains("log.level must be one of");
  }
}
