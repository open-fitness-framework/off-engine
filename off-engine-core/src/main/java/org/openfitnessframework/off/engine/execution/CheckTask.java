package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.util.Objects;

/**
 * One statement handed to a {@link CheckRunner}: a statement with a registered check and its new,
 * empty output directory.
 *
 * @param index the statement's index in the call
 * @param statement the statement
 * @param outputDirectory the statement's output directory (exists and is empty)
 */
public record CheckTask(int index, CheckStatement statement, Path outputDirectory) {

  /** Checks the components. */
  public CheckTask {
    if (index < 0) {
      throw new IllegalArgumentException("index must not be negative");
    }
    Objects.requireNonNull(statement, "statement");
    Objects.requireNonNull(outputDirectory, "outputDirectory");
  }
}
