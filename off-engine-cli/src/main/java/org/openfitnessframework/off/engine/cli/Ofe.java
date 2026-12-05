package org.openfitnessframework.off.engine.cli;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.Problem;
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
    subcommands = {
      ServeCommand.class,
      RunnerCommand.class,
      ConfigCommand.class,
      KeysCommand.class,
      VersionCommand.class
    })
public final class Ofe {

  /** Exit code for a usage error or invalid input. */
  static final int EXIT_USAGE = 2;

  /** Exit code for an internal error. */
  static final int EXIT_INTERNAL = 3;

  private final Map<String, String> environment;
  private final Clock clock;
  private final SecureRandom random;

  /** Creates the root command with the process environment, the system clock and a new RNG. */
  public Ofe() {
    this(System.getenv(), Clock.systemUTC(), new SecureRandom());
  }

  /**
   * Creates the root command with an injected environment, clock and random source (tests).
   *
   * @param environment the environment variables
   * @param clock the clock
   * @param random the random source for keys
   */
  Ofe(Map<String, String> environment, Clock clock, SecureRandom random) {
    this.environment = Map.copyOf(environment);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
  }

  Map<String, String> environment() {
    return environment;
  }

  Clock clock() {
    return clock;
  }

  SecureRandom random() {
    return random;
  }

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
    return commandLine(new Ofe()).execute(args);
  }

  /**
   * The configured command line: exit codes and error output as in {@code docs/design-system.md}.
   *
   * @param ofe the root command
   * @return the command line
   */
  static CommandLine commandLine(Ofe ofe) {
    CommandLine cli = new CommandLine(ofe);
    cli.setExitCodeExceptionMapper(e ->
        e instanceof CommandLine.ParameterException
                || e instanceof IllegalArgumentException
                || e instanceof ProblemsException
            ? EXIT_USAGE
            : EXIT_INTERNAL);
    cli.setExecutionExceptionHandler((e, cmd, parsed) -> {
      if (e instanceof ProblemsException problems) {
        for (Problem problem : problems.problems()) {
          cmd.getErr().println("ofe: " + problem);
        }
      } else {
        // Only the message: it never contains record contents, tokens or key material.
        cmd.getErr().println("ofe: " + e.getMessage());
      }
      return cmd.getExitCodeExceptionMapper().getExitCode(e);
    });
    return cli;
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
