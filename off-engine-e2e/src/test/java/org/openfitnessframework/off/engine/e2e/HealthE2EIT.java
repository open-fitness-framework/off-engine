package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code /livez}, {@code /readyz} and {@code /health} in the test environment (PROJ-2 AC-5, PROJ-3
 * AC-1 to AC-5, AC-8, AC-10, AC-12, AC-13); every response is validated against the OpenAPI
 * document. The test environment's gateway cannot be reached, so {@code gateway-jwks} is down and
 * {@code /health} is {@code degraded}, while {@code /readyz} stays 200.
 */
class HealthE2EIT {

  /**
   * The recognizable test token of {@code deploy/compose.test.yml} (the Compose secret {@code
   * deploy/test-health-token}); not a secret.
   */
  static final String TEST_TOKEN = "test-health-token";

  private final ApiContract contract = new ApiContract(E2EClient.openApiDocument());

  @Test
  void livezAnswers200() {
    assertOkAndDocumented("livez");
  }

  @Test
  void readyzAnswers200WithoutDetails() {
    HttpResponse<String> response = assertOkAndDocumented("readyz");
    assertThat(response.body()).isEqualTo("{\"status\":\"ok\"}");
    contract.assertMatches("get", "/readyz", response);
  }

  @Test
  void healthWithoutOrWithAWrongTokenAnswers401WithoutDetails() {
    for (String[] headers :
        new String[][] {
          {}, {"Authorization", "Bearer wrong-token"}, {"Authorization", "Basic x"}
        }) {
      HttpResponse<String> response = E2EClient.get("health", headers);
      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(response.body())
          .doesNotContain("signing-key")
          .doesNotContain("runner")
          .doesNotContain(TEST_TOKEN);
      contract.assertMatches("get", "/health", response);
    }
  }

  @Test
  void healthWithTheTestTokenReportsEveryConfiguredComponent() {
    long start = System.nanoTime();
    HttpResponse<String> response =
        E2EClient.get("health", "Authorization", "Bearer " + TEST_TOKEN);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));

    assertThat(response.statusCode()).isEqualTo(200);
    contract.assertMatches("get", "/health", response);
    assertThat(response.body()).doesNotContain(TEST_TOKEN).doesNotContain("\"d\"");
    JsonNode health = E2EClient.JSON.readTree(response.body());
    assertThat(health.path("status").asString()).isEqualTo("degraded");
    assertThat(health.path("checksRunner").asString()).isEqualTo("remote");
    assertThat(health.path("version").asString()).isNotEmpty();
    String sha = System.getenv("GITHUB_SHA");
    if (sha != null && !sha.isBlank()) {
      // the pipeline builds the image with GIT_COMMIT = github.sha (AC-10)
      assertThat(health.path("commit").asString()).isEqualTo(sha);
    }
    JsonNode checks = health.path("checks");
    assertThat(checks.propertyNames())
        .containsExactlyInAnyOrder("signing-key", "storage", "runner", "gateway-jwks");
    for (String critical : new String[] {"signing-key", "storage", "runner"}) {
      assertThat(checks.path(critical).path("status").asString()).as(critical).isEqualTo("up");
      assertThat(checks.path(critical).path("critical").asBoolean()).as(critical).isTrue();
    }
    assertThat(checks.path("gateway-jwks").path("status").asString()).isEqualTo("down");
    assertThat(checks.path("gateway-jwks").path("critical").asBoolean()).isFalse();
  }

  private static HttpResponse<String> assertOkAndDocumented(String path) {
    HttpResponse<String> response = E2EClient.get(path);

    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode status = E2EClient.openApiDocument().path("components").path("schemas").path("Status");
    assertThat(status.isObject()).isTrue();
    assertThat(E2EClient.validate(status, E2EClient.JSON.readTree(response.body()))).isEmpty();
    return response;
  }
}
