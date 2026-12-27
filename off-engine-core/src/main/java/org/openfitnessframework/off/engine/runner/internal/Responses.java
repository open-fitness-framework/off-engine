package org.openfitnessframework.off.engine.runner.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.TypedValues;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/**
 * Reads a protocol v1 response (stdout of an external check) strictly, as {@code #/$defs/response}
 * of the protocol schema defines it, and maps it to the check result model (PROJ-11 AC-3, AC-5).
 */
public final class Responses {

  /** The largest response: 1 MiB. */
  public static final int MAX_BYTES = 1 << 20;

  private static final Set<String> ROOT =
      Set.of("protocol", "result", "details", "evidence", "limitations");
  private static final Set<String> TEST = Set.of("kind", "outcome", "reason");
  private static final Set<String> MEASUREMENT = Set.of("kind", "executionStatus", "value");
  private static final Set<String> VALUE = Set.of("type", "value", "unit");
  private static final Set<String> EVIDENCE = Set.of("path", "mediaType", "role", "description");
  private static final Pattern MEDIA_TYPE =
      Pattern.compile("^[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+$");

  private Responses() {}

  /**
   * Reads a response.
   *
   * @param bytes the bytes on stdout
   * @return {@link LaunchOutcome.Completed} or {@link LaunchOutcome.OutputInvalid} with the
   *     violation codes
   */
  public static LaunchOutcome read(byte[] bytes) {
    return read(bytes, CheckProtocol.ID);
  }

  /**
   * Reads a response of a check that speaks the given protocol (PROJ-24 AC-11: a v2 response is
   * read exactly as a v1 response, with the v2 id).
   *
   * @param bytes the bytes on stdout
   * @param protocol the protocol id the response must carry
   * @return {@link LaunchOutcome.Completed} or {@link LaunchOutcome.OutputInvalid} with the
   *     violation codes
   */
  public static LaunchOutcome read(byte[] bytes, String protocol) {
    if (bytes.length > MAX_BYTES) {
      return invalid(List.of(ViolationCode.RESOURCE_LIMIT.name()));
    }
    if (bytes.length == 0) {
      return invalid(List.of(ViolationCode.JSON_SYNTAX.name()));
    }
    Validation<JsonValue> json =
        OffJson.parse(bytes, JsonLimits.DEFAULTS.withMaxDocumentBytes(MAX_BYTES));
    if (!json.isValid()) {
      return invalid(json.violations().stream().map(v -> v.code().name()).toList());
    }
    List<JsonShapes.Problem> problems = new ArrayList<>();
    CheckResult result = new Reader(new JsonShapes(problems), protocol).response(json.value());
    if (result == null || !problems.isEmpty()) {
      List<String> codes = problems.stream().map(p -> p.code().name()).toList();
      return invalid(codes.isEmpty() ? List.of(ViolationCode.INVALID_VALUE.name()) : codes);
    }
    return new LaunchOutcome.Completed(result);
  }

  /**
   * Writes a check result as a protocol v1 response, the form in which the check runner reports the
   * raw result of a Java check (PROJ-14 AC-7). Nothing is validated here: {@link #read} on the
   * other side does that.
   *
   * @param result the result
   * @return the response document
   */
  public static JsonObject write(CheckResult result) {
    Map<String, JsonValue> root = new LinkedHashMap<>();
    root.put("protocol", new JsonString(CheckProtocol.ID));
    Map<String, JsonValue> body = new LinkedHashMap<>();
    switch (result) {
      case CheckResult.Test test -> {
        body.put("kind", new JsonString("test"));
        body.put("outcome", new JsonString(test.outcome().specName()));
        ResultReason reason = test.reason();
        if (reason != null) {
          body.put("reason", new JsonString(reason.specName()));
        }
      }
      case CheckResult.Measurement measurement -> {
        body.put("kind", new JsonString("measurement"));
        body.put("executionStatus", new JsonString(measurement.status().specName()));
        TypedValue value = measurement.value();
        if (value != null) {
          Map<String, JsonValue> typed = new LinkedHashMap<>();
          typed.put("type", new JsonString(value.type().specName()));
          typed.put(
              "value",
              value.type() == ValueType.BOOLEAN
                  ? new JsonBoolean(value.booleanValue())
                  : new JsonString(value.value()));
          String unit = value.unit();
          if (unit != null) {
            typed.put("unit", new JsonString(unit));
          }
          body.put("value", new JsonObject(typed));
        }
      }
    }
    root.put("result", new JsonObject(body));
    JsonObject details = result.details();
    if (details != null) {
      root.put("details", details);
    }
    List<JsonValue> evidence = new ArrayList<>();
    for (EvidenceFile file : result.evidence()) {
      Map<String, JsonValue> item = new LinkedHashMap<>();
      item.put("path", new JsonString(file.path()));
      item.put("mediaType", new JsonString(file.mediaType()));
      item.put("role", new JsonString(file.role().specName()));
      String description = file.description();
      if (description != null) {
        item.put("description", new JsonString(description));
      }
      evidence.add(new JsonObject(item));
    }
    if (!evidence.isEmpty()) {
      root.put("evidence", new JsonArray(evidence));
    }
    if (!result.limitations().isEmpty()) {
      root.put(
          "limitations",
          new JsonArray(
              result.limitations().stream().map(l -> (JsonValue) new JsonString(l)).toList()));
    }
    return new JsonObject(root);
  }

