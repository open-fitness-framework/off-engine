package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * The snapshot the checks read.
 *
 * @param root the snapshot root: a single file or a directory
 * @param files for a directory, the files the checks may read, as relative paths with {@code /} as
 *     separator, supplied by the caller (PROJ-7 takes them from the binding manifest); empty for a
 *     single file
 */
public record CheckSnapshot(Path root, List<String> files) {

  /** Checks the root and copies the file list. */
  public CheckSnapshot {
    Objects.requireNonNull(root, "root");
    files = List.copyOf(files);
  }

  /**
   * A snapshot that is a single file.
   *
   * @param file the file
   * @return the snapshot
   */
  public static CheckSnapshot file(Path file) {
    return new CheckSnapshot(file, List.of());
  }
}
