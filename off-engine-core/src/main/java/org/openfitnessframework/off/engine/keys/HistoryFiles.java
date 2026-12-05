package org.openfitnessframework.off.engine.keys;

import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

/**
 * The key history file: {@code {"keys": [{"kid", "jwk": {kty, crv, x, y}, "createdAt",
 * "retiredAt"}, …]}}, written as JCS.
 */
final class HistoryFiles {

  private static final Set<String> ENTRY_MEMBERS = Set.of("kid", "jwk", "createdAt", "retiredAt");
  private static final Set<String> JWK_MEMBERS = Set.of("kty", "crv", "x", "y", "alg", "use");

  private HistoryFiles() {}

  static Checked<KeyHistory> read(byte[] bytes, Path file, String issuer) {
    String source = "file " + file;
    var parsed = OffJson.parse(bytes);
    if (!parsed.isValid()
        || !(parsed.value() instanceof JsonObject root)
        || root.members().size() != 1
        || !(root.members().get("keys") instanceof JsonArray keys)) {
      return Checked.failed(
          OfeCode.INVALID_KEY_HISTORY,
          source,
          "the key history must be a strict JSON object {\"keys\": [ … ]}");
    }
    List<Problem> problems = new ArrayList<>();
    List<HistoryEntry> entries = new ArrayList<>();
    Set<String> kids = new HashSet<>();
    for (int i = 0; i < keys.elements().size(); i++) {
      String entrySource = source + " /keys/" + i;
      HistoryEntry entry = entry(keys.elements().get(i), entrySource, issuer, problems);
      if (entry == null) {
        continue;
      }
      if (!kids.add(entry.kid())) {
        problems.add(
            new Problem(
                OfeCode.DUPLICATE_KID,
                entrySource,
                "kid \"" + JsonMembers.printable(entry.kid()) + "\" is in the history twice"));
        continue;
      }
      entries.add(entry);
    }
    return problems.isEmpty() ? Checked.ok(new KeyHistory(entries)) : Checked.failed(problems);
  }

  private static @Nullable HistoryEntry entry(
      JsonValue value, String source, String issuer, List<Problem> problems) {
    if (!(value instanceof JsonObject object)) {
      problems.add(new Problem(OfeCode.INVALID_KEY_HISTORY, source, "an entry must be an object"));
      return null;
    }
    Map<String, JsonValue> members = object.members();
    JsonValue jwkValue = members.get("jwk");
    Map<String, JsonValue> jwk =
        jwkValue instanceof JsonObject jwkObject ? jwkObject.members() : Map.of();
    for (String name : JsonMembers.PRIVATE_MEMBERS) {
      if (members.containsKey(name) || jwk.containsKey(name)) {
        problems.add(
            new Problem(
                OfeCode.PRIVATE_KEY_IN_HISTORY,
                source,
                "the history entry contains the private member \""
                    + name
                    + "\"; the history holds public keys only"));
        return null;
      }
    }
    int before = problems.size();
    for (String name : members.keySet()) {
      if (!ENTRY_MEMBERS.contains(name)) {
        problems.add(
            new Problem(
                OfeCode.INVALID_KEY_HISTORY,
                source,
                "unknown member \"" + JsonMembers.printable(name) + "\""));
      }
    }
    String kid = JsonMembers.text(members, "kid");
    if (kid == null || kid.isEmpty()) {
      problems.add(new Problem(OfeCode.INVALID_KEY_HISTORY, source, "kid is missing"));
    } else if (!kid.startsWith(issuer + "#")) {
      problems.add(
          new Problem(
              OfeCode.KID_ISSUER_MISMATCH,
              source,
              "kid \""
                  + JsonMembers.printable(kid)
                  + "\" does not start with \""
                  + issuer
                  + "#\""));
    }
    P256PublicKey key = publicKey(jwkValue, jwk, source, problems);
    Instant createdAt = timestamp(members, "createdAt", source, problems);
    Instant retiredAt = timestamp(members, "retiredAt", source, problems);
    if (createdAt != null && retiredAt != null && retiredAt.isBefore(createdAt)) {
      problems.add(
          new Problem(OfeCode.INVALID_KEY_HISTORY, source, "retiredAt is before createdAt"));
    }
    if (problems.size() > before
        || kid == null
        || key == null
        || createdAt == null
        || retiredAt == null) {
      return null;
    }
    return new HistoryEntry(kid, key, createdAt, retiredAt);
  }

