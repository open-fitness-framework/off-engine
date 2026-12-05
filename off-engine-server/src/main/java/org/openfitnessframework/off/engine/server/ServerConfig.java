package org.openfitnessframework.off.engine.server;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Configuration of the HTTP service.
 *
 * @param host address to bind, e.g. {@code 0.0.0.0}
 * @param port TCP port to bind; {@code 0} picks a free port
 * @param dataDirectory directory for reports and evidence; must be writable for {@code /readyz}
 * @param jobDirectory directory for per-job files and the runner socket; must be writable for
 *     {@code /readyz}
 */
public record ServerConfig(String host, int port, Path dataDirectory, Path jobDirectory) {

  /** Environment variable with the TCP port. */
  public static final String ENV_PORT = "PORT";

  /** Environment variable with the data directory. */
  public static final String ENV_DATA_DIR = "OFE_DATA_DIR";

  /** Environment variable with the job directory. */
  public static final String ENV_JOB_DIR = "OFE_JOB_DIR";

  /** Address the service binds to. */
  public static final String DEFAULT_HOST = "0.0.0.0";

  /** Port used when {@value #ENV_PORT} is not set. */
  public static final int DEFAULT_PORT = 8080;

  /** Data directory used when {@value #ENV_DATA_DIR} is not set (the image's volume). */
  public static final Path DEFAULT_DATA_DIR = Path.of("/var/lib/ofe/data");

  /** Job directory used when {@value #ENV_JOB_DIR} is not set (the image's volume). */
  public static final Path DEFAULT_JOB_DIR = Path.of("/var/lib/ofe/jobs");

  private static final int MAX_PORT = 65_535;

  /**
   * Validates the components.
   *
   * @throws IllegalArgumentException if the port is outside 0 to 65535
   */
  public ServerConfig {
    Objects.requireNonNull(host, "host");
    Objects.requireNonNull(dataDirectory, "dataDirectory");
    Objects.requireNonNull(jobDirectory, "jobDirectory");
    if (port < 0 || port > MAX_PORT) {
      throw new IllegalArgumentException(ENV_PORT + " must be a number from 0 to 65535");
    }
  }

  /**
   * Reads the configuration from environment variables; unset or empty variables take their
   * defaults.
   *
   * @param env the environment, usually {@link System#getenv()}
   * @return the configuration
   * @throws IllegalArgumentException if {@value #ENV_PORT} is not a valid port
   */
  public static ServerConfig fromEnvironment(Map<String, String> env) {
    String port = value(env, ENV_PORT);
    String data = value(env, ENV_DATA_DIR);
    String jobs = value(env, ENV_JOB_DIR);
    return new ServerConfig(
        DEFAULT_HOST,
        port == null ? DEFAULT_PORT : parsePort(port),
        data == null ? DEFAULT_DATA_DIR : Path.of(data),
        jobs == null ? DEFAULT_JOB_DIR : Path.of(jobs));
  }

  private static @Nullable String value(Map<String, String> env, String name) {
    String value = env.get(name);
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static int parsePort(String value) {
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(ENV_PORT + " must be a number from 0 to 65535", e);
    }
  }
}
