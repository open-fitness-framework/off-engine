package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.runner.internal.Declarations;
import org.openfitnessframework.off.engine.runner.internal.Responses;
import org.openfitnessframework.off.engine.spi.ExternalCheckProtocol;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The protocol v2 artifact (PROJ-24 AC-1, AC-2) and the agreement of the engine's strict readers
 * with the v2 schema (AC-3, AC-4, AC-11).
 */
@SuppressWarnings("NullAway") // test lookups of known keys
public class CheckProtocolV2Test {

  /** The pinned digest of the v2 bytes: v2 never changes. */
  static final String V2_DIGEST =
      "075b5ce63d8e4709121505669202f73ccf87529c7c9d0a3088160517325acf54";

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static final Map<String, Schema> SCHEMAS =
      Map.of(
          "root", schema(null),
          "request", schema("request"),
          "response", schema("response"),
          "declaration", schema("declaration"));

  private static Schema schema(String definition) {
    String text = new String(CheckProtocol.v2().bytes(), StandardCharsets.UTF_8);
    if (definition != null) {
      ObjectNode tree = (ObjectNode) MAPPER.readTree(text);
      tree.remove("oneOf");
      tree.put("$ref", "#/$defs/" + definition);
      text = tree.toString();
    }
    return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        .getSchema(text, InputFormat.JSON);
  }

  /**
   * Validates a document against one part of the v2 schema.
   *
   * @param json the document
   * @param part {@code request}, {@code response}, {@code declaration} or {@code root}
   * @return the errors
   */
  public static List<Error> violations(String json, String part) {
    return SCHEMAS.get(part).validate(json, InputFormat.JSON);
  }

  @Test
  void theArtifactIsOneSchemaWithItsRefAndV1IsUnchanged() {
    byte[] bytes = CheckProtocol.v2().bytes();
    ObjectNode tree = (ObjectNode) MAPPER.readTree(bytes);
    assertThat(tree.get("$schema").asString())
        .isEqualTo("https://json-schema.org/draft/2020-12/schema");
    assertThat(tree.get("$id").asString())
        .isEqualTo("https://open-fitness-framework.org/ofe/check-protocol/v2")
        .isEqualTo(CheckProtocol.V2_ID)
        .isEqualTo(ExternalCheckProtocol.V2);
    assertThat(CheckProtocol.v2().ref().id()).isEqualTo(CheckProtocol.V2_ID);
    assertThat(CheckProtocol.v2().ref().digest()).isEqualTo(Digests.sha256(bytes));
    assertThat(CheckProtocol.v2().ref().digest().value()).isEqualTo(V2_DIGEST);
    assertThat(CheckProtocol.v2().version()).isEqualTo(2);
    assertThat(CheckProtocol.v2().id()).isEqualTo(CheckProtocol.V2_ID);
    assertThat(CheckProtocol.v1().ref().digest().value()).isEqualTo(CheckProtocolTest.V1_DIGEST);
    assertThat(CheckProtocol.of(1)).containsSame(CheckProtocol.v1());
    assertThat(CheckProtocol.of(2)).containsSame(CheckProtocol.v2());
    assertThat(CheckProtocol.of(3)).isEmpty();
    assertThat(CheckProtocol.byId(CheckProtocol.ID)).containsSame(CheckProtocol.v1());
    assertThat(CheckProtocol.byId(CheckProtocol.V2_ID)).containsSame(CheckProtocol.v2());
    assertThat(CheckProtocol.byId("urn:x")).isEmpty();
    bytes[0] = 0;
    assertThat(CheckProtocol.v2().bytes()[0]).isEqualTo((byte) '{');
  }

  @Test
  void theSchemaIsValidJsonSchema2020() {
    Schema meta =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(
                com.networknt.schema.SchemaLocation.of(
                    "https://json-schema.org/draft/2020-12/schema"));
    assertThat(
            meta.validate(
                new String(CheckProtocol.v2().bytes(), StandardCharsets.UTF_8), InputFormat.JSON))
        .isEmpty();
  }

