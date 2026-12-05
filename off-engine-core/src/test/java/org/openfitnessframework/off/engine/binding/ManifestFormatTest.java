package org.openfitnessframework.off.engine.binding;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.OffEngine;

class ManifestFormatTest {

  /** SHA-256 of the v1 schema bytes. v1 never changes: a new digest means a new format id. */
  static final String V1_DIGEST =
      "e06fd8abed1dbba20e889b169835cc461ad84b10e09428378747d0db00428434";

  private final ManifestFormat format = OffEngine.create().manifestFormat();

  @Test
  void schemaBytesArePinned() {
    assertThat(Digests.sha256(format.bytes()).value()).isEqualTo(V1_DIGEST);
    assertThat(format.ref().id()).isEqualTo(ManifestFormat.ID);
    assertThat(format.ref().digest().value()).isEqualTo(V1_DIGEST);
  }

  @Test
  void bytesAreACopy() {
    byte[] bytes = format.bytes();
    bytes[0] = 0;
    assertThat(format.bytes()[0]).isEqualTo((byte) '{');
    assertThat(ManifestFormat.v1()).isSameAs(format);
  }

  @Test
  void isAJsonSchema202012WithTheFormatId() {
    JsonObject schema = (JsonObject) OffJson.parse(format.bytes()).value();
    assertThat(schema.get("$schema"))
        .contains(new JsonString("https://json-schema.org/draft/2020-12/schema"));
    assertThat(schema.get("$id")).contains(new JsonString(ManifestFormat.ID));
  }

  @Test
  void descriptionsStateTheRulesTheSchemaCannotExpress() {
    String text = new String(format.bytes(), StandardCharsets.UTF_8);
    assertThat(text)
        .contains("RFC 8785")
        .contains("JCS")
        .contains("SHA-256 of exactly these bytes")
        .contains("sorted in ascending order of the UTF-8 bytes of path")
        .contains("No two entries have the same path")
        .contains("no leading \\\"/\\\"")
        .contains("no trailing \\\"/\\\"")
        .contains("no empty, \\\".\\\" or \\\"..\\\" segments")
        .contains("without Unicode normalisation")
        .contains("hidden files included");
  }
}
