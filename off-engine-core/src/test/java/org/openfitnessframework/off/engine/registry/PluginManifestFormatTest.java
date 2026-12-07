package org.openfitnessframework.off.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.OffJson;

/** PROJ-19 AC-1, AC-2, EC-2: the plug-in manifest format v1 artifact and what it accepts. */
class PluginManifestFormatTest {

  private static final Schema SCHEMA =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
          .getSchema(
              new String(PluginManifestFormat.v1().bytes(), StandardCharsets.UTF_8),
              InputFormat.JSON);

  static final String HEX = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  static String manifest(String path) {
    return "{\"format\":\""
        + PluginManifestFormat.ID
        + "\",\"checks\":[{\"id\":\"https://example.org/checks/a\",\"version\":\"1.0.0\","
        + "\"definitions\":[{\"definition\":{\"id\":\"https://defs.example.org/a\","
        + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + HEX
        + "\"}},\"path\":\""
        + path
        + "\",\"definitionPlugin\":false}]}]}";
  }

  private static boolean valid(String json) {
    return SCHEMA.validate(json, InputFormat.JSON).isEmpty();
  }

  @Test
  void theArtifactIsASchemaWithItsIdAndRef() {
    byte[] bytes = PluginManifestFormat.v1().bytes();
    JsonObject schema = (JsonObject) OffJson.parse(bytes).value();
    assertThat(schema.members().get("$id")).isEqualTo(new JsonString(PluginManifestFormat.ID));
    assertThat(schema.members().get("$schema"))
        .isEqualTo(new JsonString("https://json-schema.org/draft/2020-12/schema"));
    assertThat(PluginManifestFormat.v1().ref().id()).isEqualTo(PluginManifestFormat.ID);
    assertThat(PluginManifestFormat.v1().ref().digest()).isEqualTo(Digests.sha256(bytes));
    assertThat(PluginManifestFormat.ID)
        .isEqualTo("https://open-fitness-framework.org/ofe/plugin-manifest/v1");
    assertThat(PluginManifestFormat.ENTRY).isEqualTo("META-INF/ofe/plugin-manifest.json");
  }

  @Test
  void v1BytesArePinned() {
    // v1 never changes: a change to the schema file must be a new format id
    assertThat(PluginManifestFormat.v1().ref().digest().value())
        .isEqualTo("70be385fef86adcccc158cbb3916f2cc3d54991363f0d2e4139976445d250079");
  }

  @ParameterizedTest
  @ValueSource(strings = {"a.json", "definitions/a.json", ".hidden/a", "a..b/c", "ä/ö.json"})
  void validPaths(String path) {
    assertThat(valid(manifest(path))).as(path).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "/a", "a/", "a//b", ".", "..", "a/./b", "a/../b", "./a", "a/..", "a\\\\b"})
  void invalidPaths(String path) {
    assertThat(valid(manifest(path))).as(path).isFalse();
  }

  @Test
  void rejectsOtherMembersAndEmptyLists() {
    assertThat(valid(manifest("a").replace("\"checks\"", "\"x\":1,\"checks\""))).isFalse();
    assertThat(valid(manifest("a").replace(PluginManifestFormat.ID, "https://x.example/v1")))
        .isFalse();
    assertThat(valid("{\"format\":\"" + PluginManifestFormat.ID + "\",\"checks\":[]}")).isFalse();
    assertThat(valid(manifest("a").replace("\"definitionPlugin\":false", "\"definitionPlugin\":1")))
        .isFalse();
    assertThat(
            valid(
                manifest("a")
                    .replace("\"id\":\"https://example.org/checks/a\"", "\"id\":\"no-uri\"")))
        .isFalse();
    assertThat(valid(manifest("a").replace("\"version\":\"1.0.0\"", "\"version\":\" \"")))
        .isFalse();
  }
}
