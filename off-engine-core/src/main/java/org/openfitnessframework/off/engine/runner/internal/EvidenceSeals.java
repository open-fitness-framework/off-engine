package org.openfitnessframework.off.engine.runner.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.execution.internal.EvidenceFiles;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/**
 * Seals the evidence of a statement when its result reaches the check runner (PROJ-20 AC-20): the
 * SHA-256 of every evidence file the result names, taken at that moment. Paths that are not safe,
 * lie outside the output directory (also through symbolic links) or name no regular file get no
 * seal; the OFE then rejects them.
 */
public final class EvidenceSeals {

  private EvidenceSeals() {}

  /**
   * The evidence paths of a Java check's result.
   *
   * @param result the result
   * @return the paths, in result order
   */
  public static List<String> paths(CheckResult result) {
    List<String> paths = new ArrayList<>();
    for (EvidenceFile file : result.evidence()) {
      paths.add(file.path());
    }
    return paths;
  }

  /**
   * The evidence paths of a raw response (external check protocol v1 shape), read leniently: only
   * string members {@code path} of objects in the array {@code evidence}.
   *
   * @param response the raw response
   * @return the paths, in response order
   */
  public static List<String> paths(JsonValue response) {
    List<String> paths = new ArrayList<>();
    if (response instanceof JsonObject root
        && root.members().get("evidence") instanceof JsonArray evidence) {
      for (JsonValue item : evidence.elements()) {
        if (item instanceof JsonObject file && file.members().get("path") instanceof JsonString p) {
          paths.add(p.value());
        }
      }
    }
    return paths;
  }

  /**
   * Seals the files now.
   *
   * @param outputDirectory the statement's output directory
   * @param paths the evidence paths of its result
   * @return the SHA-256 (lowercase hex) by path, for every path that names a regular file inside
   *     the output directory
   */
  public static Map<String, String> seal(Path outputDirectory, List<String> paths) {
    Map<String, String> seals = new LinkedHashMap<>();
    Path root;
    try {
      root = outputDirectory.toRealPath();
    } catch (IOException e) {
      return seals;
    }
    for (String path : paths) {
      if (seals.containsKey(path) || !isSafeRelative(path)) {
        continue;
      }
      Path file = file(root, path);
      String hex = file == null ? null : EvidenceFiles.sha256(file);
      if (hex != null) {
        seals.put(path, hex);
      }
    }
    return seals;
  }

  private static @Nullable Path file(Path root, String path) {
    Path candidate = root.resolve(path).normalize();
    if (!candidate.startsWith(root)) {
      return null;
    }
    try {
      Path real = candidate.toRealPath();
      return real.startsWith(root) && Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)
          ? real
          : null;
    } catch (IOException e) {
      return null;
    }
  }

  private static boolean isSafeRelative(String path) {
    if (path.isEmpty()
        || path.startsWith("/")
        || path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0
        || path.indexOf('\0') >= 0) {
      return false;
    }
    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;
  }
}
