package org.openfitnessframework.off.engine.publish.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The parts of the OFC client that need no server. */
class OfcClientTest {

  private final Clock clock = Clock.fixed(Instant.parse("2026-03-01T12:00:00Z"), ZoneOffset.UTC);

  @Test
  void retryAfterInSecondsOrAsAnHttpDate() {
    try (OfcClient client =
        new OfcClient(URI.create("https://ofc.example/base/"), List.of(), clock)) {
      assertThat(client.retryAfter(null)).isNull();
      assertThat(client.retryAfter(" ")).isNull();
      assertThat(client.retryAfter("120")).isEqualTo(Duration.ofMinutes(2));
      assertThat(client.retryAfter("Sun, 01 Mar 2026 12:00:30 GMT"))
          .isEqualTo(Duration.ofSeconds(30));
      assertThat(client.retryAfter("Sun, 01 Mar 2026 11:00:00 GMT")).isEqualTo(Duration.ZERO);
      assertThat(client.retryAfter("-5")).isNull();
      assertThat(client.retryAfter("soon")).isNull();
    }
  }

  @Test
  void locationsAreResolvedAgainstTheBaseUrl() {
    try (OfcClient client =
        new OfcClient(URI.create("https://ofc.example/base/"), List.of(), clock)) {
      assertThat(client.resolve("/v1/artifacts/sha256/ab"))
          .isEqualTo("https://ofc.example/v1/artifacts/sha256/ab");
      assertThat(client.resolve("v1/x")).isEqualTo("https://ofc.example/base/v1/x");
      assertThat(client.resolve("https://other.example/a")).isEqualTo("https://other.example/a");
      assertThat(client.resolve("http://bad host/")).isNull();
    }
  }

  @Test
  void contentDigestIsStructuredFieldBase64() {
    byte[] raw =
        HexFormat.of().parseHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    assertThat(OfcClient.contentDigest(raw))
        .isEqualTo("sha-256=:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=:");
  }

  @Test
  void onlyWellFormedProblemCodesAreTaken() {
    JsonMapper json = JsonMapper.builder().build();
    assertThat(answer(json, "{\"code\":\"REPORT_REJECTED\"}").problemCode())
        .isEqualTo("REPORT_REJECTED");
    assertThat(answer(json, "{\"code\":\"bad code\\n\"}").problemCode()).isNull();
    assertThat(answer(json, "{\"code\":7}").problemCode()).isNull();
    assertThat(answer(json, "{}").problemCode()).isNull();
    assertThat(new OfcClient.Answer(503, null, null, null, null).problemCode()).isNull();
    assertThat(new OfcClient.Answer(201, null, null, null, null).ok()).isTrue();
    assertThat(new OfcClient.Answer(404, null, null, null, null).ok()).isFalse();
    assertThat(OfcClient.Answer.failed(OfcClient.Failure.TIMEOUT).ok()).isFalse();
  }

  @Test
  void onlyWellFormedViolationCodesAreTakenWithoutPointersOrMessages() {
    JsonMapper json = JsonMapper.builder().build();
    String body =
        "{\"code\":\"INVALID_DEFINITION\",\"violations\":["
            + "{\"code\":\"X_BAD\",\"pointer\":\"/secret\",\"message\":\"quoted text\"},"
            + "{\"code\":\"bad code\"},{\"code\":3},{\"pointer\":\"\"},"
            + "{\"code\":\"X_BAD\"},{\"code\":\"SCHEMA_VIOLATION\"}]}";
    assertThat(answer(json, body).violationCodes()).containsExactly("X_BAD", "SCHEMA_VIOLATION");
    assertThat(answer(json, "{\"code\":\"X\"}").violationCodes()).isEmpty();
    assertThat(answer(json, "{\"violations\":{}}").violationCodes()).isEmpty();
    assertThat(new OfcClient.Answer(422, null, null, null, null).violationCodes()).isEmpty();
    StringBuilder many = new StringBuilder("{\"violations\":[");
    for (int i = 0; i < 50; i++) {
      many.append(i == 0 ? "" : ",").append("{\"code\":\"C_").append(i).append("\"}");
    }
    assertThat(answer(json, many.append("]}").toString()).violationCodes())
        .hasSize(OfcClient.Answer.MAX_VIOLATION_CODES);
  }

  @Test
  void redirectsAreNotFollowed() throws Exception {
    AtomicInteger elsewhere = new AtomicInteger();
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/v1/publisher",
        exchange -> {
          exchange.getResponseHeaders().set("Location", "/elsewhere");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.createContext(
        "/elsewhere",
        exchange -> {
          elsewhere.incrementAndGet();
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();
    try (OfcClient client =
        new OfcClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
            List.of(),
            Clock.systemUTC())) {
      OfcClient.Answer answer = client.publisher("t", Duration.ofSeconds(5));
      assertThat(answer.status()).isEqualTo(302);
      assertThat(answer.ok()).isFalse();
      assertThat(elsewhere.get()).isZero();
    } finally {
      server.stop(0);
    }
  }

  private static OfcClient.Answer answer(JsonMapper json, String body) {
    return new OfcClient.Answer(422, null, json.readTree(body), null, null);
  }
}
