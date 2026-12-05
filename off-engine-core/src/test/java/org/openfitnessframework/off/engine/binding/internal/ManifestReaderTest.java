package org.openfitnessframework.off.engine.binding.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.binding.BindingTestData;

class ManifestReaderTest {

  private static final String E =
      "{\"algorithm\":\"sha-256\",\"value\":\""
          + "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\"}";
  private static final String F =
      "\"format\":\"https://open-fitness-framework.org/ofe/manifest-format/v1\"";

  private static EngineValidation<List<ManifestEntry>> read(String json) {
    return ManifestReader.read(json.getBytes(StandardCharsets.UTF_8));
  }

  private static String entry(String path) {
    return "{\"digest\":" + E + ",\"path\":\"" + path + "\",\"size\":0}";
  }

  private static List<String> codes(String json) {
    return read(json).violations().stream().map(EngineViolation::code).toList();
  }

  @Test
  void readsTheFixture() {
    List<ManifestEntry> entries =
        ManifestReader.read(BindingTestData.resource("fixture-manifest.json")).value();
    assertThat(entries).hasSize(10);
    assertThat(entries.getFirst().path()).isEqualTo(".hidden");
  }

  @Test
  void validMinimalManifest() {
    assertThat(read("{\"files\":[" + entry("a") + "," + entry("b") + "]," + F + "}").isValid())
        .isTrue();
  }

  @Test
  void structureProblems() {
    assertThat(codes("[]")).containsExactly("WRONG_JSON_TYPE");
    assertThat(codes("{")).containsExactly("JSON_SYNTAX");
    assertThat(codes("{}")).containsExactly("MISSING_MEMBER", "MISSING_MEMBER");
    assertThat(codes("{\"files\":1," + F + "}")).containsExactly("WRONG_JSON_TYPE");
    assertThat(codes("{\"files\":[]," + F + "}")).containsExactly("EMPTY_ARRAY");
    assertThat(codes("{\"files\":[" + entry("a") + "],\"format\":\"v1\"}"))
        .containsExactly("INVALID_VALUE");
    assertThat(codes("{\"extra\":1,\"files\":[" + entry("a") + "]," + F + "}"))
        .containsExactly("UNKNOWN_MEMBER");
  }

  @Test
  void entryProblems() {
    assertThat(codes("{\"files\":[1]," + F + "}")).containsExactly("WRONG_JSON_TYPE");
    assertThat(codes("{\"files\":[{}]," + F + "}"))
        .containsExactly("MISSING_MEMBER", "MISSING_MEMBER", "MISSING_MEMBER");
    assertThat(codes("{\"files\":[{\"digest\":" + E + ",\"path\":1,\"size\":0}]," + F + "}"))
        .containsExactly("WRONG_JSON_TYPE");
    assertThat(
            codes("{\"files\":[{\"digest\":" + E + ",\"path\":\"a\",\"size\":\"0\"}]," + F + "}"))
        .containsExactly("WRONG_JSON_TYPE");
    assertThat(codes("{\"files\":[{\"digest\":" + E + ",\"path\":\"a\",\"size\":-1}]," + F + "}"))
        .containsExactly("NOT_AN_INTEGER");
    assertThat(codes("{\"files\":[{\"digest\":" + E + ",\"path\":\"a\",\"size\":1.5}]," + F + "}"))
        .containsExactly("NOT_AN_INTEGER");
    assertThat(
            codes(
                "{\"files\":[{\"digest\":{\"algorithm\":\"sha-1\",\"value\":\"0\"},\"path\":\"a\","
                    + "\"size\":0}],"
                    + F
                    + "}"))
        .contains("INVALID_DIGEST");
    assertThat(
            read("{\"files\":[{\"digest\":" + E + ",\"path\":\"a\",\"size\":0,\"x\":1}]," + F + "}")
                .violations()
                .getFirst()
                .location())
        .isEqualTo("/files/0/x");
  }

  @Test
  void pathRules() {
    for (String bad : List.of("", "/a", "a/", "a//b", ".", "..", "a/./b", "a/../b")) {
      EngineValidation<List<ManifestEntry>> result =
          read("{\"files\":[" + entry(bad) + "]," + F + "}");
      assertThat(result.violations())
          .as(bad)
          .extracting(EngineViolation::code, EngineViolation::location)
          .containsExactly(org.assertj.core.groups.Tuple.tuple("INVALID_PATH", "/files/0/path"));
    }
  }

  @Test
  void orderUniquenessAndByteForm() {
    assertThat(codes("{\"files\":[" + entry("b") + "," + entry("a") + "]," + F + "}"))
        .containsExactly("INVALID_MANIFEST");
    assertThat(codes("{\"files\":[" + entry("a") + "," + entry("a") + "]," + F + "}"))
        .containsExactly("DUPLICATE_ENTRY");
    // UTF-16 order, not UTF-8 order
    assertThat(codes("{\"files\":[" + entry("😀") + "," + entry("ﬀ") + "]," + F + "}"))
        .containsExactly("INVALID_MANIFEST");
    assertThat(codes("{\"files\":[" + entry("a") + "]," + F + "}\n"))
        .containsExactly("INVALID_MANIFEST");
    assertThat(codes("{" + F + ",\"files\":[" + entry("a") + "]}"))
        .containsExactly("INVALID_MANIFEST");
  }
}
