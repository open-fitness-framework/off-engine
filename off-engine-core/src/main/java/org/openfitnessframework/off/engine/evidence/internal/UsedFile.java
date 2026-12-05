package org.openfitnessframework.off.engine.evidence.internal;

import java.nio.file.Path;
import java.util.Objects;
import org.openfitnessframework.off.core.model.EvidenceItem;

/**
 * An accepted evidence file of a record that fits the limits.
 *
 * @param item the evidence item off-core built from the bytes (its id is replaced when the report's
 *     items are numbered)
 * @param size the size in bytes
 * @param source the file in the statement's output directory
 */
public record UsedFile(EvidenceItem item, long size, Path source) {

  /** Checks that no component is {@code null}. */
  public UsedFile {
    Objects.requireNonNull(item, "item");
    Objects.requireNonNull(source, "source");
  }

  /**
   * The SHA-256 hex of the bytes.
   *
   * @return the hex value
   */
  public String hex() {
    return item.resource().digest().value();
  }
}
