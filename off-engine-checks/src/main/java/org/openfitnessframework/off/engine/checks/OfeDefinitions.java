package org.openfitnessframework.off.engine.checks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;

/**
 * The {@code AssertionDefinition} documents the OFE publishes for its built-in checks (PROJ-9
 * AC-1), pinned by the SHA-256 digest of their exact bytes. The documents are resources of this JAR
 * under {@code /artifacts/}. A changed document is a new version with a new id, never a new digest
 * for the same id.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §7.1</a>
 */
public final class OfeDefinitions {

  /** Schema conformity 1.0 (kind {@code test}, parameter {@code schema}). */
  public static final ArtifactRef SCHEMA_CONFORMITY =
      new ArtifactRef(
          "https://open-fitness-framework.org/defs/schema-conformity/1.0",
          new Digest(
              Digest.SHA_256, "f28ab4abc86d1fd29aabbd6273461206c2b1967f7220f371a75eecb5b64ff343"));

  /** The class path resource of {@link #SCHEMA_CONFORMITY}. */
  public static final String SCHEMA_CONFORMITY_RESOURCE = "/artifacts/schema-conformity-1.0.json";

  /**
   * Attribute completeness 1.0 (kind {@code measurement}, {@code decimal}, UNITLESS, 0 to 1,
   * parameter {@code attribute}, details {@code eligibleRecords} and {@code presentRecords}).
   */
  public static final ArtifactRef ATTRIBUTE_COMPLETENESS =
      new ArtifactRef(
          "https://open-fitness-framework.org/defs/attribute-completeness/1.0",
          new Digest(
              Digest.SHA_256, "9e7cf7fe3bb8bc75386792a6a24b3ec1fcd91796af3c1828219dda427edf59ce"));

  /** The class path resource of {@link #ATTRIBUTE_COMPLETENESS}. */
  public static final String ATTRIBUTE_COMPLETENESS_RESOURCE =
      "/artifacts/attribute-completeness-1.0.json";

  private OfeDefinitions() {}

  /**
   * The definitions the OFE ships with their exact bytes, for its own artifact set (PROJ-18 AC-1).
   *
   * @return schema conformity 1.0 and attribute completeness 1.0, each with a fresh copy of its
   *     bytes
   */
  public static Map<ArtifactRef, byte[]> documents() {
    Map<ArtifactRef, byte[]> out = new LinkedHashMap<>();
    out.put(SCHEMA_CONFORMITY, resource(SCHEMA_CONFORMITY_RESOURCE));
    out.put(ATTRIBUTE_COMPLETENESS, resource(ATTRIBUTE_COMPLETENESS_RESOURCE));
    return out;
  }

  private static byte[] resource(String name) {
    try (InputStream in = OfeDefinitions.class.getResourceAsStream(name)) {
      if (in == null) {
        throw new IllegalStateException("resource " + name + " is missing from the checks");
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
