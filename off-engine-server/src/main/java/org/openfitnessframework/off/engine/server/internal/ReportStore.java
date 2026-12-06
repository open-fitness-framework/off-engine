package org.openfitnessframework.off.engine.server.internal;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The signed reports of the service in {@code <data directory>/reports/<sha256-hex>.jws}:
 * write-once, published by an atomic rename after the bytes are written, never replaced. Reports
 * outlive their jobs.
 */
public final class ReportStore {

  /** The folder of reports inside the data directory. */
  public static final String FOLDER = "reports";

  private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");

  private final Path directory;

  /**
   * Creates the store.
   *
   * @param dataDirectory the data directory
   */
  public ReportStore(Path dataDirectory) {
    this.directory = Objects.requireNonNull(dataDirectory, "dataDirectory").resolve(FOLDER);
  }

  /**
   * Stores a report.
   *
   * @param sha256 the SHA-256 hex of the bytes
   * @param jws the compact JWS
   * @throws IOException if it cannot be written, or a file of that name has other bytes
   */
  public void store(String sha256, byte[] jws) throws IOException {
    Path target = file(sha256);
    Files.createDirectories(directory);
    if (Files.exists(target)) {
      if (!Arrays.equals(Files.readAllBytes(target), jws)) {
        throw new IOException("a stored report has other bytes than its name says");
      }
      return;
    }
    Path temp = Files.createTempFile(directory, ".report-", ".tmp");
    try {
      Files.write(temp, jws);
      try {
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
      } catch (FileAlreadyExistsException e) {
        // another job stored the same bytes first
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /**
   * Reads a report.
   *
   * @param sha256 the SHA-256 hex
   * @return the bytes
   * @throws IOException if it cannot be read
   */
  public byte[] read(String sha256) throws IOException {
    return Files.readAllBytes(file(sha256));
  }

  /**
   * Deletes a report that no job will name (a job cancelled while its report was signed).
   *
   * @param sha256 the SHA-256 hex
   * @throws IOException if it cannot be deleted
   */
  public void delete(String sha256) throws IOException {
    Files.deleteIfExists(file(sha256));
  }

  private Path file(String sha256) {
    if (!HEX.matcher(sha256).matches()) {
      throw new IllegalArgumentException("not a SHA-256 hex digest");
    }
    return directory.resolve(sha256 + ".jws");
  }
}
