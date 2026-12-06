package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class OfeTest {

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
}
