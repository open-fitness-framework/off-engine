package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.runner.RunnerClient;
import org.openfitnessframework.off.engine.runner.RunnerEndpoint;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe runner}: runs the check runner on the Unix socket {@code runner.sock} in the job
 * directory until the process is stopped. With {@code --ping} it only asks a running runner whether
 * it is alive (exit code 0 or 1), e.g. as a container health check.
 */
@Command(
    name = "runner",
    description = {
      "Run the check runner on the Unix socket runner.sock in the job directory.",
      "Environment: OFE_JOB_DIR (default /var/lib/ofe/jobs)."
    })
final class RunnerCommand implements Callable<Integer> {

  /** Environment variable with the job directory, shared with {@code ofe serve}. */
  static final String ENV_JOB_DIR = "OFE_JOB_DIR";

  /** Job directory used when {@value #ENV_JOB_DIR} is not set. */
  static final String DEFAULT_JOB_DIR = "/var/lib/ofe/jobs";

  @Spec CommandSpec spec = CommandSpec.create();

  @Option(
      names = "--ping",
      description = "Only check that a runner answers on the socket; exit 0 if it does, else 1.")
  boolean ping;

  @Option(
      names = "--job-dir",
      paramLabel = "<dir>",
      description = "Job directory (overrides OFE_JOB_DIR).")
  @Nullable Path jobDirectory;

  @Override
  public Integer call() throws InterruptedException {
    Path socket = jobDirectory().resolve(RunnerProtocol.SOCKET_FILE_NAME);
    if (ping) {
      boolean alive = RunnerClient.ping(socket);
      spec.commandLine().getOut().println(alive ? RunnerProtocol.PONG : "no runner answered");
      return alive ? 0 : 1;
    }
    RunnerEndpoint endpoint = RunnerEndpoint.start(socket);
    Runtime.getRuntime().addShutdownHook(new Thread(endpoint::close, "ofe-runner-shutdown"));
    spec.commandLine().getErr().println("ofe runner: listening on " + socket.getFileName());
    endpoint.awaitClose();
    return 0;
  }

  private Path jobDirectory() {
    if (jobDirectory != null) {
      return jobDirectory;
    }
    String env = System.getenv(ENV_JOB_DIR);
    return Path.of(env == null || env.isBlank() ? DEFAULT_JOB_DIR : env.strip());
  }
}
