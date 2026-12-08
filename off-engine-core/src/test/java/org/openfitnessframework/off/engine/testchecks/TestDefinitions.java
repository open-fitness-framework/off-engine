package org.openfitnessframework.off.engine.testchecks;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.ValueRange;
import org.openfitnessframework.off.core.value.ValueType;

/** Assertion definitions created at test time, with their bytes and exact references. */
public final class TestDefinitions {

  /** The unit of the test measurement. */
  public static final String UNIT = "http://qudt.org/vocab/unit/NUM";

  private TestDefinitions() {}

  /**
   * A definition with its bytes and exact reference.
   *
   * @param ref the reference
   * @param bytes the document (canonical JSON)
   * @param definition the parsed document
   */
  @SuppressWarnings("ArrayRecordComponent") // test data, never mutated
  public record Definition(ArtifactRef ref, byte[] bytes, AssertionDefinition definition) {}

  /** A test definition; parameters need a string {@code layer} and nothing else. */
  public static Definition test(String id) {
    return of(
        AssertionDefinition.builder()
            .id(id)
            .version("1.0.0")
            .kind(RecordKind.TEST)
            .name("Test definition " + id)
            .assessedProperty("layer present")
            .parameterSchema(layerSchema())
            .interpretation("passed if the layer is present")
            .indeterminateCases(List.of())
            .build()
            .value());
  }

  /** A test definition whose parameters may be any object (PROJ-24: artifact references). */
  public static Definition open(String id) {
    return of(
        AssertionDefinition.builder()
            .id(id)
            .version("1.0.0")
            .kind(RecordKind.TEST)
            .name("Test definition " + id)
            .assessedProperty("artifacts readable")
            .parameterSchema(json("{\"type\":\"object\"}"))
            .interpretation("passed when the check ran")
            .indeterminateCases(List.of())
            .build()
            .value());
  }

  /**
   * A measurement definition: integer in {@link #UNIT}, range 0 … 100, required detail {@code
   * count}; parameters need a string {@code layer}.
   */
  public static Definition measurement(String id) {
    return of(
        AssertionDefinition.builder()
            .id(id)
            .version("1.0.0")
            .kind(RecordKind.MEASUREMENT)
            .name("Measurement definition " + id)
            .assessedProperty("feature count")
            .parameterSchema(layerSchema())
            .interpretation("number of features")
            .indeterminateCases(List.of())
            .valueType(ValueType.INTEGER)
            .unit(UNIT)
            .range(new ValueRange("0", "100"))
            .requiredDetails(Map.of("count", "number of counted features"))
            .build()
            .value());
  }

  /** Parses a JSON object. */
  public static JsonObject json(String text) {
    return (JsonObject) OffJson.parse(text.getBytes(StandardCharsets.UTF_8)).value();
  }

  private static JsonObject layerSchema() {
    return json(
        "{\"type\":\"object\",\"properties\":{\"layer\":{\"type\":\"string\"}},"
            + "\"required\":[\"layer\"],\"additionalProperties\":false}");
  }

  private static Definition of(AssertionDefinition definition) {
    byte[] bytes = Jcs.write(definition).value();
    return new Definition(
        new ArtifactRef(definition.id(), Digests.sha256(bytes)), bytes, definition);
  }
}
