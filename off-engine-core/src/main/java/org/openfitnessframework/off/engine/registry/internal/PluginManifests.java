package org.openfitnessframework.off.engine.registry.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;

/**
 * Reads the plug-in manifest of a JAR as data (PROJ-19 AC-2, AC-3, EC-1, EC-2, EC-10): the JAR is
 * opened as a zip archive, only the top-level entry {@value PluginManifestFormat#ENTRY} counts, it
 * is read up to {@value PluginManifestFormat#MAX_BYTES} bytes and checked strictly as the format v1
 * schema defines it. Nothing is extracted, no class is loaded and nested JARs are never opened.
 */
public final class PluginManifests {

  private static final Pattern ABSOLUTE_URI =
      Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:.*", Pattern.DOTALL);
  private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
  private static final Pattern NON_BLANK = Pattern.compile(".*\\S.*", Pattern.DOTALL);

  private static final Set<String> ROOT = Set.of("format", "checks");
  private static final Set<String> CHECK = Set.of("id", "version", "definitions");
  private static final Set<String> DEFINITION = Set.of("definition", "path", "definitionPlugin");
  private static final Set<String> REF = Set.of("id", "digest");
  private static final Set<String> DIGEST = Set.of("algorithm", "value");

  private PluginManifests() {}

  /**
   * One definition of a manifest check.
   *
   * @param ref the exact definition
   * @param path the entry of its document inside the JAR
   * @param definitionPlugin whether the check supplies a {@code DefinitionPlugin} for it
   */
  public record Definition(ArtifactRef ref, String path, boolean definitionPlugin) {}

  /**
   * One check of a manifest.
   *
   * @param id the check id as declared
   * @param version the version as declared
   * @param definitions the definitions, in manifest order
   */
  public record Entry(String id, String version, List<Definition> definitions) {

    /** Copies the list. */
    public Entry {
      definitions = List.copyOf(definitions);
    }
  }

  /**
   * A read JAR.
   *
   * @param jar the JAR file
   * @param fileName its file name
   * @param sha256 the SHA-256 of the file, or {@code null} if it cannot be read
   * @param entries the manifest's checks, empty when there are problems
   * @param problems every problem ({@link OfeCode#PLUGIN_MANIFEST_INVALID})
   */
  public record Read(
      Path jar,
      String fileName,
      @Nullable Digest sha256,
      List<Entry> entries,
      List<Problem> problems) {

    /** Copies the lists. */
    public Read {
      entries = List.copyOf(entries);
      problems = List.copyOf(problems);
    }
  }

  /**
   * Reads the manifest of one JAR.
   *
   * @param jar the JAR file
   * @param fileName its file name, for problems
   * @return the manifest or the problems
   */
  public static Read read(Path jar, String fileName) {
    String source = "plug-in " + fileName;
    Digest sha256;
    try {
      sha256 = sha256(jar);
    } catch (IOException e) {
      return invalid(jar, fileName, null, source, "the JAR cannot be read");
    }
    byte[] bytes;
    List<String> problems = new ArrayList<>();
    List<Entry> entries = List.of();
    try (ZipFile zip = new ZipFile(jar.toFile())) {
      ZipEntry entry = zip.getEntry(PluginManifestFormat.ENTRY);
      if (entry == null
          || entry.isDirectory()
          || !PluginManifestFormat.ENTRY.equals(entry.getName())) {
        return invalid(
            jar,
            fileName,
            sha256,
            source,
            "the JAR has no plug-in manifest "
                + PluginManifestFormat.ENTRY
                + " (see ofe plugin-manifest)");
      }
      try (InputStream in = zip.getInputStream(entry)) {
        bytes = in.readNBytes(PluginManifestFormat.MAX_BYTES + 1);
      }
      if (bytes.length <= PluginManifestFormat.MAX_BYTES) {
        entries = parse(bytes, problems);
        if (problems.isEmpty()) {
          directoryPaths(zip, entries, problems);
        }
      }
    } catch (IOException | RuntimeException e) {
      return invalid(
          jar,
          fileName,
          sha256,
          source,
          "the file is not a readable JAR (" + e.getClass().getSimpleName() + ")");
    }
    if (bytes.length > PluginManifestFormat.MAX_BYTES) {
      return invalid(
          jar,
          fileName,
          sha256,
          source,
          "the plug-in manifest is larger than " + PluginManifestFormat.MAX_BYTES + " bytes");
    }
    if (!problems.isEmpty()) {
      List<Problem> list = new ArrayList<>();
      for (String problem : problems.subList(0, Math.min(problems.size(), 20))) {
        list.add(
            new Problem(
                OfeCode.PLUGIN_MANIFEST_INVALID,
                source,
                "the plug-in manifest is invalid: " + problem));
      }
      return new Read(jar, fileName, sha256, List.of(), list);
    }
    return new Read(jar, fileName, sha256, entries, List.of());
  }

