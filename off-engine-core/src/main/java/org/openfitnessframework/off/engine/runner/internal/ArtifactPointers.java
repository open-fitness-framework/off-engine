package org.openfitnessframework.off.engine.runner.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The {@code artifactParameters} of a protocol v2 declaration (PROJ-24 AC-2, AC-4): JSON Pointers
 * (RFC 6901) into a statement's {@code parameters}, in which a segment that is exactly {@code *}
 * matches every element of an array (and nothing when the value there is not an array, EC-3).
 */
public final class ArtifactPointers {

  private static final ArtifactPointers NONE = new ArtifactPointers(List.of(), List.of());

  private final List<String> pointers;
  private final List<List<String>> segments;

  private ArtifactPointers(List<String> pointers, List<List<String>> segments) {
    this.pointers = List.copyOf(pointers);
    this.segments = List.copyOf(segments);
  }

  /**
   * No pointers (a v1 declaration).
   *
   * @return the empty set
   */
  public static ArtifactPointers none() {
    return NONE;
  }

  /**
   * Parses pointers.
   *
   * @param pointers the pointers, each valid ({@link #isValid(String)})
   * @return the pointers
   * @throws IllegalArgumentException if one is not a JSON Pointer
   */
  public static ArtifactPointers of(List<String> pointers) {
    List<List<String>> parsed = new ArrayList<>();
    for (String pointer : pointers) {
      parsed.add(
          parse(pointer)
              .orElseThrow(() -> new IllegalArgumentException("not a JSON Pointer: " + pointer)));
    }
    return new ArtifactPointers(pointers, parsed);
  }

  /**
   * Whether a string is a JSON Pointer: empty, or {@code /} followed by segments separated by
   * {@code /} in which {@code ~} appears only as {@code ~0} or {@code ~1}.
   *
   * @param pointer the string
   * @return whether it is valid
   */
  public static boolean isValid(String pointer) {
    return parse(pointer).isPresent();
  }

  private static Optional<List<String>> parse(String pointer) {
    Objects.requireNonNull(pointer, "pointer");
    if (pointer.isEmpty()) {
      return Optional.of(List.of());
    }
    if (pointer.charAt(0) != '/') {
      return Optional.empty();
    }
    List<String> segments = new ArrayList<>();
    StringBuilder segment = new StringBuilder();
    for (int i = 1; i <= pointer.length(); i++) {
      if (i == pointer.length() || pointer.charAt(i) == '/') {
        segments.add(segment.toString());
        segment.setLength(0);
        continue;
      }
      char c = pointer.charAt(i);
      if (c == '~') {
        if (i + 1 >= pointer.length()) {
          return Optional.empty();
        }
        char next = pointer.charAt(++i);
        if (next == '0') {
          segment.append('~');
        } else if (next == '1') {
          segment.append('/');
        } else {
          return Optional.empty();
        }
      } else {
        segment.append(c);
      }
    }
    return Optional.of(List.copyOf(segments));
  }

  /**
   * The pointers as declared.
   *
   * @return the pointers, in declaration order
   */
  public List<String> pointers() {
    return pointers;
  }

  /**
   * Whether there are no pointers.
   *
   * @return {@code true} for a v1 declaration
   */
  public boolean isEmpty() {
    return pointers.isEmpty();
  }

  /**
   * The artifact references the pointers match in the parameters: every matched value that is an
   * {@code ArtifactRef} in the strict shape of the protocol schema; other values are ignored
   * (EC-2). A reference matched more than once is returned more than once.
   *
   * @param parameters the statement's parameters
   * @return the matched references, in pointer order
   */
  public List<ArtifactRef> match(JsonObject parameters) {
    List<ArtifactRef> refs = new ArrayList<>();
    for (List<String> path : segments) {
      walk(parameters, path, 0, value -> artifactRef(value).ifPresent(refs::add));
    }
    return refs;
  }

  private static void walk(
      JsonValue value, List<String> path, int index, Consumer<JsonValue> found) {
    if (index == path.size()) {
      found.accept(value);
      return;
    }
    String segment = path.get(index);
    if (value instanceof JsonArray array) {
      if (segment.equals("*")) {
        for (JsonValue element : array.elements()) {
          walk(element, path, index + 1, found);
        }
        return;
      }
      int position = arrayIndex(segment);
      if (position >= 0 && position < array.elements().size()) {
        walk(array.elements().get(position), path, index + 1, found);
      }
    } else if (value instanceof JsonObject object && !segment.equals("*")) {
      JsonValue member = object.members().get(segment);
      if (member != null) {
        walk(member, path, index + 1, found);
      }
    }
  }

  /** An RFC 6901 array index ({@code 0} or a number without leading zeros), or -1. */
  private static int arrayIndex(String segment) {
    if (segment.isEmpty() || segment.length() > 9) {
      return -1;
    }
    if (segment.length() > 1 && segment.charAt(0) == '0') {
      return -1;
    }
    for (int i = 0; i < segment.length(); i++) {
      if (segment.charAt(i) < '0' || segment.charAt(i) > '9') {
        return -1;
      }
    }
    return Integer.parseInt(segment);
  }

  /** The value as an {@code ArtifactRef} if it has exactly the shape of the protocol schema. */
  static Optional<ArtifactRef> artifactRef(JsonValue value) {
    if (!(value instanceof JsonObject)) {
      return Optional.empty();
    }
    List<JsonShapes.Problem> problems = new ArrayList<>();
    ArtifactRef ref = new JsonShapes(problems).artifactRef(value, "");
    return ref != null && problems.isEmpty() ? Optional.of(ref) : Optional.empty();
  }
}