  private static LaunchOutcome invalid(List<String> codes) {
    return new LaunchOutcome.OutputInvalid(List.copyOf(new TreeSet<>(codes)));
  }

  private record Reader(JsonShapes shapes, String expectedProtocol) {

    @Nullable CheckResult response(JsonValue json) {
      JsonObject root = shapes.object(json, "");
      if (root == null || !shapes.members(root, "", Set.of("protocol", "result"), ROOT)) {
        return null;
      }
      String protocol = shapes.string(root.members().get("protocol"), "/protocol");
      if (protocol != null && !protocol.equals(expectedProtocol)) {
        shapes.add(ViolationCode.INVALID_VALUE, "/protocol", "another protocol");
      }
      JsonObject details = null;
      JsonValue detailsJson = root.members().get("details");
      if (detailsJson != null) {
        details = shapes.object(detailsJson, "/details");
      }
      List<EvidenceFile> evidence = evidence(root.members().get("evidence"));
      List<String> limitations = limitations(root.members().get("limitations"));
      JsonObject result = shapes.object(root.members().get("result"), "/result");
      if (result == null) {
        return null;
      }
      JsonValue kindJson = result.members().get("kind");
      String kind = kindJson == null ? null : shapes.string(kindJson, "/result/kind");
      if (kindJson == null) {
        shapes.add(ViolationCode.MISSING_MEMBER, "/result", "missing member kind");
        return null;
      }
      if ("test".equals(kind)) {
        return test(result, details, evidence, limitations);
      }
      if ("measurement".equals(kind)) {
        return measurement(result, details, evidence, limitations);
      }
      if (kind != null) {
        shapes.add(ViolationCode.INVALID_ENUM_VALUE, "/result/kind", "must be test or measurement");
      }
      return null;
    }

    private @Nullable CheckResult test(
        JsonObject result,
        @Nullable JsonObject details,
        List<EvidenceFile> evidence,
        List<String> limitations) {
      if (!shapes.members(result, "/result", Set.of("kind", "outcome"), TEST)) {
        return null;
      }
      String outcomeText = shapes.string(result.members().get("outcome"), "/result/outcome");
      Outcome outcome = outcomeText == null ? null : Outcome.fromSpecName(outcomeText).orElse(null);
      if (outcomeText != null && outcome == null) {
        shapes.add(ViolationCode.INVALID_ENUM_VALUE, "/result/outcome", "unknown outcome");
      }
      ResultReason reason = null;
      JsonValue reasonJson = result.members().get("reason");
      if (reasonJson != null) {
        String text = shapes.string(reasonJson, "/result/reason");
        reason = text == null ? null : ResultReason.fromSpecName(text).orElse(null);
        if (text != null && reason == null) {
          shapes.add(ViolationCode.INVALID_ENUM_VALUE, "/result/reason", "unknown reason");
        }
      }
      return outcome == null
          ? null
          : new CheckResult.Test(outcome, reason, details, evidence, limitations);
    }

