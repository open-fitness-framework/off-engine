package org.openfitnessframework.off.engine.keys;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import org.openfitnessframework.off.core.jose.P256PublicKey;

/**
 * RFC 7638 JWK thumbprints: SHA-256 over {@code {"crv":"P-256","kty":"EC","x":…,"y":…}} (the
 * required members in lexicographic order, no whitespace), base64url without padding.
 */
public final class Thumbprints {

  private Thumbprints() {}

  /**
   * The thumbprint of a P-256 public key.
   *
   * @param key the public key
   * @return the base64url SHA-256 thumbprint
   */
  public static String of(P256PublicKey key) {
    String members =
        "{\"crv\":\"P-256\",\"kty\":\"EC\",\"x\":\"" + key.x() + "\",\"y\":\"" + key.y() + "\"}";
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(members.getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
