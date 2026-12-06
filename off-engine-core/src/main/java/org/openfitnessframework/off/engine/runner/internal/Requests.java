package org.openfitnessframework.off.engine.runner.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.spi.CheckContext;

/** Writes the protocol v1 request of one statement (PROJ-11 AC-2). */
public final class Requests {

  private Requests() {}

  /**
   * The request as a JSON tree.
   *
   * @param check the check
   * @param context the statement's input
   * @return the request, valid against {@code #/$defs/request} of the protocol schema
   */
  public static JsonObject request(ExternalCheck check, CheckContext context) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("protocol", new JsonString(CheckProtocol.ID));
    Map<String, JsonValue> checkMembers = new LinkedHashMap<>();
    checkMembers.put("id", new JsonString(check.id()));
    checkMembers.put("version", new JsonString(check.version()));
    members.put("check", new JsonObject(checkMembers));
    members.put("definition", context.definitionRef().toJson());
    members.put("definitionDocument", definitionDocument(check, context));
    members.put("parameters", context.parameters());
    JsonObject configuration = context.configuration();
    if (configuration != null) {
      members.put("configuration", configuration);
    }
    members.put("snapshot", snapshot(context));
    members.put("outputDir", new JsonString(context.outputDirectory().toAbsolutePath().toString()));
    members.put("deadline", new JsonString(deadline(context.deadline())));
    return new JsonObject(members);
  }

  /**
   * The request as bytes (canonical JSON).
   *
   * @param check the check
   * @param context the statement's input
   * @return the UTF-8 bytes
   */
  public static byte[] bytes(ExternalCheck check, CheckContext context) {
    return Jcs.write(request(check, context)).value();
  }

  /** RFC 3339 in UTC, e.g. {@code 2026-12-06T10:00:00Z} or with fractional seconds. */
  static String deadline(Instant instant) {
    return DateTimeFormatter.ISO_INSTANT.format(instant);
  }

  private static JsonValue definitionDocument(ExternalCheck check, CheckContext context) {
    byte[] bytes = check.definitionBytes(context.definitionRef()).orElse(null);
    if (bytes != null) {
      Validation<JsonValue> parsed = OffJson.parse(bytes);
      if (parsed.isValid()) {
        return parsed.value();
      }
    }
    return context.definition().toJson();
  }

  private static JsonObject snapshot(CheckContext context) {
    Path root = context.snapshot().toAbsolutePath();
    Map<String, JsonValue> members = new LinkedHashMap<>();
    if (Files.isDirectory(root) || !context.files().isEmpty()) {
      members.put("digestKind", new JsonString("manifest"));
      members.put("root", new JsonString(root.toString()));
      List<JsonValue> files =
          context.files().stream().map(f -> (JsonValue) new JsonString(f)).toList();
      members.put("files", new JsonArray(files));
    } else {
      members.put("digestKind", new JsonString("content"));
      members.put("path", new JsonString(root.toString()));
    }
    return new JsonObject(members);
  }
}