  @Test
  void v2EqualsV1ExceptForTheListedChanges() {
    // AC-2: remove exactly the v2 additions and the version-specific texts from both; the rest
    // must be identical
    ObjectNode v1 = (ObjectNode) MAPPER.readTree(CheckProtocol.v1().bytes());
    ObjectNode v2 = (ObjectNode) MAPPER.readTree(CheckProtocol.v2().bytes());
    ObjectNode defs = (ObjectNode) v2.get("$defs");
    assertThat(defs.get("protocol").get("const").asString()).isEqualTo(CheckProtocol.V2_ID);
    JsonNode pointers = defs.get("declaration").get("properties").get("artifactParameters");
    assertThat(pointers.get("type").asString()).isEqualTo("array");
    assertThat(pointers.get("minItems").asInt()).isEqualTo(1);
    assertThat(defs.get("declaration").get("required").toString())
        .doesNotContain("artifactParameters");
    assertThat(defs.get("request").get("required").toString()).doesNotContain("artifacts");
    for (String rule : List.of("16 MiB", "read-only", "CHECK_FAILED", "available", "sorted")) {
      assertThat(v2.get("description").asString()).contains(rule);
    }
    ((ObjectNode) defs.get("declaration").get("properties")).remove("artifactParameters");
    ((ObjectNode) defs.get("request").get("properties")).remove("artifacts");
    defs.remove("jsonPointer");
    defs.remove("artifactEntry");
    for (ObjectNode tree : List.of(v1, v2)) {
      tree.remove("$id");
      tree.remove("title");
      tree.remove("description");
      ((ObjectNode) tree.get("$defs").get("protocol")).remove("const");
    }
    assertThat(v2).isEqualTo(v1);
  }

  private static final String P = "\"protocol\":\"" + CheckProtocol.V2_ID + "\"";

  private static final String REF =
      "{\"id\":\"https://example.org/def/a\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
          + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
          + "\"}}";

