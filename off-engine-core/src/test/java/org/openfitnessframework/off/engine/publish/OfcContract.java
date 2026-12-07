package org.openfitnessframework.off.engine.publish;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The pinned copy of the OFC's OpenAPI document ({@code /ofc/openapi.yaml}, source in {@code
 * /ofc/SOURCE.md}) and the checks of the stand-in OFC: a request names a documented operation with
 * its required query parameters and headers; an answer has a documented status, its required
 * headers and a body that validates against the documented schema.
 */
public final class OfcContract {

  private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
  static final JsonMapper JSON = JsonMapper.builder().build();

  private static @Nullable OfcContract instance;

  private final JsonNode document;

  private OfcContract(JsonNode document) {
    this.document = document;
  }

  /**
   * The pinned document, read once.
   *
   * @return the contract
   */
  public static synchronized OfcContract get() {
    OfcContract current = instance;
    if (current == null) {
      try (InputStream in = OfcContract.class.getResourceAsStream("/ofc/openapi.yaml")) {
        if (in == null) {
          throw new IllegalStateException("/ofc/openapi.yaml is missing");
        }
        current = new OfcContract(YAMLMapper.builder().build().readTree(in));
        instance = current;
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return current;
  }

  /**
   * The document's {@code info.version}.
   *
   * @return the version
   */
  public String version() {
    return document.path("info").path("version").asString();
  }

  /**
   * Checks a request.
   *
   * @param method the method, e.g. {@code POST}
   * @param path the path template, e.g. {@code /v1/artifacts}
   * @param query the query parameters
   * @param headers the request headers, lower-case names
   * @return the problems, empty when the request matches
   */
  public List<String> checkRequest(
      String method, String path, Map<String, String> query, Map<String, String> headers) {
    List<String> problems = new ArrayList<>();
    String where = method + " " + path;
    JsonNode operation = operation(method, path);
    if (!operation.isObject()) {
      problems.add(where + ": operation not documented");
      return problems;
    }
    for (JsonNode parameter : operation.path("parameters")) {
      JsonNode p = resolve(parameter);
      String name = p.path("name").asString();
      String in = p.path("in").asString();
      String value =
          switch (in) {
            case "query" -> query.get(name);
            case "header" -> headers.get(name.toLowerCase(Locale.ROOT));
            default -> null;
          };
      if (value == null) {
        if (p.path("required").asBoolean(false)) {
          problems.add(where + ": required " + in + " parameter " + name + " missing");
        }
        continue;
      }
      JsonNode schema = p.path("schema");
      JsonNode instanceValue =
          schema.path("type").asString("").equals("integer") && value.matches("\\d+")
              ? JSON.getNodeFactory().numberNode(Long.parseLong(value))
              : JSON.getNodeFactory().stringNode(value);
      for (Error e : validate(schema(schema), instanceValue)) {
        problems.add(where + ": parameter " + name + ": " + e.getMessage());
      }
    }
    for (String name : query.keySet()) {
      boolean documented = false;
      for (JsonNode parameter : operation.path("parameters")) {
        JsonNode p = resolve(parameter);
        if (p.path("in").asString().equals("query") && p.path("name").asString().equals(name)) {
          documented = true;
        }
      }
      if (!documented) {
        problems.add(where + ": query parameter " + name + " not documented");
      }
    }
    if (operation.path("security").isArray() && !headers.containsKey("authorization")) {
      problems.add(where + ": no Authorization header");
    }
    return problems;
  }

  /**
   * Checks an answer.
   *
   * @param method the method
   * @param path the path template
   * @param status the status
   * @param headers the response headers (names as sent)
   * @param contentType the content type, or {@code null} without a body
   * @param body the body, or {@code null}
   * @return the problems, empty when the answer matches
   */
  public List<String> checkAnswer(
      String method,
      String path,
      int status,
      Map<String, String> headers,
      @Nullable String contentType,
      byte @Nullable [] body) {
    List<String> problems = new ArrayList<>();
    String where = method + " " + path + " " + status;
    JsonNode documented = resolve(operation(method, path).path("responses").path("" + status));
    if (!documented.isObject()) {
      problems.add(where + ": status not documented");
      return problems;
    }
    for (Map.Entry<String, JsonNode> header : documented.path("headers").properties()) {
      if (resolve(header.getValue()).path("required").asBoolean(false)
          && headers.keySet().stream().noneMatch(h -> h.equalsIgnoreCase(header.getKey()))) {
        problems.add(where + ": required header " + header.getKey() + " missing");
      }
    }
    JsonNode content = documented.path("content");
    if (!content.isObject() || content.isEmpty()) {
      return problems;
    }
    String type = contentType == null ? "" : contentType.split(";", 2)[0].strip();
    JsonNode media = content.path(type);
    if (!media.isObject() || body == null) {
      problems.add(where + ": content type " + type + " not documented");
      return problems;
    }
    for (Error e : validate(schema(media.path("schema")), JSON.readTree(body))) {
      problems.add(where + ": body: " + e.getMessage());
    }
    return problems;
  }

  private JsonNode operation(String method, String path) {
    return document.path("paths").path(path).path(method.toLowerCase(Locale.ROOT));
  }

  private JsonNode resolve(JsonNode node) {
    JsonNode current = node;
    while (current.has("$ref")) {
      current = document.at(current.path("$ref").asString().substring(1));
    }
    return current;
  }

  private static List<Error> validate(JsonNode schema, JsonNode instance) {
    return SCHEMAS.getSchema(schema).validate(instance);
  }

  /** The schema with the document's component schemas as {@code $defs}. */
  private JsonNode schema(JsonNode schema) {
    ObjectNode root = JSON.createObjectNode();
    root.put("$schema", DIALECT);
    root.set("$defs", rewrite(document.path("components").path("schemas").deepCopy()));
    root.set("allOf", JSON.createArrayNode().add(rewrite(schema.deepCopy())));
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
