package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The runner's liveness without its socket (PROJ-14 AC-19).
 *
 * <p>Once the runner has loaded its registry and bound its socket it writes its process id to a
 * ready file and rewrites it every {@link #HEARTBEAT}; {@link #probe} succeeds if the file is fresh
 * (at most {@link #STALE} old) and the process is alive. The probe never connects to the socket, so
 * it cannot take the OFE's single connection, and it needs no network.
 */
public final class RunnerProbe implements AutoCloseable {

  /** File name of the ready file in the runner's temporary directory. */
  public static final String FILE_NAME = "ofe-runner.ready";

  /** How often the ready file is rewritten. */
  public static final Duration HEARTBEAT = Duration.ofSeconds(5);

  /** A ready file older than this means the runner hangs. */
  public static final Duration STALE = Duration.ofSeconds(30);

  private final Path file;
  private final Thread heartbeat;

  private RunnerProbe(Path file) {
    this.file = file;
    this.heartbeat = Thread.ofVirtual().name("runner-heartbeat").start(this::beat);
  }

  /**
   * The ready file in a directory.
   *
   * @param directory the runner's temporary directory
   * @return the ready file
   */
  public static Path file(Path directory) {
    return directory.resolve(FILE_NAME);
  }

  /**
   * The ready file in the runner's default temporary directory ({@code java.io.tmpdir}).
   *
   * @return the ready file
   */
  public static Path defaultFile() {
    return file(Path.of(System.getProperty("java.io.tmpdir")));
  }

  /**
   * Writes the ready file and keeps it fresh until {@link #close()}.
   *
   * @param file the ready file
   * @return the running heartbeat
   * @throws UncheckedIOException if the file cannot be written
   */
  public static RunnerProbe start(Path file) {
    Objects.requireNonNull(file, "file");
    try {
      write(file);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot write the runner's ready file", e);
    }
    return new RunnerProbe(file);
  }

  /**
   * Whether a runner is alive with its registry loaded.
   *
   * @param file the ready file
   * @param clock the clock
   * @return {@code true} if the file is fresh and names a living process
   */
  public static boolean probe(Path file, Clock clock) {
    try {
      Instant modified = Files.getLastModifiedTime(file).toInstant();
      if (modified.isBefore(clock.instant().minus(STALE))) {
        return false;
      }
      long pid = Long.parseLong(Files.readString(file, StandardCharsets.US_ASCII).strip());
      Optional<ProcessHandle> process = ProcessHandle.of(pid);
      return process.isPresent() && process.get().isAlive();
    } catch (IOException | NumberFormatException e) {
      return false;
    }
  }

  private void beat() {
    while (true) {
      try {
        Thread.sleep(HEARTBEAT);
        write(file);
      } catch (InterruptedException e) {
        return;
      } catch (IOException e) {
        // the next beat tries again; a stale file makes the probe fail
      }
    }
  }

  private static void write(Path file) throws IOException {
    Path temp = file.resolveSibling(file.getFileName() + ".tmp");
    Files.writeString(
        temp, Long.toString(ProcessHandle.current().pid()), StandardCharsets.US_ASCII);
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  /** Stops the heartbeat and removes the ready file. */
  @Override
  public void close() {
    heartbeat.interrupt();
    try {
      heartbeat.join();
      Files.deleteIfExists(file);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (IOException e) {
      // a stale file fails the probe anyway
    }
  }
}
