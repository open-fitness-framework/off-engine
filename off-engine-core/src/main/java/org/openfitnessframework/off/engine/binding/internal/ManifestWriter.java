package org.openfitnessframework.off.engine.binding.internal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.binding.ManifestFormat;

/**
 * Writes a manifest in the JCS byte form (RFC 8785) through off-core's {@link Jcs}, one entry at a
 * time.
 *
 * <p>The JCS form of {@code {"format": f, "files": [e1, …, en]}} is {@code {"files":[} + JCS(e1) +
 * {@code ,} + … + JCS(en) + {@code ],"format":} + JCS(f) + {@code }}}: members are sorted ({@code
 * files} before {@code format}) and an array is its elements' JCS joined with commas. Writing entry
 * by entry gives exactly these bytes without one large JSON tree in memory.
 */
public final class ManifestWriter {

  private static final byte[] PREFIX = "{\"files\":[".getBytes(StandardCharsets.UTF_8);
  private static final byte[] SUFFIX =
      ("],\"format\":"
              + new String(jcs(new JsonString(ManifestFormat.ID)), StandardCharsets.UTF_8)
              + "}")
          .getBytes(StandardCharsets.UTF_8);

  private ManifestWriter() {}

  /**
   * Writes the manifest.
   *
   * @param entries the entries, sorted by the UTF-8 bytes of the path, unique paths
   * @return the JCS bytes
   */
  public static byte[] write(List<ManifestEntry> entries) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(64 + entries.size() * 160);
    out.writeBytes(PREFIX);
    boolean first = true;
    for (ManifestEntry entry : entries) {
      if (!first) {
        out.write(',');
      }
      first = false;
      out.writeBytes(jcs(toJson(entry)));
    }
    out.writeBytes(SUFFIX);
    return out.toByteArray();
  }

  /**
   * Returns the JSON tree of one entry.
   *
   * @param entry the entry
   * @return the object with {@code path}, {@code size} and {@code digest}
   */
  public static JsonObject toJson(ManifestEntry entry) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("path", new JsonString(entry.path()));
    members.put("size", new JsonNumber(Long.toString(entry.size())));
    members.put("digest", entry.digest().toJson());
    return new JsonObject(members);
  }

  private static byte[] jcs(JsonValue value) {
    Validation<byte[]> bytes = Jcs.write(value);
    if (!bytes.isValid()) {
      // only a size above 2^53 - 1 bytes (8 PiB) could get here
      throw new IllegalStateException("manifest entry cannot be written as JCS");
    }
    return bytes.value();
  }
}
