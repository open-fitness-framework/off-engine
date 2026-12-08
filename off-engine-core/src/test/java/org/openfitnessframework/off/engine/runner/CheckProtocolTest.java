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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The protocol v1 artifact (PROJ-11 AC-1) and the agreement of the engine's strict readers with the
 * schema: every response and declaration the readers accept validates against the schema, and every
 * one the schema refuses is refused by the readers.
 */
@SuppressWarnings("NullAway") // test lookups of known keys
public class CheckProtocolTest {

  /** The pinned digest of the v1 bytes: v1 never changes. */
  static final String V1_DIGEST =
      "3a0998ee4f3c3dc1b93b3d7eb1e068238e9c4f74423405b542ff30d1844dc876";

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static final Map<String, Schema> SCHEMAS =
      Map.of(
          "root", schema(null),
          "request", schema("request"),
          "response", schema("response"),
          "declaration", schema("declaration"));

  private static Schema schema(String definition) {
    String text = new String(CheckProtocol.v1().bytes(), StandardCharsets.UTF_8);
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
   * Validates a document against one part of the protocol schema.
   *
   * @param json the document
   * @param part {@code request}, {@code response}, {@code declaration} or {@code root}
   * @return the errors
   */
  public static List<Error> violations(String json, String part) {
    return SCHEMAS.get(part).validate(json, InputFormat.JSON);
  }

  @Test
  void theArtifactIsOneSchemaWithItsRef() {
    byte[] bytes = CheckProtocol.v1().bytes();
    ObjectNode tree = (ObjectNode) MAPPER.readTree(bytes);
    assertThat(tree.get("$schema").asString())
        .isEqualTo("https://json-schema.org/draft/2020-12/schema");
    assertThat(tree.get("$id").asString())
        .isEqualTo("https://open-fitness-framework.org/ofe/check-protocol/v1")
        .isEqualTo(CheckProtocol.ID)
        .isEqualTo(ExternalCheckProtocol.V1);
    assertThat(tree.get("$defs").has("request")).isTrue();
    assertThat(tree.get("$defs").has("response")).isTrue();
    assertThat(tree.get("$defs").has("declaration")).isTrue();
    assertThat(CheckProtocol.v1().ref().id()).isEqualTo(CheckProtocol.ID);
    assertThat(CheckProtocol.v1().ref().digest()).isEqualTo(Digests.sha256(bytes));
    assertThat(CheckProtocol.v1().ref().digest().value()).isEqualTo(V1_DIGEST);
    // a fresh copy each time
    bytes[0] = 0;
    assertThat(CheckProtocol.v1().bytes()[0]).isEqualTo((byte) '{');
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
                new String(CheckProtocol.v1().bytes(), StandardCharsets.UTF_8), InputFormat.JSON))
        .isEmpty();
  }

  private static final String P = "\"protocol\":\"" + CheckProtocol.ID + "\"";

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:cantTell\","
            + "\"reason\":\"INCONCLUSIVE\"},\"limitations\":[\"x\"]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"decimal\",\"value\":\"0.5\","
            + "\"unit\":\"http://qudt.org/vocab/unit/UNITLESS\"}},\"details\":{\"a\":\"1\"}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"boolean\",\"value\":true}}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"notExecuted\"},"
            + "\"evidence\":[{\"path\":\"a/b.json\",\"mediaType\":\"application/json\","
            + "\"role\":\"log\",\"description\":\"d\"}],\"limitations\":[]}",
      })
  void validResponsesAreAcceptedByBoth(String json) {
    assertThat(violations(json, "response")).isEmpty();
    assertThat(violations(json, "root")).isEmpty();
    assertThat(Responses.read(json.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(LaunchOutcome.Completed.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "[]",
        "{\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"}}",
        "{\"protocol\":\"urn:x\",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"}}",
        "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"passed\"}}",
        "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\",\"reason\":\"X\"}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\","
            + "\"value\":{\"type\":\"integer\",\"value\":\"1\"}}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"outcome\":\"earl:passed\"}}",
        "{" + P + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"done\"}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"decimal\",\"value\":0.5}}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"boolean\",\"value\":\"true\"}}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"float\",\"value\":\"1\"}}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"measurement\",\"executionStatus\":\"completed\","
            + "\"value\":{\"type\":\"integer\",\"value\":\"1\",\"unit\":\"no-uri\"}}}",
        "{" + P + ",\"result\":{\"kind\":\"other\"}}",
        "{" + P + ",\"result\":{\"outcome\":\"earl:passed\"}}",
        "{" + P + ",\"result\":[]}",
        "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},\"details\":[]}",
        "{" + P + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},\"extra\":1}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"limitations\":[1]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"limitations\":\"x\"}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":{}}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[{\"path\":\"\",\"mediaType\":\"a/b\",\"role\":\"log\"}]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[{\"path\":\"a\",\"mediaType\":\"json\",\"role\":\"log\"}]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[{\"path\":\"a\",\"mediaType\":\"a/b\",\"role\":\"proof\"}]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[{\"path\":\"a\",\"mediaType\":\"a/b\"}]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[{\"path\":\"a\",\"mediaType\":\"a/b\",\"role\":\"log\","
            + "\"description\":1}]}",
        "{"
            + P
            + ",\"result\":{\"kind\":\"test\",\"outcome\":\"earl:passed\"},"
            + "\"evidence\":[1]}",
      })
  void invalidResponsesAreRefusedByBoth(String json) {
    assertThat(violations(json, "response")).isNotEmpty();
    assertThat(Responses.read(json.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(LaunchOutcome.OutputInvalid.class);
  }

  @Test
  void emptyNonJsonAndOversizedResponsesAreInvalid() {
    assertThat(Responses.read(new byte[0]))
        .isEqualTo(new LaunchOutcome.OutputInvalid(List.of("JSON_SYNTAX")));
    assertThat(Responses.read("nope".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(LaunchOutcome.OutputInvalid.class);
    assertThat(Responses.read(new byte[Responses.MAX_BYTES + 1]))
        .isEqualTo(new LaunchOutcome.OutputInvalid(List.of("RESOURCE_LIMIT")));
  }

  private static final String REF =
      "{\"id\":\"https://example.org/def/a\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
          + "a".repeat(64)
          + "\"}}";

  private static String declaration(String extra) {
    return "{\"id\":\"https://example.org/checks/a\",\"version\":\"1\","
        + P
        + ",\"definitions\":["
        + REF
        + "],\"command\":[\"./run\",\"--x\"]"
        + extra
        + "}";
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ",\"timeoutSeconds\":30"})
  void validDeclarationsAreAcceptedByBoth(String extra) {
    String json = declaration(extra);
    assertThat(violations(json, "declaration")).isEmpty();
    assertThat(violations(json, "root")).isEmpty();
    Declarations.Result read = Declarations.read(json.getBytes(StandardCharsets.UTF_8));
    assertThat(read.problems()).isEmpty();
    assertThat(read.declaration()).isNotNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ",\"timeoutSeconds\":0",
        ",\"timeoutSeconds\":1.5",
        ",\"timeoutSeconds\":\"5\"",
        ",\"shell\":true",
      })
  void invalidDeclarationsAreRefusedByBoth(String extra) {
    String json = declaration(extra);
    assertThat(violations(json, "declaration")).isNotEmpty();
    assertThat(Declarations.read(json.getBytes(StandardCharsets.UTF_8)).problems()).isNotEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "[]",
        "{\"id\":\"https://e.org/c\",\"version\":\"1\","
            + "\"protocol\":1,"
            + "\"definitions\":[],\"command\":[\"x\"]}",
        "{\"id\":\"https://e.org/c\",\"version\":\" \",\"protocol\":\"x\","
            + "\"definitions\":[],\"command\":[\"x\"]}",
        "{\"id\":\"https://e.org/c\",\"version\":\"1\",\"protocol\":\"x\","
            + "\"definitions\":[{\"id\":\"https://e.org/d\"}],\"command\":[\"x\"]}",
        "{\"id\":\"https://e.org/c\",\"version\":\"1\",\"protocol\":\"x\","
            + "\"definitions\":{},\"command\":\"x\"}",
        "{\"id\":\"https://e.org/c\",\"version\":\"1\",\"protocol\":\"x\","
            + "\"definitions\":[1],\"command\":[1]}",
        "{\"id\":\"https://e.org/c\",\"version\":\"1\",\"protocol\":\"x\","
            + "\"definitions\":[{\"id\":\"no\",\"digest\":{\"algorithm\":\"md5\",\"value\":\"x\"}}],"
            + "\"command\":[\"\"]}",
      })
  void brokenDeclarationsAreInvalid(String json) {
    assertThat(violations(json, "declaration")).isNotEmpty();
    assertThat(Declarations.read(json.getBytes(StandardCharsets.UTF_8)).problems()).isNotEmpty();
  }

  @Test
  void duplicateDefinitionsAndOtherProtocols() {
    String twice = declaration("").replace("[" + REF + "]", "[" + REF + "," + REF + "]");
    assertThat(violations(twice, "declaration")).isNotEmpty();
    assertThat(Declarations.read(twice.getBytes(StandardCharsets.UTF_8)).problems()).isNotEmpty();
    String other = declaration("").replace("/v1", "/v3");
    assertThat(violations(other, "declaration")).isNotEmpty();
    Declarations.Result read = Declarations.read(other.getBytes(StandardCharsets.UTF_8));
    assertThat(read.problems()).isEmpty();
    assertThat(read.unsupportedProtocol()).endsWith("/v3");
    // PROJ-24: v2 is spoken now, but a v1 schema never accepts it
    String v2 = declaration("").replace("/v1", "/v2");
    assertThat(violations(v2, "declaration")).isNotEmpty();
    assertThat(Declarations.read(v2.getBytes(StandardCharsets.UTF_8)).unsupportedProtocol())
        .isNull();
    assertThat(Declarations.read("{".getBytes(StandardCharsets.UTF_8)).problems()).isNotEmpty();
  }
}