  /**
   * Reports manifest paths that name a directory entry of the JAR (EC-2), for example {@code
   * canary} when the JAR has the entry {@code canary/}.
   *
   * @param zip the open JAR
   * @param entries the parsed manifest checks
   * @param problems receives one problem per such path, as {@code <pointer>: <message>}
   */
  private static void directoryPaths(ZipFile zip, List<Entry> entries, List<String> problems) {
    for (int c = 0; c < entries.size(); c++) {
      List<Definition> definitions = entries.get(c).definitions();
      for (int d = 0; d < definitions.size(); d++) {
        ZipEntry entry = zip.getEntry(definitions.get(d).path());
        if (entry != null && entry.isDirectory()) {
          problems.add(
              "/checks/"
                  + c
                  + "/definitions/"
                  + d
                  + "/path: names a directory entry of the JAR, not a file");
        }
      }
    }
  }

  /**
   * Opens a definition document of a JAR for reading: exactly the named regular file entry, never a
   * directory entry and never an entry of a nested JAR.
   *
   * @param jar the JAR file
   * @param path the entry name from the manifest
   * @return the stream (closing it closes the JAR), or {@code null} if there is no such entry
   * @throws IOException if the JAR cannot be read
   */
  public static @Nullable InputStream open(Path jar, String path) throws IOException {
    ZipFile zip = new ZipFile(jar.toFile());
    try {
      ZipEntry entry = zip.getEntry(path);
      if (entry == null || entry.isDirectory() || !path.equals(entry.getName())) {
        zip.close();
        return null;
      }
      InputStream in = zip.getInputStream(entry);
      return new java.io.FilterInputStream(in) {
        @Override
        public void close() throws IOException {
          try {
            super.close();
          } finally {
            zip.close();
          }
        }
      };
    } catch (IOException | RuntimeException e) {
      zip.close();
      throw e;
    }
  }

  /**
   * Parses and checks manifest bytes strictly (format v1).
   *
   * @param bytes the manifest bytes
   * @param problems receives each problem as {@code <pointer>: <message>}
   * @return the checks; meaningful only when {@code problems} stays empty
   */
  static List<Entry> parse(byte[] bytes, List<String> problems) {
    Validation<JsonValue> json =
        OffJson.parse(
            bytes, JsonLimits.DEFAULTS.withMaxDocumentBytes(PluginManifestFormat.MAX_BYTES));
    if (!json.isValid()) {
      json.violations().forEach(v -> problems.add(pointer(v.pointer()) + ": " + v.code().name()));
      return List.of();
    }
    if (!(json.value() instanceof JsonObject root)) {
      problems.add("/: must be an object");
      return List.of();
    }
    members(root, "", ROOT, problems);
    JsonValue format = root.members().get("format");
    if (format != null
        && !(format instanceof JsonString s && s.value().equals(PluginManifestFormat.ID))) {
      problems.add("/format: must be " + PluginManifestFormat.ID);
    }
    List<Entry> entries = new ArrayList<>();
    JsonValue checks = root.members().get("checks");
    if (checks != null) {
      if (!(checks instanceof JsonArray array)) {
        problems.add("/checks: must be an array");
      } else if (array.elements().isEmpty()) {
        problems.add("/checks: must name at least one check");
      } else {
        for (int i = 0; i < array.elements().size(); i++) {
          Entry entry = check(array.elements().get(i), "/checks/" + i, problems);
          if (entry != null) {
            entries.add(entry);
          }
        }
      }
    }
    return List.copyOf(entries);
  }

  private static @Nullable Entry check(JsonValue value, String pointer, List<String> problems) {
    if (!(value instanceof JsonObject object)) {
      problems.add(pointer + ": must be an object");
      return null;
    }
    boolean ok = members(object, pointer, CHECK, problems);
    String id = string(object.members().get("id"), pointer + "/id", ABSOLUTE_URI, problems);
    String version =
        string(object.members().get("version"), pointer + "/version", NON_BLANK, problems);
    List<Definition> definitions = new ArrayList<>();
    JsonValue defs = object.members().get("definitions");
    if (defs != null) {
      if (!(defs instanceof JsonArray array)) {
        problems.add(pointer + "/definitions: must be an array");
        ok = false;
      } else if (array.elements().isEmpty()) {
        problems.add(pointer + "/definitions: must name at least one definition");
        ok = false;
      } else {
        Set<ArtifactRef> seen = new LinkedHashSet<>();
        for (int i = 0; i < array.elements().size(); i++) {
          String at = pointer + "/definitions/" + i;
          Definition definition = definition(array.elements().get(i), at, problems);
          if (definition == null) {
            ok = false;
          } else if (!seen.add(definition.ref())) {
            problems.add(at + ": the definition is listed twice");
            ok = false;
          } else {
            definitions.add(definition);
          }
        }
      }
    }
    return ok && id != null && version != null ? new Entry(id, version, definitions) : null;
  }

