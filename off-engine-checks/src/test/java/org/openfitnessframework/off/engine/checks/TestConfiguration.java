package org.openfitnessframework.off.engine.checks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.checks.schema.SchemaConformityCheck;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * The test configuration of PROJ-9 AC-3: the two built-in checks additionally declare off-core's
 * Appendix A fixture definitions (copied byte for byte from the specification's examples), so that
 * off-core's Appendix A profile runs unchanged (PROJ-10). The shipped registry never declares them.
 * Packaged in the test JAR of {@code off-engine-checks}.
 */
public final class TestConfiguration {

  /** The Appendix A schema conformity fixture definition. */
  public static final ArtifactRef APPENDIX_A_SCHEMA_CONFORMITY =
      new ArtifactRef(
          "https://defs.example.org/off/schema-conformity/1.0",
          Digests.sha256(resource("schema-conformity-1.0.json")));

  /** The Appendix A attribute completeness fixture definition. */
  public static final ArtifactRef APPENDIX_A_ATTRIBUTE_COMPLETENESS =
      new ArtifactRef(
          "https://defs.example.org/off/attribute-completeness/1.0",
          Digests.sha256(resource("attribute-completeness-1.0.json")));

  private TestConfiguration() {}

  /**
   * The schema conformity check with the Appendix A fixture definition.
   *
   * @return the check
   */
  public static SchemaConformityCheck schemaConformity() {
    return new SchemaConformityCheck(
        Map.of(APPENDIX_A_SCHEMA_CONFORMITY, resource("schema-conformity-1.0.json")));
  }

  /**
   * The attribute completeness check with the Appendix A fixture definition.
   *
   * @return the check
   */
  public static AttributeCompletenessCheck attributeCompleteness() {
    return new AttributeCompletenessCheck(
        Map.of(APPENDIX_A_ATTRIBUTE_COMPLETENESS, resource("attribute-completeness-1.0.json")));
  }

  /**
   * Both checks of the test configuration.
   *
   * @return the checks
   */
  public static List<Check> checks() {
    return List.of(schemaConformity(), attributeCompleteness());
  }

  /**
   * A fixture definition document from {@code /appendix-a/}.
   *
   * @param name the file name
   * @return the exact bytes
   */
  public static byte[] resource(String name) {
    try (InputStream in = TestConfiguration.class.getResourceAsStream("/appendix-a/" + name)) {
      if (in == null) {
        throw new IllegalStateException("missing test resource " + name);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
