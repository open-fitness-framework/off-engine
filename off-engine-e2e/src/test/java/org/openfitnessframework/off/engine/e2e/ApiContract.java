package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Checks a real response against the OpenAPI document the service serves (PROJ-13 AC-25): the
 * status code is documented for the operation, the content type is one of the documented ones, the
 * body validates against the documented schema, and every required header is present.
 */
final class ApiContract {

  private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

  private final JsonNode document;

  ApiContract(JsonNode document) {
    this.document = document;
  }

  /**
   * Asserts that the response matches the documented operation.
   *
   * @param method the HTTP method, e.g. {@code get}
   * @param path the path template as in the document, e.g. {@code /v1/jobs/{id}}
   * @param response the real response
   */
  void assertMatches(String method, String path, HttpResponse<String> response) {
    String where = method.toUpperCase(Locale.ROOT) + " " + path + " " + response.statusCode();
    JsonNode operation = document.path("paths").path(path).path(method.toLowerCase(Locale.ROOT));
    assertThat(operation.isObject()).as(where + ": operation documented").isTrue();
    JsonNode documented = resolve(operation.path("responses").path(response.statusCode() + ""));
    assertThat(documented.isObject()).as(where + ": status documented").isTrue();

    for (Map.Entry<String, JsonNode> header : documented.path("headers").properties()) {
      if (resolve(header.getValue()).path("required").asBoolean(false)) {
        assertThat(response.headers().firstValue(header.getKey()))
            .as(where + ": required header " + header.getKey())
            .isPresent();
      }
    }

    JsonNode content = documented.path("content");
    if (!content.isObject() || content.isEmpty()) {
      return;
    }
    String type = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
    JsonNode media = content.path(type);
    assertThat(media.isObject())
        .as(where + ": content type " + type + " documented as one of " + content.propertyNames())
        .isTrue();
    JsonNode body =
        type.endsWith("json")
            ? E2EClient.JSON.readTree(response.body())
            : StringNode.valueOf(response.body());
    List<Error> errors = E2EClient.validate(schema(media.path("schema")), body);
    assertThat(errors).as(where + ": body " + response.body()).isEmpty();
  }

  private JsonNode resolve(JsonNode node) {
    JsonNode current = node;
    while (current.has("$ref")) {
      String ref = current.path("$ref").asString();
      assertThat(ref).startsWith("#/");
      current = document.at(ref.substring(1));
    }
    return current;
  }

  /** The schema with the document's component schemas as {@code $defs}. */
  private JsonNode schema(JsonNode schema) {
    ObjectNode root = E2EClient.JSON.createObjectNode();
    root.put("$schema", DIALECT);
    root.set("$defs", rewrite(document.path("components").path("schemas").deepCopy()));
    root.set("allOf", E2EClient.JSON.createArrayNode().add(rewrite(schema.deepCopy())));
    return root;
  }

  private static JsonNode rewrite(JsonNode node) {
    if (node instanceof ObjectNode object) {
      JsonNode ref = object.get("$ref");
      if (ref != null && ref.isString()) {
        object.put("$ref", ref.asString().replace("#/components/schemas/", "#/$defs/"));
      }
      for (Map.Entry<String, JsonNode> entry : object.properties()) {
        rewrite(entry.getValue());
      }
    } else if (node.isArray()) {
      for (JsonNode item : node) {
        rewrite(item);
      }
    }
    return node;
  }
}
