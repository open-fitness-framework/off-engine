package org.openfitnessframework.off.engine.keys;

import java.time.Instant;
import java.util.Objects;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.json.JsonObject;

/**
 * A previous public key in the key history.
 *
 * @param kid the key id
 * @param publicKey the public key
 * @param createdAt when the key was created
 * @param retiredAt when the key was replaced by a newer one
 */
public record HistoryEntry(
    String kid, P256PublicKey publicKey, Instant createdAt, Instant retiredAt) {

  /** Checks that no component is {@code null}. */
  public HistoryEntry {
    Objects.requireNonNull(kid, "kid");
    Objects.requireNonNull(publicKey, "publicKey");
    Objects.requireNonNull(createdAt, "createdAt");
    Objects.requireNonNull(retiredAt, "retiredAt");
  }

  /**
   * The RFC 7638 thumbprint of the public key.
   *
   * @return the thumbprint
   */
  public String thumbprint() {
    return Thumbprints.of(publicKey);
  }

  /**
   * The public JWK as published in the JWKS.
   *
   * @return the public JWK
   */
  public JsonObject publicJwk() {
    return PublicJwks.publicJwk(kid, publicKey);
  }
}
