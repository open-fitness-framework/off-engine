package org.openfitnessframework.off.engine.keys;

import java.util.Objects;

/**
 * The checked current key and key history, ready for signing.
 *
 * @param current the current signing key, whose test signature was verified
 * @param history the previous public keys
 */
public record LoadedKeys(SigningKey current, KeyHistory history) {

  /** Checks that no component is {@code null}. */
  public LoadedKeys {
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(history, "history");
  }

  /**
   * The JWKS as deterministic bytes.
   *
   * @return the JWKS
   * @see PublicJwks#jwksBytes(SigningKey, KeyHistory)
   */
  public byte[] jwksBytes() {
    return PublicJwks.jwksBytes(current, history);
  }
}
