package org.openfitnessframework.off.engine.server.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The token of {@code /health} (PROJ-3 AC-3, AC-14): a request must send {@code Authorization:
 * Bearer <token>}. The presented and the expected token are both hashed with SHA-256 and the hashes
 * compared with {@link MessageDigest#isEqual}, so neither the content nor the length of the token
 * leaks through the time a comparison takes. The token is never logged.
 */
public final class HealthToken {

  private static final String BEARER = "bearer ";

  private final byte @Nullable [] expected;

  /**
   * Creates the token check.
   *
   * @param token the expected token, or {@code null} when none is configured (then no request is
   *     accepted)
   */
  public HealthToken(@Nullable String token) {
    this.expected = token == null || token.isEmpty() ? null : sha256(token);
  }

  /**
   * Whether a token is configured.
   *
   * @return {@code true} if requests can be accepted
   */
  public boolean isConfigured() {
    return expected != null;
  }

  /**
   * Whether the {@code Authorization} header carries the token.
   *
   * @param authorization the header, or {@code null}
   * @return {@code true} only for {@code Bearer <token>} with the configured token
   */
  public boolean accepts(@Nullable String authorization) {
    byte[] want = expected;
    if (want == null || authorization == null) {
      return false;
    }
    if (authorization.length() <= BEARER.length()
        || !authorization.substring(0, BEARER.length()).toLowerCase(Locale.ROOT).equals(BEARER)) {
      return false;
    }
    String presented = authorization.substring(BEARER.length()).strip();
    return MessageDigest.isEqual(want, sha256(presented));
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