  private static String declaration(String protocol, String extra) {
    return "{\"id\":\"https://example.org/checks/a\",\"version\":\"1\",\"protocol\":\""
        + protocol
        + "\",\"definitions\":["
        + REF
        + "],\"command\":[\"./run\"]"
        + extra
        + "}";
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        ",\"artifactParameters\":[\"/schema\"]",
        ",\"artifactParameters\":[\"/codelists/*\",\"/a~1b/~0c\",\"/list/0/ref\",\"\",\"/\"]",
      })
  void validV2DeclarationsAreAcceptedByBoth(String extra) {
    String json = declaration(CheckProtocol.V2_ID, extra);
    assertThat(violations(json, "declaration")).isEmpty();
    assertThat(violations(json, "root")).isEmpty();
    Declarations.Result read = Declarations.read(json.getBytes(StandardCharsets.UTF_8));
    assertThat(read.problems()).isEmpty();
    assertThat(read.unsupportedProtocol()).isNull();
    assertThat(read.declaration().protocol()).isEqualTo(CheckProtocol.V2_ID);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ",\"artifactParameters\":[]",
        ",\"artifactParameters\":\"/schema\"",
        ",\"artifactParameters\":[1]",
        ",\"artifactParameters\":[\"schema\"]",
        ",\"artifactParameters\":[\"/a~2\"]",
        ",\"artifactParameters\":[\"/a~\"]",
        ",\"artifactParameters\":[\"/a\",\"/a\"]",
      })
  void invalidArtifactParametersAreRefusedByBoth(String extra) {
    String json = declaration(CheckProtocol.V2_ID, extra);
    assertThat(violations(json, "declaration")).isNotEmpty();
    assertThat(Declarations.read(json.getBytes(StandardCharsets.UTF_8)).problems()).isNotEmpty();
  }

  @Test
  void aV1DeclarationWithArtifactParametersIsRefusedByV1AndTheReader() {
    String json = declaration(CheckProtocol.ID, ",\"artifactParameters\":[\"/schema\"]");
    assertThat(CheckProtocolTest.violations(json, "declaration")).isNotEmpty();
    Declarations.Result read = Declarations.read(json.getBytes(StandardCharsets.UTF_8));
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> assertThat(p).contains("/artifactParameters").contains("v1"));
    assertThat(read.declaration()).isNull();
  }

  @Test
  void theReaderNamesTheInvalidEntry() {
    String json = declaration(CheckProtocol.V2_ID, ",\"artifactParameters\":[\"/ok\",\"bad\"]");
    assertThat(Declarations.read(json.getBytes(StandardCharsets.UTF_8)).problems())
        .singleElement()
        .satisfies(p ->
            assertThat(p)
                .contains("/artifactParameters/1")
                .contains("\"bad\"")
                .contains("JSON Pointer"));
  }

  @Test
  void v2ResponsesAreReadExactlyLikeV1ResponsesWithTheirOwnId() {
    String passed = "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"}}";
    assertThat(violations(passed, "response")).isEmpty();
    assertThat(Responses.read(passed.getBytes(StandardCharsets.UTF_8), CheckProtocol.V2_ID))
        .isInstanceOf(LaunchOutcome.Completed.class);
    // the v1 id in a v2 response, the v2 id in a v1 response: invalid, as in v1
    String v1 = passed.replace("/v2", "/v1");
    assertThat(violations(v1, "response")).isNotEmpty();
    assertThat(Responses.read(v1.getBytes(StandardCharsets.UTF_8), CheckProtocol.V2_ID))
        .isEqualTo(new LaunchOutcome.OutputInvalid(List.of("INVALID_VALUE")));
    assertThat(Responses.read(passed.getBytes(StandardCharsets.UTF_8)))
        .isEqualTo(new LaunchOutcome.OutputInvalid(List.of("INVALID_VALUE")));
    // the same limits
    assertThat(Responses.read(new byte[Responses.MAX_BYTES + 1], CheckProtocol.V2_ID))
        .isEqualTo(new LaunchOutcome.OutputInvalid(List.of("RESOURCE_LIMIT")));
    String unknown = passed.replace("}}", "},\"extra\":1}");
    assertThat(violations(unknown, "response")).isNotEmpty();
    assertThat(Responses.read(unknown.getBytes(StandardCharsets.UTF_8), CheckProtocol.V2_ID))
        .isInstanceOf(LaunchOutcome.OutputInvalid.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[]",
        "[{\"artifact\":" + REF + ",\"path\":\"/tmp/x/artifacts/1\"}]",
        "[{\"artifact\":" + REF + ",\"available\":false}]",
      })
  void artifactEntriesHaveExactlyTwoShapes(String artifacts) {
    assertThat(violations(request(artifacts), "request")).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[{\"artifact\":" + REF + "}]",
        "[{\"artifact\":" + REF + ",\"available\":true}]",
        "[{\"artifact\":" + REF + ",\"path\":\"/x\",\"available\":false}]",
        "[{\"artifact\":" + REF + ",\"available\":false,\"reason\":\"missing\"}]",
        "[{\"artifact\":" + REF + ",\"content\":\"e30=\",\"available\":false}]",
        "{}",
      })
  void otherArtifactEntriesAreInvalid(String artifacts) {
    assertThat(violations(request(artifacts), "request")).isNotEmpty();
  }

  private static String request(String artifacts) {
    return "{"
        + P
        + ",\"check\":{\"id\":\"https://example.org/checks/a\",\"version\":\"1\"},\"definition\":"
        + REF
        + ",\"definitionDocument\":{},\"parameters\":{},\"artifacts\":"
        + artifacts
        + ",\"snapshot\":{\"digestKind\":\"content\",\"path\":\"/d\"},\"outputDir\":\"/o\","
        + "\"deadline\":\"2026-12-08T10:00:00Z\"}";
  }
}
