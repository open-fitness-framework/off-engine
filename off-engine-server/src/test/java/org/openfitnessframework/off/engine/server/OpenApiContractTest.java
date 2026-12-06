package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.server.internal.OpenApiDocument;
import org.openfitnessframework.off.engine.server.internal.ServiceCode;
import tools.jackson.databind.JsonNode;

/**
 * The OpenAPI document and the server agree in both directions (AC-25): every route the server
 * registered is in the document and every documented operation is a route; the documented problem
 * codes are exactly the server's.
 */
class OpenApiContractTest {

  @TempDir Path root;
  private ServerFixture fixture;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
  }

  @AfterEach
  void tearDown() throws IOException {
    fixture.close();
  }

  private static JsonNode document() {
    return ServerFixture.JSON.readTree(OpenApiDocument.json());
  }

  private static List<String> documented() {
    List<String> operations = new ArrayList<>();
    JsonNode paths = document().path("paths");
    for (String path : paths.propertyNames()) {
      for (String method : paths.path(path).propertyNames()) {
        if (!method.equals("parameters")) {
          operations.add(method.toUpperCase(Locale.ROOT) + " " + path);
        }
      }
    }
    return operations;
  }

  @Test
  void theServerHasExactlyTheDocumentedEndpoints() {
    OfeServer server =
        fixture.start(
            ServiceSettings.localDefaults(),
            new ServicePaths("/issuer", "/evidence/"),
            null,
            UUID::randomUUID);
    List<String> routes =
        server.routes().stream()
            // the issuer's path is an alias of the JWKS, described there
            .map(r -> r.equals("GET /issuer") ? "GET /.well-known/jwks.json" : r)
            .distinct()
            .toList();

    assertThat(routes).containsExactlyInAnyOrderElementsOf(documented());
  }

  @Test
  void theDocumentedProblemCodesAreTheServersCodes() {
    List<String> documented = new ArrayList<>();
    document()
        .path("components")
        .path("schemas")
        .path("ProblemCode")
        .path("enum")
        .forEach(c -> documented.add(c.asString()));
    assertThat(documented)
        .containsExactlyInAnyOrderElementsOf(
            java.util.Arrays.stream(ServiceCode.values()).map(Enum::name).toList());
  }

  @Test
  void everyJobOperationNeedsTheGatewayTokenAndDocumentsItsErrors() {
    JsonNode paths = document().path("paths");
    for (String path : List.of("/v1/jobs", "/v1/jobs/{id}", "/v1/jobs/{id}/report")) {
      for (String method : paths.path(path).propertyNames()) {
        if (method.equals("parameters")) {
          continue;
        }
        JsonNode operation = paths.path(path).path(method);
        assertThat(operation.path("security").get(0).has("gatewayToken")).isTrue();
        assertThat(operation.path("responses").propertyNames()).contains("401", "500", "503");
      }
    }
  }
}
