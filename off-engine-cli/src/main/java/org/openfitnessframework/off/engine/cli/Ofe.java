package org.openfitnessframework.off.engine.cli;

import org.openfitnessframework.off.engine.OffEngineInfo;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/**
 * Entry point of {@code ofe}.
 *
 * <p>Exit codes: {@code 0} success, {@code 1} a check reported a negative result (e.g. {@code
 * runner --ping} got no answer), {@code 2} usage error or invalid input, {@code 3} internal error.
 */
@Command(
    name = "ofe",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = "OFF Engine: snapshot binding, fitness checks and signed fitness reports.",
    subcommands = {ServeCommand.class, RunnerCommand.class, VersionCommand.class})
public final class Ofe {

  /** Exit code for a usage error or invalid input. */
  static final int EXIT_USAGE = 2;

  /** Exit code for an internal error. */
  static final int EXIT_INTERNAL = 3;

  /** Creates the root command; picocli needs a public constructor. */
  public Ofe() {}

  /**
   * Runs {@code ofe} and exits with its exit code.
   *
   * @param args the command line
   */
  public static void main(String[] args) {
    System.exit(run(args));
  }

  /**
   * Runs {@code ofe} without exiting the JVM.
   *
   * @param args the command line
   * @return the exit code
   */
  static int run(String... args) {
    CommandLine cli = new CommandLine(new Ofe());
    cli.setExitCodeExceptionMapper(e ->
        e instanceof CommandLine.ParameterException || e instanceof IllegalArgumentException
            ? EXIT_USAGE
            : EXIT_INTERNAL);
    cli.setExecutionExceptionHandler((e, cmd, parsed) -> {
      // Only the message: it never contains record contents, tokens or key material.
      cmd.getErr().println("ofe: " + e.getMessage());
      return cmd.getExitCodeExceptionMapper().getExitCode(e);
    });
    return cli.execute(args);
  }

  /** Version line shared by {@code --version} and {@code ofe version}. */
  static String versionLine() {
    String version = Ofe.class.getPackage().getImplementationVersion();
    return "ofe "
        + (version == null ? "dev" : version)
        + " (OFF specification "
        + OffEngineInfo.SPEC_VERSION
        + ")";
  }

  /** Version provider for {@code --version}. */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {versionLine()};
    }
  }
}
