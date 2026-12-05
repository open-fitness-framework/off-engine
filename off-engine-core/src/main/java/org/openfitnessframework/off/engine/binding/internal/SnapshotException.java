package org.openfitnessframework.off.engine.binding.internal;

import java.util.Objects;
import org.openfitnessframework.off.engine.binding.BindingCode;

/**
 * Stops reading a snapshot because nothing reliable can be said about it: a file changed while it
 * was read, or it cannot be read. Turned into a violation by the engine.
 */
public final class SnapshotException extends Exception {

  private static final long serialVersionUID = 1L;

  /** The code of the violation. */
  private final BindingCode code;

  /** The relative path of the entry, {@code ""} for the root. */
  private final String path;

  /**
   * Creates the exception.
   *
   * @param code the violation code
   * @param path the relative path of the entry
   * @param message English description, without record contents
   */
  public SnapshotException(BindingCode code, String path, String message) {
    super(message, null, false, false);
    this.code = Objects.requireNonNull(code, "code");
    this.path = Objects.requireNonNull(path, "path");
  }

  /**
   * Returns the code.
   *
   * @return the violation code
   */
  public BindingCode code() {
    return code;
  }

  /**
   * Returns the path.
   *
   * @return the relative path of the entry
   */
  public String path() {
    return path;
  }
}
