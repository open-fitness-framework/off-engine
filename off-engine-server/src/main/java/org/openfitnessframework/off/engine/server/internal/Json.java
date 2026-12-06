package org.openfitnessframework.off.engine.server.internal;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.EngineViolation;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** JSON output of the HTTP API (Jackson 3). */
public final class Json {

  /** The mapper of the HTTP API. */
  public static final JsonMapper MAPPER = JsonMapper.builder().build();

  private Json() {}

  /**
   * A new empty object.
   *
   * @return the object
   */
  public static ObjectNode object() {
    return MAPPER.createObjectNode();
  }

  /**
   * Writes a node as UTF-8 bytes.
   *
   * @param node the node
   * @return the bytes
   */
  public static byte[] bytes(Object node) {
    return MAPPER.writeValueAsBytes(node);
  }

  /**
   * Puts a time (RFC 3339, UTC) or {@code null}.
   *
   * @param node the object
   * @param name the member
   * @param time the time, or {@code null}
   */
  public static void putTime(ObjectNode node, String name, @Nullable Instant time) {
    if (time == null) {
      node.putNull(name);
    } else {
      node.put(name, time.toString());
    }
  }

  /**
   * Adds the violations of the engine to an array: {@code code}, {@code pointer} (a JSON Pointer
   * into the order), {@code message} and, for a violation in another document than the order,
   * {@code input} and {@code location} (e.g. the path of a file in the snapshot).
   *
   * @param array the array
   * @param violations the violations
   */
  public static void addViolations(ArrayNode array, Iterable<EngineViolation> violations) {
    for (EngineViolation v : violations) {
      ObjectNode node = array.addObject();
      node.put("code", v.code());
      node.put("pointer", pointer(v));
      node.put("message", v.message());
      if (!v.input().equals(EngineViolation.ORDER)) {
        node.put("input", v.input());
        if (!v.location().isEmpty()) {
          node.put("location", v.location());
        }
      }
    }
  }

  /**
   * The JSON Pointer into the order a violation belongs to.
   *
   * @param v the violation
   * @return the pointer, {@code ""} for the whole order
   */
  static String pointer(EngineViolation v) {
    return switch (v.input()) {
      case EngineViolation.ORDER -> v.location();
      case EngineViolation.PROFILE -> "/profile";
      case EngineViolation.SNAPSHOT -> "/snapshot/location";
      case EngineViolation.BINDING -> "/snapshot/binding";
      case EngineViolation.MANIFEST -> "/snapshot/manifest";
      case EngineViolation.ASSET_ID -> "/snapshot/assetId";
      case EngineViolation.REPRESENTATION_ID -> "/snapshot/representationId";
      case EngineViolation.SNAPSHOT_ID -> "/snapshot/snapshotId";
      default -> "";
    };
  }
}
