package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code /openapi.json} is served and is a valid OpenAPI 3.1 document (PROJ-2 AC-7) that describes
 * the job API (PROJ-13 AC-25).
 */
class OpenApiE2EIT {

  /** Official OpenAPI 3.1 JSON Schema, https://spec.openapis.org/oas/3.1/schema/2022-10-07. */
  private static final String OAS_31_SCHEMA = "/openapi/oas-3.1-schema-2022-10-07.json";

  @Test
  void openApiDocumentIsServedAsJson() {
    HttpResponse<String> response = E2EClient.get("openapi.json");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
  }

  @Test
  void openApiDocumentIsValidOpenApi31() {
    JsonNode document = E2EClient.openApiDocument();

    assertThat(document.path("openapi").asString()).startsWith("3.1.");
    assertThat(E2EClient.validate(OAS_31_SCHEMA, document)).isEmpty();
  }

  @Test
  void openApiDocumentDescribesTheOperationalEndpoints() {
    JsonNode paths = E2EClient.openApiDocument().path("paths");

    assertThat(paths.propertyNames())
        .contains(
            "/livez",
            "/readyz",
            "/health",
            "/openapi.json",
            "/.well-known/jwks.json",
            "/v1/jobs",
            "/v1/jobs/{id}",
            "/v1/jobs/{id}/report");
  }

  @Test
  void validatorRejectsAnInvalidDocument() {
    JsonNode invalid = E2EClient.JSON.readTree("{\"openapi\":\"3.1.0\",\"paths\":{}}");

    assertThat(E2EClient.validate(OAS_31_SCHEMA, invalid)).isNotEmpty();
  }
}
