package org.openfitnessframework.off.engine.e2e.appendixa;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.TestConfiguration;

/**
 * The Appendix A fixtures of PROJ-10 (AC-1 to AC-3): file names, ids, the derivation of the two
 * re-pinned profiles from profile A.1 and the artifact index. {@link BuildingsGenerator} writes all
 * derived files from these rules; {@code FixturesTest} checks the committed files against them.
 */
public final class AppendixAFixtures {

  /** Classpath folder of the committed fixtures. */
  public static final String RESOURCE_DIR = "/appendix-a/";

  /** Folder of the committed fixtures in the source tree, relative to the repository root. */
  public static final String SOURCE_DIR = "off-engine-e2e/src/test/resources/appendix-a";

  public static final String GPKG = "buildings.gpkg";
  public static final String CSV = "buildings.csv";
  public static final String SCHEMA = "buildings-2.1.schema.json";
  public static final String PROFILE_098 = "profile-0.98.json";
  public static final String PROFILE_0995 = "profile-0.995.json";
  public static final String INDEX = "artifacts.json";
  public static final String DIGESTS = "fixtures.sha256";

  /** Every file whose digest {@link #DIGESTS} records, in this order. */
  public static final List<String> RECORDED =
      List.of(GPKG, CSV, SCHEMA, PROFILE_098, PROFILE_0995, INDEX);

  /** The id the schema is pinned under (AC-2). */
  public static final String SCHEMA_ID = "https://schemas.example.org/buildings/2.1";

  /** The id of profile A.1 and both copies. */
  public static final String PROFILE_ID = "https://profiles.example.org/building-heights";

  /** Profile A.1, byte for byte from the specification (off-engine-core test JAR). */
  static final String A1_RESOURCE = "/assess/appendix-a/profile.json";

  /** The illustrative schema digest of A.1 that the copies replace. */
  static final String A1_SCHEMA_DIGEST =
      "8c7d89a497a7ec7fb81ce027b07bd0d9d5776c9e28f279322454345e74d3b51d";

  static final String A1_SCHEMA_CONFORMITY_DIGEST =
      "d45f9d55af6331ad511bd091db36ef253aa26002e653bf2f652e8485e1abb3a8";

  static final String A1_COMPLETENESS_DIGEST =
      "9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d";

  /** The threshold and version texts of A.1 and of the strict copy. */
  static final String A1_THRESHOLD = "\"value\": \"0.98\"";

  static final String STRICT_THRESHOLD = "\"value\": \"0.995\"";
  static final String A1_VERSION = "\"version\": \"1.0.0\"";
  static final String STRICT_VERSION = "\"version\": \"1.1.0\"";

  private AppendixAFixtures() {}

  /**
   * A committed fixture from the classpath.
   *
   * @param name the file name
   * @return its exact bytes
   */
  public static byte[] resource(String name) {
    return classpath(RESOURCE_DIR + name);
  }

  static byte[] classpath(String path) {
    try (InputStream in = AppendixAFixtures.class.getResourceAsStream(path)) {
      if (in == null) {
        throw new IllegalStateException("missing resource " + path);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The schema's ArtifactRef: its id and the SHA-256 of its exact bytes.
   *
   * @param schema the schema bytes
   * @return the reference
   */
  public static ArtifactRef schemaRef(byte[] schema) {
    return new ArtifactRef(SCHEMA_ID, Digests.sha256(schema));
  }

  /**
   * Profile A.1 re-pinned (AC-3): the real schema digest and the digests of off-core's fixture
   * definitions (the PROJ-9 test configuration) replace those of A.1; nothing else changes.
   *
   * @param schema the schema bytes
   * @param strict {@code true} for the copy with threshold {@code gte 0.995} and version 1.1.0
   * @return the profile bytes
   */
  public static byte[] profile(byte[] schema, boolean strict) {
    String text = new String(classpath(A1_RESOURCE), StandardCharsets.UTF_8);
    text = replaceOnce(text, A1_SCHEMA_DIGEST, schemaRef(schema).digest().value());
    text =
        replaceOnce(
            text,
            A1_SCHEMA_CONFORMITY_DIGEST,
            TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY.digest().value());
    text =
        replaceOnce(
            text,
            A1_COMPLETENESS_DIGEST,
            TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS.digest().value());
    if (strict) {
      text = replaceOnce(text, A1_THRESHOLD, STRICT_THRESHOLD);
      text = replaceOnce(text, A1_VERSION, STRICT_VERSION);
    }
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String replaceOnce(String text, String from, String to) {
    int at = text.indexOf(from);
    if (at < 0 || text.indexOf(from, at + 1) >= 0) {
      throw new IllegalStateException("profile A.1 does not contain exactly one " + from);
    }
    return text.substring(0, at) + to + text.substring(at + from.length());
  }

  /**
   * The artifact index (off-core's {@code artifacts.json}) for the schema and both profiles.
   *
   * @param schema the schema bytes
   * @param loose the 0.98 profile bytes
   * @param strict the 0.995 profile bytes
   * @return the index bytes (pretty JSON, ending with a newline)
   */
  public static byte[] index(byte[] schema, byte[] loose, byte[] strict) {
    List<ArtifactRef> refs =
        List.of(
            schemaRef(schema),
            new ArtifactRef(PROFILE_ID, Digests.sha256(loose)),
            new ArtifactRef(PROFILE_ID, Digests.sha256(strict)));
    List<String> paths = List.of(SCHEMA, PROFILE_098, PROFILE_0995);
    StringBuilder text = new StringBuilder("{\n  \"artifacts\": [\n");
    for (int i = 0; i < refs.size(); i++) {
      ArtifactRef ref = refs.get(i);
      text.append("    {\n")
          .append("      \"id\": \"")
          .append(ref.id())
          .append("\",\n")
          .append("      \"digest\": {\n")
          .append("        \"algorithm\": \"sha-256\",\n")
          .append("        \"value\": \"")
          .append(ref.digest().value())
          .append("\"\n      },\n")
          .append("      \"path\": \"")
          .append(paths.get(i))
          .append("\"\n    }")
          .append(i + 1 < refs.size() ? ",\n" : "\n");
    }
    text.append("  ]\n}\n");
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  /**
   * The digest list in {@code sha256sum} format.
   *
   * @param dir the folder with the files of {@link #RECORDED}
   * @return the text
   * @throws IOException if a file cannot be read
   */
  public static String digestList(Path dir) throws IOException {
    StringBuilder text = new StringBuilder();
    for (String name : RECORDED) {
      text.append(Digests.sha256(Files.readAllBytes(dir.resolve(name))).value())
          .append("  ")
          .append(name)
          .append('\n');
    }
    return text.toString();
  }

  /**
   * Reads a digest list.
   *
   * @param text the {@code sha256sum} text
   * @return file name to hex digest, in file order
   */
  public static Map<String, String> parseDigestList(String text) {
    Map<String, String> digests = new LinkedHashMap<>();
    for (String line : text.split("\n", -1)) {
      if (line.isBlank()) {
        continue;
      }
      digests.put(line.substring(line.indexOf("  ") + 2), line.substring(0, line.indexOf("  ")));
    }
    return digests;
  }

  /**
   * The artifact index entries as JSON (for tests).
   *
   * @param index the index bytes
   * @return the entries
   */
  static List<JsonValue> indexEntries(byte[] index) {
    JsonObject object =
        (JsonObject) org.openfitnessframework.off.core.json.OffJson.parse(index).value();
    return ((JsonArray) java.util.Objects.requireNonNull(object.members().get("artifacts")))
        .elements();
  }
}
