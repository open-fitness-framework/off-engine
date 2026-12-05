package org.openfitnessframework.off.engine.checks;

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
              Digest.SHA_256, "f83fa5afeea8a48295174b332bc58aee4a58b536eb40eca992a8182f31feff63"));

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
              Digest.SHA_256, "53b0215b6a0ac4cd8f87054a899aa5791dc551a20c801589fba6c5a9478a2aae"));

  /** The class path resource of {@link #ATTRIBUTE_COMPLETENESS}. */
  public static final String ATTRIBUTE_COMPLETENESS_RESOURCE =
      "/artifacts/attribute-completeness-1.0.json";

  private OfeDefinitions() {}
}
