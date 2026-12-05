package org.openfitnessframework.off.engine;

import java.util.Objects;

/**
 * One problem found while reading configuration or keys.
 *
 * <p>Messages never contain key material or the contents of files.
 *
 * @param code the stable code
 * @param source where the value came from, e.g. {@code option --issuer}, {@code environment
 *     OFE_ISSUER}, {@code file /etc/ofe/ofe.yaml (issuer)} or the path of a key file
 * @param message an English description
 */
public record Problem(OfeCode code, String source, String message) {

  /** Checks that no component is {@code null}. */
  public Problem {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(message, "message");
  }

  /**
   * Formats the problem for a diagnostic line.
   *
   * @return {@code CODE [source]: message}
   */
  @Override
  public String toString() {
    return code + " [" + source + "]: " + message;
  }
}
