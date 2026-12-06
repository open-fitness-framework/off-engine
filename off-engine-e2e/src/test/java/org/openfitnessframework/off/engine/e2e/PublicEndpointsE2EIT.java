package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-13 AC-26 in the test environment: the issuer's JWKS is public, and with the test gateway's
 * unreachable JWKS the job API answers {@code 503} (EC-6). Both responses match the OpenAPI
 * document (AC-25).
 */
class PublicEndpointsE2EIT {

  private final ApiContract contract = new ApiContract(E2EClient.openApiDocument());

  @Test
  void theIssuerJwksIsPublic() {
    HttpResponse<String> response = E2EClient.get(".well-known/jwks.json");

    assertThat(response.statusCode()).isEqualTo(200);
    contract.assertMatches("get", "/.well-known/jwks.json", response);
    JsonNode keys = E2EClient.JSON.readTree(response.body()).path("keys");
    assertThat(keys.size()).isPositive();
    assertThat(response.body()).doesNotContain("\"d\"");
  }

  @Test
  void jobsAnswer503WhileTheGatewayJwksIsUnreachable() {
    HttpResponse<String> response = E2EClient.post("v1/jobs", "{}");

    assertThat(response.statusCode()).isEqualTo(503);
    contract.assertMatches("post", "/v1/jobs", response);
    assertThat(E2EClient.JSON.readTree(response.body()).path("code").asString())
        .isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
    assertThat(response.headers().firstValue("Retry-After")).isPresent();
  }
}
