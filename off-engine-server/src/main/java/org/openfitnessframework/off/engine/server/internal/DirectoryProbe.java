package org.openfitnessframework.off.engine.server.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Checks that a directory is writable by writing and deleting a small file in it.
 *
 * <p>A real write is used instead of {@link Files#isWritable(Path)}, because file permissions do
 * not tell about read-only mounts or a full disk.
 */
public final class DirectoryProbe {

  private final Path directory;

  private DirectoryProbe(Path directory) {
    this.directory = directory;
  }

  /**
   * Creates the directory (and its parents) if possible and returns a probe for it. Failing to
   * create it is not an error here; {@link #isWritable()} then answers {@code false}.
   *
   * @param directory the directory to probe
   * @return the probe
   */
  public static DirectoryProbe prepare(Path directory) {
    try {
      Files.createDirectories(directory);
    } catch (IOException e) {
      // Reported through isWritable(); the service still starts so that /livez answers.
    }
    return new DirectoryProbe(directory);
  }

  /**
   * Returns whether a file can be created and deleted in the directory right now.
   *
   * @return {@code true} if the directory is writable
   */
  public boolean isWritable() {
    try {
      Path probe = Files.createTempFile(directory, ".ofe-probe-", ".tmp");
      Files.delete(probe);
      return true;
    } catch (IOException e) {
      return false;
    }
  }
}
