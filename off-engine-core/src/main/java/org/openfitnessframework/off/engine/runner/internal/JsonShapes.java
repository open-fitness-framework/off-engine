package org.openfitnessframework.off.engine.runner.internal;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;

/**
 * Small strict readers for the shapes of the protocol schema; each problem is recorded as a
 * violation code with a JSON Pointer.
 */
final class JsonShapes {

  static final Pattern ABSOLUTE_URI =
      Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:.*", Pattern.DOTALL);
  static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");

  /** One problem: a violation code and where. */
  record Problem(ViolationCode code, String pointer, String message) {}

  private final List<Problem> problems;

  JsonShapes(List<Problem> problems) {
    this.problems = problems;
  }

  void add(ViolationCode code, String pointer, String message) {
    problems.add(new Problem(code, pointer, message));
  }

  @Nullable JsonObject object(@Nullable JsonValue value, String pointer) {
    if (value instanceof JsonObject object) {
      return object;
    }
    add(ViolationCode.WRONG_JSON_TYPE, pointer, "must be an object");
    return null;
  }

  @Nullable JsonArray array(@Nullable JsonValue value, String pointer) {
    if (value instanceof JsonArray array) {
      return array;
    }
    add(ViolationCode.WRONG_JSON_TYPE, pointer, "must be an array");
    return null;
  }

  @Nullable String string(@Nullable JsonValue value, String pointer) {
    if (value instanceof JsonString string) {
      return string.value();
    }
    add(ViolationCode.WRONG_JSON_TYPE, pointer, "must be a string");
    return null;
  }

  /** Records missing required and unknown members; returns whether all required ones are there. */
  boolean members(JsonObject object, String pointer, Set<String> required, Set<String> allowed) {
    boolean complete = true;
    for (String name : required) {
      if (!object.members().containsKey(name)) {
        add(ViolationCode.MISSING_MEMBER, pointer, "missing member " + name);
        complete = false;
      }
    }
    for (String name : object.members().keySet()) {
      if (!allowed.contains(name)) {
        add(ViolationCode.UNKNOWN_MEMBER, pointer + "/" + escape(name), "unknown member");
      }
    }
    return complete;
  }

  @Nullable ArtifactRef artifactRef(@Nullable JsonValue value, String pointer) {
    JsonObject object = object(value, pointer);
    if (object == null
        || !members(object, pointer, Set.of("id", "digest"), Set.of("id", "digest"))) {
      return null;
    }
    String id = string(object.members().get("id"), pointer + "/id");
    if (id != null && !ABSOLUTE_URI.matcher(id).matches()) {
      add(ViolationCode.INVALID_URI, pointer + "/id", "must be an absolute URI");
      id = null;
    }
    JsonObject digest = object(object.members().get("digest"), pointer + "/digest");
    String hex = null;
    if (digest != null
        && members(
            digest,
            pointer + "/digest",
            Set.of("algorithm", "value"),
            Set.of("algorithm", "value"))) {
      String algorithm = string(digest.members().get("algorithm"), pointer + "/digest/algorithm");
      if (algorithm != null && !algorithm.equals("sha-256")) {
        add(ViolationCode.INVALID_DIGEST, pointer + "/digest/algorithm", "must be sha-256");
      }
      hex = string(digest.members().get("value"), pointer + "/digest/value");
      if (hex != null && !HEX64.matcher(hex).matches()) {
        add(ViolationCode.INVALID_DIGEST, pointer + "/digest/value", "must be 64 hex digits");
        hex = null;
      }
      if (algorithm == null || !algorithm.equals("sha-256")) {
        hex = null;
      }
    }
    if (id == null || hex == null) {
      return null;
    }
    return new ArtifactRef(id, new Digest("sha-256", hex));
  }

  static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }

  static boolean isBlank(String value) {
    return value.isBlank();
  }
}