  private static @Nullable Definition definition(
      JsonValue value, String pointer, List<String> problems) {
    if (!(value instanceof JsonObject object)) {
      problems.add(pointer + ": must be an object");
      return null;
    }
    boolean ok = members(object, pointer, DEFINITION, problems);
    ArtifactRef ref = ref(object.members().get("definition"), pointer + "/definition", problems);
    String path = null;
    JsonValue pathJson = object.members().get("path");
    if (pathJson != null) {
      if (!(pathJson instanceof JsonString s)) {
        problems.add(pointer + "/path: must be a string");
      } else if (!isValidPath(s.value())) {
        problems.add(
            pointer
                + "/path: must be a relative path with / as separator, without empty, . or .."
                + " segments and without a backslash");
      } else {
        path = s.value();
      }
    }
    Boolean plugin = null;
    JsonValue pluginJson = object.members().get("definitionPlugin");
    if (pluginJson != null) {
      if (pluginJson instanceof JsonBoolean b) {
        plugin = b.value();
      } else {
        problems.add(pointer + "/definitionPlugin: must be a boolean");
      }
    }
    return ok && ref != null && path != null && plugin != null
        ? new Definition(ref, path, plugin)
        : null;
  }

  private static @Nullable ArtifactRef ref(
      @Nullable JsonValue value, String pointer, List<String> problems) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof JsonObject object)) {
      problems.add(pointer + ": must be an object");
      return null;
    }
    boolean ok = members(object, pointer, REF, problems);
    String id = string(object.members().get("id"), pointer + "/id", ABSOLUTE_URI, problems);
    String hex = null;
    JsonValue digestJson = object.members().get("digest");
    if (digestJson != null) {
      if (!(digestJson instanceof JsonObject digest)) {
        problems.add(pointer + "/digest: must be an object");
      } else {
        ok &= members(digest, pointer + "/digest", DIGEST, problems);
        JsonValue algorithm = digest.members().get("algorithm");
        if (algorithm != null
            && !(algorithm instanceof JsonString s && s.value().equals("sha-256"))) {
          problems.add(pointer + "/digest/algorithm: must be sha-256");
          ok = false;
        }
        hex = string(digest.members().get("value"), pointer + "/digest/value", HEX64, problems);
      }
    }
    return ok && id != null && hex != null ? new ArtifactRef(id, new Digest("sha-256", hex)) : null;
  }

  /**
   * Whether a manifest path is valid (EC-2): relative, {@code /} as separator, no empty, {@code .}
   * or {@code ..} segment, no backslash.
   *
   * @param path the path
   * @return {@code true} if valid
   */
  static boolean isValidPath(String path) {
    if (path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
      return false;
    }
    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;
  }

  private static boolean members(
      JsonObject object, String pointer, Set<String> names, List<String> problems) {
    boolean ok = true;
    for (String name : names) {
      if (!object.members().containsKey(name)) {
        problems.add(pointer(pointer) + ": missing member " + name);
        ok = false;
      }
    }
    for (String name : object.members().keySet()) {
      if (!names.contains(name)) {
        problems.add(pointer + "/" + escape(name) + ": unknown member");
        ok = false;
      }
    }
    return ok;
  }

  private static @Nullable String string(
      @Nullable JsonValue value, String pointer, Pattern pattern, List<String> problems) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof JsonString s)) {
      problems.add(pointer + ": must be a string");
      return null;
    }
    if (!pattern.matcher(s.value()).matches()) {
      problems.add(pointer + ": has an invalid value");
      return null;
    }
    return s.value();
  }

  private static String escape(String name) {
    String cut = name.length() > 64 ? name.substring(0, 64) + "…" : name;
    return cut.replace("~", "~0").replace("/", "~1").replaceAll("\\p{Cntrl}", "?");
  }

  private static String pointer(String pointer) {
    return pointer.isEmpty() ? "/" : pointer;
  }

  private static Read invalid(
      Path jar, String fileName, @Nullable Digest sha256, String source, String message) {
    return new Read(
        jar,
        fileName,
        sha256,
        List.of(),
        List.of(new Problem(OfeCode.PLUGIN_MANIFEST_INVALID, source, message)));
  }

  /**
   * The SHA-256 of a file.
   *
   * @param file the file
   * @return the digest
   * @throws IOException if the file cannot be read
   */
  public static Digest sha256(Path file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is missing from the JDK", e);
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) > 0) {
        digest.update(buffer, 0, n);
      }
    }
    return new Digest("sha-256", HexFormat.of().formatHex(digest.digest()));
  }
}
