package org.openfitnessframework.off.engine.keys;

import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/** Small helpers for reading JSON members. */
final class JsonMembers {

  /** Names of private or symmetric key members of a JWK (RFC 7518 §6.2.2, §6.3.2, §6.4.1). */
  static final java.util.Set<String> PRIVATE_MEMBERS =
      java.util.Set.of("d", "p", "q", "dp", "dq", "qi", "oth", "k");

  private JsonMembers() {}

  static @Nullable String text(Map<String, JsonValue> members, String name) {
    return members.get(name) instanceof JsonString s ? s.value() : null;
  }

  static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
