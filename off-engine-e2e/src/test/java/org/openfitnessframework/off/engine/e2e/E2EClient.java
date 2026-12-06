package org.openfitnessframework.off.engine.e2e;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared helpers: the running OFE at {@code BASE_URL} and JSON Schema validation. */
final class E2EClient {

  static final JsonMapper JSON = JsonMapper.builder().build();

  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private E2EClient() {}

  static URI baseUrl() {
    String value = System.getenv("BASE_URL");
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("BASE_URL is not set");
    }
    return URI.create(value.endsWith("/") ? value : value + "/");
  }

  static HttpResponse<String> get(String path) {
    return get(path, new String[0]);
  }

  /** {@code GET} with headers given as name, value, name, value, … */
  static HttpResponse<String> get(String path, String... headers) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(baseUrl().resolve(path)).timeout(Duration.ofSeconds(30));
    for (int i = 0; i + 1 < headers.length; i += 2) {
      builder.header(headers[i], headers[i + 1]);
    }
    HttpRequest request = builder.build();
    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  static HttpResponse<String> post(String path, String json) {
    HttpRequest request =
        HttpRequest.newBuilder(baseUrl().resolve(path))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
    try {
      return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  static JsonNode openApiDocument() {
    return JSON.readTree(get("openapi.json").body());
  }

  /** Validates {@code instance} against a JSON Schema (draft 2020-12) given as a node. */
  static List<Error> validate(JsonNode schema, JsonNode instance) {
    return SCHEMAS.getSchema(schema).validate(instance);
  }

  /** Validates {@code instance} against a JSON Schema (draft 2020-12) on the test class path. */
  static List<Error> validate(String schemaResource, JsonNode instance) {
    try (InputStream in = E2EClient.class.getResourceAsStream(schemaResource)) {
      if (in == null) {
        throw new IllegalStateException("missing test resource " + schemaResource);
      }
      Schema schema = SCHEMAS.getSchema(in);
      return schema.validate(instance);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
