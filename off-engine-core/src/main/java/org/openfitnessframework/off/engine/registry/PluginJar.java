package org.openfitnessframework.off.engine.registry;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.Digest;

/**
 * One JAR of the plug-in directory as the registry read it (PROJ-19).
 *
 * @param fileName the file name of the JAR (without directory)
 * @param sha256 the SHA-256 of the JAR file's bytes
 * @param checkIds the ids of the checks its manifest declares, in manifest order
 */
public record PluginJar(String fileName, Digest sha256, List<String> checkIds) {

  /** Checks the components and copies the list. */
  public PluginJar {
    Objects.requireNonNull(fileName, "fileName");
    Objects.requireNonNull(sha256, "sha256");
    checkIds = List.copyOf(checkIds);
  }

  /**
   * The JAR as one line of text for logs and output.
   *
   * @return {@code <file name> sha-256:<hex>}
   */
  public String describe() {
    return fileName + " " + sha256.algorithm() + ":" + sha256.value();
  }
}
