package org.openfitnessframework.off.engine.server.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** The hand-written OpenAPI 3.1 document of the HTTP API, converted from YAML to JSON. */
public final class OpenApiDocument {

  /** Class path location of the document. */
  public static final String RESOURCE = "/openapi/openapi.yaml";

  private OpenApiDocument() {}

  /**
   * Reads {@value #RESOURCE} and returns it as a JSON document.
   *
   * @return the document as JSON text
   * @throws IllegalStateException if the resource is missing
   */
  public static String json() {
    try (InputStream in = OpenApiDocument.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("OpenAPI document missing: " + RESOURCE);
      }
      JsonNode document = YAMLMapper.builder().build().readTree(in);
      return JsonMapper.builder().build().writeValueAsString(document);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read the OpenAPI document", e);
    }
  }
}
