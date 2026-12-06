package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;

/** The response check of the E2E tests rejects what the document does not describe. */
class ApiContractTest {

  private static final String DOCUMENT =
      """
      {"openapi":"3.1.0","paths":{"/v1/jobs":{"post":{"responses":{
        "202":{"description":"ok","headers":{"Location":{"$ref":"#/components/headers/Loc"}},
          "content":{"application/json":{"schema":{"$ref":"#/components/schemas/Job"}}}}}}}},
       "components":{"headers":{"Loc":{"required":true,"schema":{"type":"string"}}},
        "schemas":{"Job":{"type":"object","required":["id"],
          "properties":{"id":{"type":"string"},"status":{"$ref":"#/components/schemas/S"}}},
         "S":{"enum":["queued"]}}}}
      """;

  private final ApiContract contract = new ApiContract(E2EClient.JSON.readTree(DOCUMENT));

  @Test
  void acceptsADocumentedResponse() {
    assertThatCode(() ->
            contract.assertMatches(
                "post",
                "/v1/jobs",
                response(
                    202,
                    Map.of("Content-Type", "application/json", "Location", "x"),
                    "{\"id\":\"1\",\"status\":\"queued\"}")))
        .doesNotThrowAnyException();
  }

  @Test
  void rejectsAWrongBodyStatusTypeOrMissingHeader() {
    Map<String, String> headers = Map.of("Content-Type", "application/json", "Location", "x");
    assertThatThrownBy(() ->
            contract.assertMatches(
                "post", "/v1/jobs", response(202, headers, "{\"id\":\"1\",\"status\":\"x\"}")))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() ->
            contract.assertMatches("post", "/v1/jobs", response(201, headers, "{\"id\":\"1\"}")))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() ->
            contract.assertMatches(
                "post",
                "/v1/jobs",
                response(202, Map.of("Content-Type", "text/plain", "Location", "x"), "{}")))
        .isInstanceOf(AssertionError.class);
    assertThatThrownBy(() ->
            contract.assertMatches(
                "post",
                "/v1/jobs",
                response(202, Map.of("Content-Type", "application/json"), "{\"id\":\"1\"}")))
        .isInstanceOf(AssertionError.class);
  }

  private static HttpResponse<String> response(
      int status, Map<String, String> headers, String body) {
    Map<String, List<String>> map =
        headers.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, e -> List.of(e.getValue())));
    HttpHeaders real = HttpHeaders.of(map, (a, b) -> true);
    return new HttpResponse<>() {
      @Override
      public int statusCode() {
        return status;
      }

      @Override
      public HttpRequest request() {
        return HttpRequest.newBuilder(URI.create("http://localhost/")).build();
      }

      @Override
      public Optional<HttpResponse<String>> previousResponse() {
        return Optional.empty();
      }

      @Override
      public HttpHeaders headers() {
        return real;
      }

      @Override
      public String body() {
        return body;
      }

      @Override
      public Optional<SSLSession> sslSession() {
        return Optional.empty();
      }

      @Override
      public URI uri() {
        return URI.create("http://localhost/");
      }

      @Override
      public HttpClient.Version version() {
        return HttpClient.Version.HTTP_1_1;
      }
    };
  }
}
