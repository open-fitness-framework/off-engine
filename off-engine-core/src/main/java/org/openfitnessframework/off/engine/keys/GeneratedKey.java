package org.openfitnessframework.off.engine.keys;

import java.nio.file.Path;
import java.util.Objects;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.json.JsonObject;

/**
 * The public facts of a key written by {@code generate} or {@code import}.
 *
 * @param file the private key file that was written
 * @param kid the key id
 * @param publicKey the public key
 */
public record GeneratedKey(Path file, String kid, P256PublicKey publicKey) {

  /** Checks that no component is {@code null}. */
  public GeneratedKey {
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(kid, "kid");
    Objects.requireNonNull(publicKey, "publicKey");
  }

  /**
   * The RFC 7638 thumbprint.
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
