package org.openfitnessframework.off.engine.runner.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.runner.CheckProtocol;

/**
 * Reads a declaration ({@code check.json}) strictly, as {@code #/$defs/declaration} of the protocol
 * schema defines it (PROJ-11 AC-7, PROJ-24 AC-2 to AC-4). Whether the id is an absolute URI is left
 * to the registry ({@code INVALID_CHECK}, as for every check); a protocol other than v1 and v2 is
 * reported apart ({@code UNSUPPORTED_PROTOCOL}). {@code artifactParameters} is allowed in v2 only;
 * each entry must be a JSON Pointer ({@code *} segments allowed), listed once.
 */
public final class Declarations {

  /** The member of a v2 declaration that names the artifact pointers (PROJ-24). */
  public static final String ARTIFACT_PARAMETERS = "artifactParameters";

  /** The largest declaration: 1 MiB. */
  public static final int MAX_BYTES = 1 << 20;

  /** The largest {@code timeoutSeconds}: one week. */
  public static final long MAX_TIMEOUT_SECONDS = 7L * 24 * 3600;

  private static final Set<String> REQUIRED =
      Set.of("id", "version", "protocol", "definitions", "command");
  private static final Set<String> ALLOWED =
      Set.of(
          "id",
          "version",
          "protocol",
          "definitions",
          "command",
          "timeoutSeconds",
          ARTIFACT_PARAMETERS);

  /**
   * A read declaration.
   *
   * @param id the id (not yet checked as URI)
   * @param version the version
   * @param protocol the protocol, v1 or v2
   * @param definitions the declared definitions, in order, unique
   * @param command the command as declared
   * @param timeout {@code timeoutSeconds}, or {@code null}
   * @param artifactParameters the declared artifact pointers; empty for v1
   */
  public record Declaration(
      String id,
      String version,
      String protocol,
      List<ArtifactRef> definitions,
      List<String> command,
      @Nullable Duration timeout,
      List<String> artifactParameters) {

    /** Copies the pointers. */
    public Declaration {
      artifactParameters = List.copyOf(artifactParameters);
    }
  }

  /**
   * The outcome of reading.
   *
   * @param declaration the declaration, or {@code null} if it is invalid
   * @param problems what is wrong, each as {@code <pointer>: <message>}; empty when valid
   * @param unsupportedProtocol the declared protocol when it is a string other than v1 and v2, else
   *     {@code null}
   * @param protocol the declared protocol when it is a string, else {@code null}
   */
  public record Result(
      @Nullable Declaration declaration,
      List<String> problems,
      @Nullable String unsupportedProtocol,
      @Nullable String protocol) {}

  private Declarations() {}

  /**
   * Reads a declaration.
   *
   * @param bytes the bytes of {@code check.json}
   * @return the result
   */
  public static Result read(byte[] bytes) {
    Validation<JsonValue> json =
        OffJson.parse(bytes, JsonLimits.DEFAULTS.withMaxDocumentBytes(MAX_BYTES));
    if (!json.isValid()) {
      return new Result(
          null,
          json.violations().stream()
              .map(v -> v.code().name() + " at " + pointer(v.pointer()) + ": " + v.message())
              .toList(),
          null,
          null);
    }
    List<JsonShapes.Problem> problems = new ArrayList<>();
    JsonShapes shapes = new JsonShapes(problems);
    JsonObject root = shapes.object(json.value(), "");
    String unsupported = null;
    String protocol = null;
    Declaration declaration = null;
    if (root != null) {
      boolean complete = shapes.members(root, "", REQUIRED, ALLOWED);
      String id = nonBlank(shapes, root.members().get("id"), "/id");
      String version = nonBlank(shapes, root.members().get("version"), "/version");
      JsonValue protocolJson = root.members().get("protocol");
      if (protocolJson != null) {
        protocol = shapes.string(protocolJson, "/protocol");
        if (protocol != null && CheckProtocol.byId(protocol).isEmpty()) {
          unsupported = protocol;
        }
      }
      List<String> pointers = List.of();
      JsonValue pointersJson = root.members().get(ARTIFACT_PARAMETERS);
      if (pointersJson != null) {
        if (CheckProtocol.ID.equals(protocol)) {
          shapes.add(
              ViolationCode.UNKNOWN_MEMBER,
              "/" + ARTIFACT_PARAMETERS,
              "not allowed in protocol v1; artifact parameters need " + CheckProtocol.V2_ID);
        } else {
          pointers = artifactParameters(shapes, pointersJson);
        }
      }
      List<ArtifactRef> definitions = definitions(shapes, root.members().get("definitions"));
      List<String> command = command(shapes, root.members().get("command"));
      Duration timeout = null;
      JsonValue timeoutJson = root.members().get("timeoutSeconds");
      if (timeoutJson != null) {
        timeout = timeout(shapes, timeoutJson);
      }
      if (complete
          && problems.isEmpty()
          && id != null
          && version != null
          && protocol != null
          && definitions != null
          && command != null) {
        declaration =
            new Declaration(id, version, protocol, definitions, command, timeout, pointers);
      }
    }
    List<String> lines =
        problems.stream()
            .map(p -> p.code().name() + " at " + pointer(p.pointer()) + ": " + p.message())
            .toList();
    return new Result(lines.isEmpty() ? declaration : null, lines, unsupported, protocol);
  }

