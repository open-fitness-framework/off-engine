package org.openfitnessframework.off.engine.keys;

import java.nio.file.Path;
import java.util.Objects;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.Signer;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.json.JsonObject;

/**
 * The loaded current signing key. Holds the private key only inside off-core's {@link
 * SoftwareSigner}; {@link #toString()} shows only the {@code kid} and the thumbprint.
 */
public final class SigningKey {

  private final Path file;
  private final String kid;
  private final SoftwareSigner signer;
  private final String thumbprint;

  SigningKey(Path file, String kid, SoftwareSigner signer) {
    this.file = Objects.requireNonNull(file, "file");
    this.kid = Objects.requireNonNull(kid, "kid");
    this.signer = Objects.requireNonNull(signer, "signer");
    this.thumbprint = Thumbprints.of(signer.p256PublicKey());
  }

  /**
   * The key file it was read from.
   *
   * @return the path
   */
  public Path file() {
    return file;
  }

  /**
   * The key id, {@code <issuer>#key-…}.
   *
   * @return the {@code kid}
   */
  public String kid() {
    return kid;
  }

  /**
   * The public key.
   *
   * @return the P-256 public key
   */
  public P256PublicKey publicKey() {
    return signer.p256PublicKey();
  }

  /**
   * The RFC 7638 thumbprint of the public key.
   *
   * @return the thumbprint
   */
  public String thumbprint() {
    return thumbprint;
  }

  /**
   * The public JWK as published in the JWKS.
   *
   * @return the public JWK
   */
  public JsonObject publicJwk() {
    return PublicJwks.publicJwk(kid, publicKey());
  }

  /**
   * The signer (ES256, off-core's {@link SoftwareSigner}).
   *
   * @return the signer
   */
  public Signer signer() {
    return signer;
  }

  @Override
  public String toString() {
    return "SigningKey[kid=" + kid + ", thumbprint=" + thumbprint + "]";
  }
}
