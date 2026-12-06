package org.openfitnessframework.off.engine.runner;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.runner.internal.Launcher;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * One external check (PROJ-11): declared by {@code check.json} in its own directory, run as a
 * separate process under protocol v1. It joins the registry like a Java check: its id, version and
 * definitions are those of the declaration, its definition documents come from {@code definitions/}
 * of its directory.
 *
 * <p>The execution API does not call {@link #execute(CheckContext)} but {@link
 * #launch(CheckContext, Duration, Path)}, which reports a timeout, a failure and invalid output
 * apart, so that each becomes the right record.
 */
public final class ExternalCheck implements Check {

  private final Path directory;
  private final String id;
  private final String version;
  private final Map<ArtifactRef, byte[]> definitions;
  private final List<String> command;
  private final @Nullable Duration timeout;
  private final LaunchSettings settings;

  /**
   * Creates the check from a read declaration.
   *
   * @param directory the check directory (absolute)
   * @param id the declared id (checked by the registry)
   * @param version the declared version
   * @param definitions the declared definitions with the verified bytes of their documents
   * @param command the command; the first element is the resolved absolute path of the program
   * @param timeout the declared {@code timeoutSeconds}, or {@code null}
   * @param settings the process limits
   */
  public ExternalCheck(
      Path directory,
      String id,
      String version,
      Map<ArtifactRef, byte[]> definitions,
      List<String> command,
      @Nullable Duration timeout,
      LaunchSettings settings) {
    this.directory = Objects.requireNonNull(directory, "directory");
    this.id = Objects.requireNonNull(id, "id");
    this.version = Objects.requireNonNull(version, "version");
    Map<ArtifactRef, byte[]> copy = new LinkedHashMap<>();
    definitions.forEach((ref, bytes) -> copy.put(ref, bytes.clone()));
    this.definitions = copy;
    this.command = List.copyOf(command);
    if (this.command.isEmpty()) {
      throw new IllegalArgumentException("the command is empty");
    }
    this.timeout = timeout;
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  /**
   * The check directory.
   *
   * @return the absolute path
   */
  public Path directory() {
    return directory;
  }

  /**
   * The command, with the program resolved to an absolute path.
   *
   * @return the arguments
   */
  public List<String> command() {
    return command;
  }

  /**
   * The declared deadline of one statement.
   *
   * @return {@code timeoutSeconds}, or empty if the declaration has none
   */
  public Optional<Duration> timeout() {
    return Optional.ofNullable(timeout);
  }

  /**
   * The deadline that applies to one statement: the smaller of the declared {@code timeoutSeconds}
   * and the global per-statement deadline (AC-11).
   *
   * @param global the global per-statement deadline
   * @return the effective timeout
   */
  public Duration effectiveTimeout(Duration global) {
    return timeout != null && timeout.compareTo(global) < 0 ? timeout : global;
  }

  /**
   * The process limits.
   *
   * @return the settings
   */
  public LaunchSettings settings() {
    return settings;
  }

  /**
   * The bytes of a declared definition document.
   *
   * @param ref one of {@link #definitions()}
   * @return a copy of the bytes, or empty
   */
  public Optional<byte[]> definitionBytes(ArtifactRef ref) {
    byte[] bytes = definitions.get(ref);
    return bytes == null ? Optional.empty() : Optional.of(bytes.clone());
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public String version() {
    return version;
  }

  @Override
  public Set<ArtifactRef> definitions() {
    return Set.copyOf(definitions.keySet());
  }

  @Override
  public @Nullable InputStream openDefinition(ArtifactRef definition) {
    byte[] bytes = definitions.get(definition);
    return bytes == null ? null : new ByteArrayInputStream(bytes);
  }

  /**
   * Runs the check for one statement in a new process under every control of protocol v1.
   *
   * @param context the statement's input; its deadline goes into the request
   * @param timeout how long the process may run (the effective timeout)
   * @param privateDirectory a directory that does not exist yet; it becomes the process's working
   *     directory, {@code HOME} and {@code TMPDIR} and is deleted before this method returns
   * @return what happened
   */
  public LaunchOutcome launch(CheckContext context, Duration timeout, Path privateDirectory) {
    return Launcher.launch(this, context, timeout, privateDirectory);
  }

  /**
   * Runs the check through {@link #launch(CheckContext, Duration, Path)} with a private directory
   * next to the output directory and the time left until the context's deadline. Only for callers
   * outside the execution API; a timeout, failure or invalid output is thrown.
   *
   * @param context the input
   * @return the result
   * @throws ExternalCheckException if the check did not complete with a valid response
   */
  @Override
  public CheckResult execute(CheckContext context) throws ExternalCheckException {
    Path output = context.outputDirectory().toAbsolutePath();
    Path parent = output.getParent() == null ? output : output.getParent();
    Path privateDirectory = parent.resolve(output.getFileName() + ".private");
    Duration left = Duration.between(java.time.Instant.now(), context.deadline());
    if (left.isNegative() || left.isZero()) {
      left = Duration.ofMillis(1);
    }
    LaunchOutcome outcome = launch(context, left, privateDirectory);
    if (outcome instanceof LaunchOutcome.Completed completed) {
      return completed.result();
    }
    throw new ExternalCheckException(outcome.toString());
  }

  @Override
  public String toString() {
    return "external check " + id + " " + version + " (" + directory + ")";
  }

  /** The external check did not complete with a valid response. */
  public static final class ExternalCheckException extends Exception {
    private static final long serialVersionUID = 1L;

    ExternalCheckException(String message) {
      super(message);
    }
  }
}