  private static String pointer(String pointer) {
    return pointer.isEmpty() ? "/" : pointer;
  }

  private static @Nullable String nonBlank(
      JsonShapes shapes, @Nullable JsonValue json, String pointer) {
    if (json == null) {
      return null;
    }
    String value = shapes.string(json, pointer);
    if (value != null && value.isBlank()) {
      shapes.add(ViolationCode.INVALID_VALUE, pointer, "must not be blank");
      return null;
    }
    return value;
  }

  private static @Nullable List<ArtifactRef> definitions(
      JsonShapes shapes, @Nullable JsonValue json) {
    if (json == null) {
      return null;
    }
    JsonArray array = shapes.array(json, "/definitions");
    if (array == null) {
      return null;
    }
    if (array.elements().isEmpty()) {
      shapes.add(ViolationCode.EMPTY_ARRAY, "/definitions", "must name at least one definition");
      return null;
    }
    Set<ArtifactRef> refs = new LinkedHashSet<>();
    boolean ok = true;
    for (int i = 0; i < array.elements().size(); i++) {
      ArtifactRef ref = shapes.artifactRef(array.elements().get(i), "/definitions/" + i);
      if (ref == null) {
        ok = false;
      } else if (!refs.add(ref)) {
        shapes.add(ViolationCode.DUPLICATE_ENTRY, "/definitions/" + i, "listed twice");
        ok = false;
      }
    }
    return ok ? List.copyOf(refs) : null;
  }

  private static List<String> artifactParameters(JsonShapes shapes, JsonValue json) {
    String where = "/" + ARTIFACT_PARAMETERS;
    JsonArray array = shapes.array(json, where);
    if (array == null) {
      return List.of();
    }
    if (array.elements().isEmpty()) {
      shapes.add(ViolationCode.EMPTY_ARRAY, where, "must name at least one JSON Pointer");
      return List.of();
    }
    Set<String> pointers = new LinkedHashSet<>();
    for (int i = 0; i < array.elements().size(); i++) {
      String pointer = shapes.string(array.elements().get(i), where + "/" + i);
      if (pointer == null) {
        continue;
      }
      if (!ArtifactPointers.isValid(pointer)) {
        shapes.add(
            ViolationCode.INVALID_VALUE,
            where + "/" + i,
            "\"" + printable(pointer) + "\" is not a JSON Pointer");
      } else if (!pointers.add(pointer)) {
        shapes.add(
            ViolationCode.DUPLICATE_ENTRY,
            where + "/" + i,
            "\"" + printable(pointer) + "\" is listed twice");
      }
    }
    return List.copyOf(pointers);
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  private static @Nullable List<String> command(JsonShapes shapes, @Nullable JsonValue json) {
    if (json == null) {
      return null;
    }
    JsonArray array = shapes.array(json, "/command");
    if (array == null) {
      return null;
    }
    if (array.elements().isEmpty()) {
      shapes.add(ViolationCode.EMPTY_ARRAY, "/command", "must name the program");
      return null;
    }
    List<String> command = new ArrayList<>();
    boolean ok = true;
    for (int i = 0; i < array.elements().size(); i++) {
      String argument = shapes.string(array.elements().get(i), "/command/" + i);
      if (argument == null) {
        ok = false;
      } else if (argument.indexOf('\0') >= 0) {
        shapes.add(ViolationCode.INVALID_VALUE, "/command/" + i, "must not contain NUL");
        ok = false;
      } else {
        command.add(argument);
      }
    }
    if (ok && command.get(0).isBlank()) {
      shapes.add(ViolationCode.INVALID_VALUE, "/command/0", "the program must not be blank");
      ok = false;
    }
    return ok ? command : null;
  }

  private static @Nullable Duration timeout(JsonShapes shapes, JsonValue json) {
    if (!(json instanceof JsonNumber number)) {
      shapes.add(ViolationCode.WRONG_JSON_TYPE, "/timeoutSeconds", "must be an integer");
      return null;
    }
    BigDecimal value = number.bigDecimalValue();
    BigInteger integer;
    try {
      integer = value.toBigIntegerExact();
    } catch (ArithmeticException e) {
      shapes.add(ViolationCode.NOT_AN_INTEGER, "/timeoutSeconds", "must be an integer");
      return null;
    }
    if (integer.signum() <= 0 || integer.compareTo(BigInteger.valueOf(MAX_TIMEOUT_SECONDS)) > 0) {
      shapes.add(
          ViolationCode.OUT_OF_RANGE,
          "/timeoutSeconds",
          "must be from 1 to " + MAX_TIMEOUT_SECONDS);
      return null;
    }
    return Duration.ofSeconds(integer.longValueExact());
  }
}
