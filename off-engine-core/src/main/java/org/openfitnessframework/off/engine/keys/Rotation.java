package org.openfitnessframework.off.engine.keys;

import java.nio.file.Path;
import java.util.Objects;

/**
 * The result of a key rotation.
 *
 * @param retired the previous key as it was added to the history
 * @param newKid the {@code kid} of the new key, the one to configure next
 * @param newThumbprint the thumbprint of the new key
 * @param history the history file that was written
 */
public record Rotation(HistoryEntry retired, String newKid, String newThumbprint, Path history) {

  /** Checks that no component is {@code null}. */
  public Rotation {
    Objects.requireNonNull(retired, "retired");
    Objects.requireNonNull(newKid, "newKid");
    Objects.requireNonNull(newThumbprint, "newThumbprint");
    Objects.requireNonNull(history, "history");
  }
}