  private static @Nullable P256PublicKey publicKey(
      @Nullable JsonValue jwkValue,
      Map<String, JsonValue> jwk,
      String source,
      List<Problem> problems) {
    if (!(jwkValue instanceof JsonObject)) {
      problems.add(
          new Problem(OfeCode.INVALID_KEY_HISTORY, source, "jwk is missing or not an object"));
      return null;
    }
    boolean ok = true;
    for (String name : jwk.keySet()) {
      if (!JWK_MEMBERS.contains(name)) {
        problems.add(
            new Problem(
                OfeCode.INVALID_KEY_HISTORY,
                source,
                "unknown member \"" + JsonMembers.printable(name) + "\" in jwk"));
        ok = false;
      }
    }
    String alg = JsonMembers.text(jwk, "alg");
    if (jwk.containsKey("alg") && !"ES256".equals(alg)) {
      problems.add(new Problem(OfeCode.UNSUPPORTED_ALGORITHM, source, "jwk alg must be ES256"));
      ok = false;
    }
    if (jwk.containsKey("use") && !"sig".equals(JsonMembers.text(jwk, "use"))) {
      problems.add(new Problem(OfeCode.INVALID_KEY_HISTORY, source, "jwk use must be sig"));
      ok = false;
    }
    if (!"EC".equals(JsonMembers.text(jwk, "kty"))
        || !"P-256".equals(JsonMembers.text(jwk, "crv"))) {
      problems.add(
          new Problem(
              OfeCode.INVALID_KEY_HISTORY, source, "jwk must have kty \"EC\" and crv \"P-256\""));
      ok = false;
    }
    String x = JsonMembers.text(jwk, "x");
    String y = JsonMembers.text(jwk, "y");
    if (x == null || y == null) {
      problems.add(new Problem(OfeCode.INVALID_KEY_HISTORY, source, "jwk x or y is missing"));
      return null;
    }
    try {
      P256PublicKey key = P256PublicKey.fromCoordinates(x, y);
      return ok ? key : null;
    } catch (IllegalArgumentException e) {
      problems.add(
          new Problem(OfeCode.INVALID_KEY_HISTORY, source, "jwk is not a valid P-256 public key"));
      return null;
    }
  }

  private static @Nullable Instant timestamp(
      Map<String, JsonValue> members, String name, String source, List<Problem> problems) {
    String text = JsonMembers.text(members, name);
    if (text != null) {
      try {
        return OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
      } catch (DateTimeParseException e) {
        // reported below
      }
    }
    problems.add(
        new Problem(
            OfeCode.INVALID_KEY_HISTORY,
            source,
            name + " is missing or not an RFC 3339 timestamp"));
    return null;
  }

  static byte[] bytes(KeyHistory history) {
    List<JsonValue> keys = new ArrayList<>();
    for (HistoryEntry entry : history.entries()) {
      Map<String, JsonValue> jwk = new LinkedHashMap<>();
      jwk.put("kty", new JsonString("EC"));
      jwk.put("crv", new JsonString("P-256"));
      jwk.put("x", new JsonString(entry.publicKey().x()));
      jwk.put("y", new JsonString(entry.publicKey().y()));
      Map<String, JsonValue> members = new LinkedHashMap<>();
      members.put("kid", new JsonString(entry.kid()));
      members.put("jwk", new JsonObject(jwk));
      members.put("createdAt", new JsonString(format(entry.createdAt())));
      members.put("retiredAt", new JsonString(format(entry.retiredAt())));
      keys.add(new JsonObject(members));
    }
    return Jcs.write(new JsonObject(Map.of("keys", new JsonArray(keys)))).value();
  }

  static String format(Instant instant) {
    return DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS));
  }
}
