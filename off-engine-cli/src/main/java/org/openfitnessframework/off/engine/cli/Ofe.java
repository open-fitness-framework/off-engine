package org.openfitnessframework.off.engine.cli;

import java.io.OutputStream;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.cli.logging.Logging;
import org.openfitnessframework.off.engine.config.ConfigKey;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;

/**
 * Entry point of {@code ofe}.
 *
 * <p>Exit codes: {@code 0} success, {@code 1} a check reported a negative result (e.g. {@code
 * runner --probe} found no live runner), {@code 2} usage error or invalid input, {@code 3} internal
 * error.
 */
@Command(
    name = "ofe",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = "OFF Engine: snapshot binding, fitness checks and signed fitness reports.",
    subcommands = {
      BindCommand.class,
      VerifyBindingCommand.class,
      ManifestFormatCommand.class,
      PluginManifestCommand.class,
      CheckProtocolCommand.class,
      AssessCommand.class,
      PublishCommand.class,
      OrderFormatCommand.class,
      MethodCommand.class,
      ServeCommand.class,
      RunnerCommand.class,
      ConfigCommand.class,
      KeysCommand.class,
      ChecksCommand.class,
      ConformanceCommand.class,
      VersionCommand.class
    })
public final class Ofe {

  /** Exit code for a usage error or invalid input. */
  static final int EXIT_USAGE = 2;

  /** Exit code for an internal error. */
  static final int EXIT_INTERNAL = 3;

  /** Exit code when {@code verify-binding} found a mismatch. */
  static final int EXIT_MISMATCH = 1;

  /**
   * Raw standard output: results are written as exact bytes, independent of the console charset.
   */
  private final OutputStream stdout;

  private final Map<String, String> environment;
  private final Clock clock;
  private final SecureRandom random;
  private OutputStream logStdout = System.out;
  private OutputStream logStderr = System.err;

  @Option(
      names = "--log-level",
      paramLabel = "<level>",
      scope = ScopeType.INHERIT,
      description =
          "Log level: ERROR, WARN, INFO (default) or DEBUG (file: log.level, environment:"
              + " OFE_LOG_LEVEL).")
  @Nullable String logLevel;

  @Option(
      names = "--log-format",
      paramLabel = "<format>",
      scope = ScopeType.INHERIT,
      description =
          "Log lines on stderr as text (default) or json; serve and runner always write JSON"
              + " lines to stdout.")
  @Nullable String logFormat;

  /**
   * Creates the root command writing results to {@link System#out}, with the process environment,
   * the system clock and a new RNG.
   */
  public Ofe() {
    this(System.out, System.getenv(), Clock.systemUTC(), new SecureRandom());
  }

  /**
   * Creates the root command writing results to the given stream (tests).
   *
   * @param stdout where results go
   */
  Ofe(OutputStream stdout) {
    this(stdout, System.getenv(), Clock.systemUTC(), new SecureRandom());
  }

  /**
   * Creates the root command with an injected environment, clock and random source (tests).
   *
   * @param environment the environment variables
   * @param clock the clock
   * @param random the random source for keys
   */
  Ofe(Map<String, String> environment, Clock clock, SecureRandom random) {
    this(System.out, environment, clock, random);
  }

  /**
   * Creates the root command with every dependency injected.
   *
   * @param stdout where results go
   * @param environment the environment variables
   * @param clock the clock
   * @param random the random source for keys
   */
  Ofe(OutputStream stdout, Map<String, String> environment, Clock clock, SecureRandom random) {
    this.stdout = Objects.requireNonNull(stdout, "stdout");
    this.environment = Map.copyOf(environment);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
  }

  /**
   * Returns the raw standard output for results.
   *
   * @return the stream
   */
  OutputStream stdout() {
    return stdout;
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
   * Sends log lines to other streams than stdout and stderr (tests).
   *
   * @param stdout where {@code serve} and {@code runner} write their JSON lines
   * @param stderr where the other commands write their log lines
   */
  void logStreams(OutputStream stdout, OutputStream stderr) {
    this.logStdout = Objects.requireNonNull(stdout, "stdout");
    this.logStderr = Objects.requireNonNull(stderr, "stderr");
  }

  /**
   * Sets up logging for the command about to run (PROJ-15 AC-1, AC-2): {@code serve} and {@code
   * runner} write JSON lines to stdout, every other command (and {@code runner --probe}) text or,
   * with {@code --log-format json}, JSON lines to stderr. The level comes from {@code --log-level}
   * or {@code OFE_LOG_LEVEL}; commands that read the configuration file apply {@code log.level}
   * from it as well.
   *
   * @param command the command that runs
   * @throws CommandLine.ParameterException for an unknown level or format
   */
  void configureLogging(CommandLine command) {
    String levelText =
        logLevel != null ? logLevel : environment.get(ConfigKey.LOG_LEVEL.environmentName());
    var level =
        Logging.level(levelText == null || levelText.isBlank() ? Logging.DEFAULT_LEVEL : levelText);
    if (level == null) {
      throw new CommandLine.ParameterException(
          command, "the log level must be one of " + String.join(", ", Logging.LEVELS));
    }
    Logging.Format format = Logging.format(logFormat == null ? "text" : logFormat);
    if (format == null) {
      throw new CommandLine.ParameterException(command, "--log-format must be text or json");
    }
    Object user = command.getCommand();
    boolean service =
        user instanceof ServeCommand || (user instanceof RunnerCommand runner && !runner.probe);
    if (service) {
      Logging.configure(Logging.Format.JSON, logStdout, level);
    } else {
      Logging.configure(format, logStderr, level);
    }
  }

  /**
   * Applies {@code log.level} of the merged configuration (file, environment, option).
   *
   * @param value the configured level, or {@code null}
   * @throws ProblemsException for an unknown level
   */
  static void applyLogLevel(org.openfitnessframework.off.engine.config.@Nullable Setting value) {
    if (value == null || value.value().isBlank()) {
      return;
    }
    var level = Logging.level(value.value());
    if (level == null) {
      throw new ProblemsException(
          java.util.List.of(
              new Problem(
                  org.openfitnessframework.off.engine.OfeCode.INVALID_CONFIG,
                  value.source(),
                  "log.level must be one of " + String.join(", ", Logging.LEVELS))));
    }
    Logging.setLevel(level);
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
    cli.setExecutionStrategy(parsed -> {
      java.util.List<CommandLine> commands = parsed.asCommandLineList();
      ofe.configureLogging(commands.get(commands.size() - 1));
      return new CommandLine.RunLast().execute(parsed);
    });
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
