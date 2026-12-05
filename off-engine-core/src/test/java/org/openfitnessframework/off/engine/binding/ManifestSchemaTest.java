package org.openfitnessframework.off.engine.binding;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The manifests the engine writes validate against the published schema (AC-3). */
public class ManifestSchemaTest {

  private static final Schema SCHEMA =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
          .getSchema(
              new String(ManifestFormat.v1().bytes(), StandardCharsets.UTF_8), InputFormat.JSON);

  /**
   * Validates manifest bytes against the schema.
   *
   * @param json the manifest bytes
   * @return the errors
   */
  public static List<Error> validateBytes(byte[] json) {
    return validate(new String(json, StandardCharsets.UTF_8));
  }

  static List<Error> validate(String json) {
    return SCHEMA.validate(json, InputFormat.JSON);
  }

  private static String manifest(String path) {
    return "{\"files\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        + "\"},\"path\":\""
        + path
        + "\",\"size\":0}],\"format\":\""
        + ManifestFormat.ID
        + "\"}";
  }

  @Test
  void fixtureManifestIsValid() {
    String fixture =
        new String(BindingTestData.resource("fixture-manifest.json"), StandardCharsets.UTF_8);
    assertThat(validate(fixture)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "a/b", ".hidden", "a/.b/c", "...", "a..b", "ä/ö"})
  void validPaths(String path) {
    assertThat(validate(manifest(path))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "/a", "a/", "a//b", ".", "..", "a/./b", "a/../b", "./a", "a/.."})
  void invalidPaths(String path) {
    assertThat(validate(manifest(path))).isNotEmpty();
  }

  @Test
  void rejectsOtherMembersAndEmptyFiles() {
    assertThat(validate("{\"files\":[],\"format\":\"" + ManifestFormat.ID + "\"}")).isNotEmpty();
    assertThat(validate("{\"files\":[],\"format\":\"x\"}")).isNotEmpty();
    assertThat(validate(manifest("a").replace("\"size\":0", "\"size\":0,\"mtime\":1")))
        .isNotEmpty();
    assertThat(validate(manifest("a").replace("\"size\":0", "\"size\":-1"))).isNotEmpty();
  }
}
