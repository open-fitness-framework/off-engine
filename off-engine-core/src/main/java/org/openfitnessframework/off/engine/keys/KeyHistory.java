package org.openfitnessframework.off.engine.keys;

import java.util.List;
import org.openfitnessframework.off.core.jose.P256PublicKey;

/**
 * The previous public keys of the issuer, in the order of the history file.
 *
 * @param entries the entries
 */
public record KeyHistory(List<HistoryEntry> entries) {

  /** Copies the entries. */
  public KeyHistory {
    entries = List.copyOf(entries);
  }

  /**
   * A history without keys.
   *
   * @return the empty history
   */
  public static KeyHistory empty() {
    return new KeyHistory(List.of());
  }

  /**
   * Whether a {@code kid} is in the history.
   *
   * @param kid the key id
   * @return {@code true} if an entry has it
   */
  public boolean containsKid(String kid) {
    return entries.stream().anyMatch(e -> e.kid().equals(kid));
  }

  /**
   * Whether a public key is in the history.
   *
   * @param key the public key
   * @return {@code true} if an entry has it
   */
  public boolean containsKey(P256PublicKey key) {
    return entries.stream().anyMatch(e -> e.publicKey().equals(key));
  }
}