    private @Nullable CheckResult measurement(
        JsonObject result,
        @Nullable JsonObject details,
        List<EvidenceFile> evidence,
        List<String> limitations) {
      if (!shapes.members(result, "/result", Set.of("kind", "executionStatus"), MEASUREMENT)) {
        return null;
      }
      String statusText =
          shapes.string(result.members().get("executionStatus"), "/result/executionStatus");
      ExecutionStatus status =
          statusText == null ? null : ExecutionStatus.fromSpecName(statusText).orElse(null);
      if (statusText != null && status == null) {
        shapes.add(
            ViolationCode.INVALID_ENUM_VALUE,
            "/result/executionStatus",
            "unknown execution status");
      }
      TypedValue value = null;
      JsonValue valueJson = result.members().get("value");
      if (valueJson != null) {
        value = value(valueJson);
      }
      return status == null
          ? null
          : new CheckResult.Measurement(status, value, details, evidence, limitations);
    }

    private @Nullable TypedValue value(JsonValue json) {
      JsonObject object = shapes.object(json, "/result/value");
      if (object == null
          || !shapes.members(object, "/result/value", Set.of("type", "value"), VALUE)) {
        return null;
      }
      JsonValue unit = object.members().get("unit");
      if (unit != null) {
        String text = shapes.string(unit, "/result/value/unit");
        if (text != null && !JsonShapes.ABSOLUTE_URI.matcher(text).matches()) {
          shapes.add(ViolationCode.INVALID_URI, "/result/value/unit", "must be an absolute URI");
        }
      }
      Validation<TypedValue> parsed = TypedValues.parse(object, "/result/value");
      if (!parsed.isValid()) {
        parsed.violations().forEach(v -> shapes.add(v.code(), v.pointer(), v.message()));
        return null;
      }
      return parsed.value();
    }

    private List<EvidenceFile> evidence(@Nullable JsonValue json) {
      if (json == null) {
        return List.of();
      }
      JsonArray array = shapes.array(json, "/evidence");
      if (array == null) {
        return List.of();
      }
      List<EvidenceFile> files = new ArrayList<>();
      for (int i = 0; i < array.elements().size(); i++) {
        String pointer = "/evidence/" + i;
        JsonObject item = shapes.object(array.elements().get(i), pointer);
        if (item == null
            || !shapes.members(item, pointer, Set.of("path", "mediaType", "role"), EVIDENCE)) {
          continue;
        }
        String path = shapes.string(item.members().get("path"), pointer + "/path");
        if (path != null && path.isEmpty()) {
          shapes.add(ViolationCode.INVALID_PATH, pointer + "/path", "must not be empty");
          path = null;
        }
        String mediaType = shapes.string(item.members().get("mediaType"), pointer + "/mediaType");
        if (mediaType != null && !MEDIA_TYPE.matcher(mediaType).matches()) {
          shapes.add(ViolationCode.INVALID_MEDIA_TYPE, pointer + "/mediaType", "not type/subtype");
          mediaType = null;
        }
        String roleText = shapes.string(item.members().get("role"), pointer + "/role");
        EvidenceRole role =
            roleText == null ? null : EvidenceRole.fromSpecName(roleText).orElse(null);
        if (roleText != null && role == null) {
          shapes.add(ViolationCode.INVALID_ENUM_VALUE, pointer + "/role", "unknown role");
        }
        String description = null;
        JsonValue descriptionJson = item.members().get("description");
        if (descriptionJson != null) {
          description = shapes.string(descriptionJson, pointer + "/description");
        }
        if (path != null && mediaType != null && role != null) {
          files.add(new EvidenceFile(path, mediaType, role, description));
        }
      }
      return List.copyOf(files);
    }

    private List<String> limitations(@Nullable JsonValue json) {
      if (json == null) {
        return List.of();
      }
      JsonArray array = shapes.array(json, "/limitations");
      if (array == null) {
        return List.of();
      }
      List<String> lines = new ArrayList<>();
      for (int i = 0; i < array.elements().size(); i++) {
        JsonValue item = array.elements().get(i);
        if (item instanceof JsonString line) {
          lines.add(line.value());
        } else {
          shapes.add(ViolationCode.WRONG_JSON_TYPE, "/limitations/" + i, "must be a string");
        }
      }
      return List.copyOf(lines);
    }
  }
}
