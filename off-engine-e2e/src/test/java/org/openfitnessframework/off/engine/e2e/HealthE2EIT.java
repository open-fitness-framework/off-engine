package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code /livez} and {@code /readyz} answer 200 in the test environment, and their bodies match the
 * OpenAPI document (PROJ-2 AC-5).
 */
class HealthE2EIT {

  @Test
  void livezAnswers200() {
    assertOkAndDocumented("livez");
  }

  @Test
  void readyzAnswers200() {
    assertOkAndDocumented("readyz");
  }

  private static void assertOkAndDocumented(String path) {
    HttpResponse<String> response = E2EClient.get(path);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode status = E2EClient.openApiDocument().path("components").path("schemas").path("Status");
    assertThat(status.isObject()).isTrue();
    assertThat(E2EClient.validate(status, E2EClient.JSON.readTree(response.body()))).isEmpty();
  }
}
