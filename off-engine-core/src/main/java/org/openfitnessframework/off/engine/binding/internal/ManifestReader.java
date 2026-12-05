package org.openfitnessframework.off.engine.binding.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.binding.BindingCode;
import org.openfitnessframework.off.engine.binding.ManifestFormat;

/**
 * Reads a manifest strictly: off-core's JSON reader, every rule of manifest format v1 (members,
 * types, path rules, sort order, uniqueness) and the JCS byte form.
 */
public final class ManifestReader {

  /**
   * Reader limits for manifests: larger documents and arrays than off-core's defaults, so that
   * snapshots with millions of files can be verified.
   */
  static final JsonLimits LIMITS =
      JsonLimits.DEFAULTS.withMaxDocumentBytes(1 << 30).withMaxArrayElements(10_000_000);

  private static final String IN = EngineViolation.MANIFEST;

  private ManifestReader() {}

  /**
   * Reads manifest bytes.
   *
   * @param bytes the manifest
   * @return the entries in manifest order, or all violations (input {@code manifest})
   */
  public static EngineValidation<List<ManifestEntry>> read(byte[] bytes) {
    Validation<JsonValue> tree = OffJson.parse(bytes, LIMITS);
    if (!tree.isValid()) {
      return EngineValidation.of(Validation.invalid(tree.violations()), IN);
    }
    List<EngineViolation> violations = new ArrayList<>();
    List<ManifestEntry> entries = readTree(tree.value(), violations);
    if (violations.isEmpty() && !Arrays.equals(ManifestWriter.write(entries), bytes)) {
      violations.add(
          EngineViolation.of(
              BindingCode.INVALID_MANIFEST,
              IN,
              "",
              "the manifest is not in the JCS byte form (RFC 8785)"));
    }
    return violations.isEmpty()
        ? EngineValidation.valid(entries)
        : EngineValidation.invalid(violations);
  }

  private static List<ManifestEntry> readTree(JsonValue tree, List<EngineViolation> out) {
    List<ManifestEntry> entries = new ArrayList<>();
    if (!(tree instanceof JsonObject root)) {
      out.add(core(ViolationCode.WRONG_JSON_TYPE, "", "a manifest must be a JSON object"));
      return entries;
    }
    exactMembers(root, "", Set.of("format", "files"), out);
    JsonValue format = root.members().get("format");
    if (format != null
        && !(format instanceof JsonString s && s.value().equals(ManifestFormat.ID))) {
      out.add(
          core(
              ViolationCode.INVALID_VALUE,
              "/format",
              "format must be \"" + ManifestFormat.ID + "\""));
    }
    JsonValue files = root.members().get("files");
    if (files == null) {
      return entries;
    }
    if (!(files instanceof JsonArray array)) {
      out.add(core(ViolationCode.WRONG_JSON_TYPE, "/files", "files must be an array"));
      return entries;
    }
    if (array.elements().isEmpty()) {
      out.add(core(ViolationCode.EMPTY_ARRAY, "/files", "files must list at least one file"));
    }
    Set<String> seen = new HashSet<>();
    String previous = null;
    for (int i = 0; i < array.elements().size(); i++) {
      String pointer = JsonPointer.append("/files", i);
      ManifestEntry entry = readEntry(array.elements().get(i), pointer, out);
      if (entry == null) {
        continue;
      }
      if (!seen.add(entry.path())) {
        out.add(
            core(
                ViolationCode.DUPLICATE_ENTRY,
                pointer + "/path",
                "the path occurs more than once"));
      } else if (previous != null && Utf8Order.INSTANCE.compare(previous, entry.path()) > 0) {
        out.add(
            EngineViolation.of(
                BindingCode.INVALID_MANIFEST,
                IN,
                pointer + "/path",
                "files are not sorted by the UTF-8 bytes of path"));
      }
      previous = entry.path();
      entries.add(entry);
    }
    return entries;
  }

  private static @org.jspecify.annotations.Nullable ManifestEntry readEntry(
      JsonValue value, String pointer, List<EngineViolation> out) {
    if (!(value instanceof JsonObject entry)) {
      out.add(core(ViolationCode.WRONG_JSON_TYPE, pointer, "a file entry must be a JSON object"));
      return null;
    }
    int before = out.size();
    exactMembers(entry, pointer, Set.of("path", "size", "digest"), out);
    String path = null;
    JsonValue pathValue = entry.members().get("path");
    if (pathValue instanceof JsonString s) {
      String problem = PathRules.problem(s.value());
      if (problem == null) {
        path = s.value();
      } else {
        out.add(core(ViolationCode.INVALID_PATH, pointer + "/path", problem));
      }
    } else if (pathValue != null) {
      out.add(core(ViolationCode.WRONG_JSON_TYPE, pointer + "/path", "path must be a string"));
    }
    long size = -1;
    JsonValue sizeValue = entry.members().get("size");
    if (sizeValue instanceof JsonNumber n) {
      if (n.isSafeInteger() && !n.text().startsWith("-")) {
        size = Long.parseLong(n.text());
      } else {
        out.add(
            core(
                ViolationCode.NOT_AN_INTEGER,
                pointer + "/size",
                "size must be an integer from 0 to 9007199254740991"));
      }
    } else if (sizeValue != null) {
      out.add(core(ViolationCode.WRONG_JSON_TYPE, pointer + "/size", "size must be a number"));
    }
    Digest digest = null;
    JsonValue digestValue = entry.members().get("digest");
    if (digestValue != null) {
      Validation<Digest> read = Digest.read(digestValue);
      if (read.isValid()) {
        digest = read.value();
      } else {
        read.violations()
            .forEach(v -> out.add(core(v.code(), pointer + "/digest" + v.pointer(), v.message())));
      }
    }
    if (out.size() != before || path == null || size < 0 || digest == null) {
      return null;
    }
    return new ManifestEntry(path, size, digest);
  }

  private static void exactMembers(
      JsonObject object, String pointer, Set<String> names, List<EngineViolation> out) {
    for (String name : names.stream().sorted().toList()) {
      if (!object.members().containsKey(name)) {
        out.add(core(ViolationCode.MISSING_MEMBER, pointer, "member \"" + name + "\" is missing"));
      }
    }
    for (Map.Entry<String, JsonValue> member : object.members().entrySet()) {
      if (!names.contains(member.getKey())) {
        out.add(
            core(
                ViolationCode.UNKNOWN_MEMBER,
                JsonPointer.append(pointer, member.getKey()),
                "member \"" + member.getKey() + "\" is not allowed"));
      }
    }
  }

  private static EngineViolation core(ViolationCode code, String pointer, String message) {
    return new EngineViolation(code.name(), IN, pointer, message);
  }
}
