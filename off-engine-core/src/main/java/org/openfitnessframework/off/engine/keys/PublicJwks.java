package org.openfitnessframework.off.engine.keys;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/** Public JWKs and the JWKS of the issuer. */
public final class PublicJwks {

  private PublicJwks() {}

  /**
   * The public JWK of a key as published: {@code kty}, {@code crv}, {@code x}, {@code y}, {@code
   * kid}, {@code alg} {@code ES256} and {@code use} {@code sig}.
   *
   * @param kid the key id
   * @param key the public key
   * @return the JWK
   */
  public static JsonObject publicJwk(String kid, P256PublicKey key) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("kty", new JsonString("EC"));
    members.put("crv", new JsonString("P-256"));
    members.put("x", new JsonString(key.x()));
    members.put("y", new JsonString(key.y()));
    members.put("kid", new JsonString(kid));
    members.put("alg", new JsonString("ES256"));
    members.put("use", new JsonString("sig"));
    return new JsonObject(members);
  }

  /**
   * The JWKS with the current key and every history key, sorted by {@code kid}.
   *
   * @param current the current signing key
   * @param history the previous keys
   * @return the JWKS
   */
  public static JsonObject jwks(SigningKey current, KeyHistory history) {
    record Entry(String kid, P256PublicKey key) {}
    List<Entry> entries =
        new java.util.ArrayList<>(List.of(new Entry(current.kid(), current.publicKey())));
    for (HistoryEntry entry : history.entries()) {
      entries.add(new Entry(entry.kid(), entry.publicKey()));
    }
    entries.sort(Comparator.comparing(Entry::kid));
    List<JsonValue> keys =
        entries.stream().map(e -> (JsonValue) publicJwk(e.kid(), e.key())).toList();
    return new JsonObject(Map.of("keys", new JsonArray(keys)));
  }

  /**
   * The JWKS as deterministic bytes (JSON Canonicalization Scheme, RFC 8785): the same keys always
   * give the same bytes.
   *
   * @param current the current signing key
   * @param history the previous keys
   * @return the UTF-8 bytes of the JWKS
   */
  public static byte[] jwksBytes(SigningKey current, KeyHistory history) {
    return Jcs.write(jwks(current, history)).value();
  }
}
