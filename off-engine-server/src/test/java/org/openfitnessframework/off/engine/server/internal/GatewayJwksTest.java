package org.openfitnessframework.off.engine.server.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.security.spec.ECPoint;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway") // copies are asserted to be present
class GatewayJwksTest {

  private static final URI URL = URI.create("https://gw.example/jwks?secret=1");
  private static ECKey ec;
  private static RSAKey rsa;

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-06T10:00:00Z"));
  private final AtomicInteger fetches = new AtomicInteger();
  private volatile @Nullable String document;

  @BeforeAll
  static void keys() throws Exception {
    ec = new ECKeyGenerator(Curve.P_256).keyID("ec").generate();
    rsa = new RSAKeyGenerator(2048).keyID("rsa").generate();
  }

  private GatewayJwks jwks() {
    return new GatewayJwks(
        URL,
        clock,
        url -> {
          fetches.incrementAndGet();
          String d = document;
          if (d == null) {
            throw new IOException("unreachable");
          }
          return d.getBytes(UTF_8);
        });
  }

  private static String set(String... keys) {
    return "{\"keys\":[" + String.join(",", keys) + "]}";
  }

  @Test
  void theHealthCheckRefreshesAStaleCopyButNotMoreOftenThanTheRetryInterval() {
    document = set(ec.toPublicJWK().toJSONString());
    GatewayJwks jwks = jwks();
    assertThat(jwks.checkHealth()).as("first fetch made for the check").isTrue();
    assertThat(fetches.get()).isEqualTo(1);

    clock.advance(Duration.ofMinutes(4));
    assertThat(jwks.checkHealth()).as("fresh copy, no fetch").isTrue();
    assertThat(fetches.get()).isEqualTo(1);

    clock.advance(Duration.ofMinutes(2));
    document = null;
    assertThat(jwks.checkHealth()).as("stale copy, refresh fails").isFalse();
    assertThat(fetches.get()).isEqualTo(2);
    assertThat(jwks.keys().keys()).as("the cached copy keeps working").hasSize(1);
    assertThat(jwks.checkHealth()).isFalse();
    assertThat(fetches.get()).as("no refresh within the retry interval").isEqualTo(2);

    clock.advance(Duration.ofSeconds(11));
    document = set(ec.toPublicJWK().toJSONString());
    assertThat(jwks.checkHealth()).as("refresh after the retry interval").isTrue();
    assertThat(fetches.get()).isEqualTo(3);
  }

  @Test
  void isCachedForFiveMinutesAndKeptWhileTheGatewayIsUnreachable() {
    document = set(ec.toPublicJWK().toJSONString());
    GatewayJwks jwks = jwks();
    assertThat(jwks.fetchedAt()).isNull();
    assertThat(jwks.keys().keys()).hasSize(1);
    assertThat(jwks.keys()).isNotNull();
    assertThat(fetches.get()).isEqualTo(1);

    clock.advance(Duration.ofMinutes(4));
    jwks.keys();
    assertThat(fetches.get()).isEqualTo(1);

    clock.advance(Duration.ofMinutes(1));
    document = null;
    assertThat(jwks.keys().keys()).hasSize(1);
    assertThat(fetches.get()).isEqualTo(2);
    jwks.keys();
    assertThat(fetches.get()).as("no retry within 10 s").isEqualTo(2);

    clock.advance(Duration.ofSeconds(10));
    document = set(ec.toPublicJWK().toJSONString(), rsa.toPublicJWK().toJSONString());
    assertThat(jwks.keys().keys()).hasSize(2);
    assertThat(jwks.fetchedAt()).isEqualTo(clock.instant());
  }

  @Test
  void withoutACopyFetchesAreRetriedAtMostEveryTenSeconds() {
    GatewayJwks jwks = jwks();
    assertThat(jwks.keys()).isNull();
    assertThat(jwks.keys()).isNull();
    assertThat(fetches.get()).isEqualTo(1);
    clock.advance(Duration.ofSeconds(10));
    document = set();
    assertThat(jwks.keys()).isNotNull();
    assertThat(jwks.keys().keys()).isEmpty();
  }

  @Test
  void unknownKidRefreshesAreRateLimited() {
    document = set();
    GatewayJwks jwks = jwks();
    assertThat(jwks.refreshForUnknownKid()).isTrue();
    assertThat(jwks.refreshForUnknownKid()).isFalse();
    clock.advance(Duration.ofSeconds(30));
    assertThat(jwks.refreshForUnknownKid()).isTrue();
    assertThat(fetches.get()).isEqualTo(2);
  }

  @Test
  void keepsOnlyAcceptedSignatureKeys() throws Exception {
    RSAKey small = new RSAKeyGenerator(1024, true).generate();
    ECKey p384 = new ECKeyGenerator(Curve.P_384).generate();
    ECKey encryption = new ECKeyGenerator(Curve.P_256).keyUse(KeyUse.ENCRYPTION).generate();
    List<GatewayJwks.Key> keys =
        GatewayJwks.parse(
            set(
                    ec.toPublicJWK().toJSONString(),
                    rsa.toPublicJWK().toJSONString(),
                    small.toPublicJWK().toJSONString(),
                    p384.toPublicJWK().toJSONString(),
                    encryption.toPublicJWK().toJSONString(),
                    "{\"kty\":\"EC\",\"crv\":\"P-256\",\"alg\":\"ES384\",\"x\":\"a\",\"y\":\"b\"}",
                    "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"AAAA\",\"y\":\"AAAA\"}",
                    "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
                        + "A".repeat(43)
                        + "\",\"y\":\""
                        + "A".repeat(43)
                        + "\"}",
                    "{\"kty\":\"RSA\",\"n\":\"a+b\",\"e\":\"AQAB\"}",
                    "{\"kty\":\"RSA\"}",
                    "{\"kty\":\"oct\",\"k\":\"abc\"}",
                    "7")
                .getBytes(UTF_8));
    assertThat(keys).extracting(GatewayJwks.Key::algorithm).containsExactly("ES256", "RS256");
    GatewayJwks.Snapshot snapshot = new GatewayJwks.Snapshot(keys, Instant.EPOCH);
    assertThat(snapshot.candidates("ec", "ES256")).hasSize(1);
    assertThat(snapshot.candidates("ec", "RS256")).isEmpty();
    assertThat(snapshot.candidates(null, "RS256")).hasSize(1);
  }

  @Test
  void refusesDocumentsThatAreNoJwks() {
    for (String bad : List.of("[]", "{\"keys\":{}}", "{", "{\"keys\":[],\"keys\":[]}")) {
      assertThatThrownBy(() -> GatewayJwks.parse(bad.getBytes(UTF_8)))
          .isInstanceOf(IOException.class);
    }
  }

  @Test
  void limitsTheSizeAndNeverDescribesTheQuery() throws IOException {
    byte[] big = new byte[GatewayJwks.MAX_BYTES + 1];
    assertThatThrownBy(() -> GatewayJwks.readLimited(new ByteArrayInputStream(big)))
        .isInstanceOf(IOException.class);
    assertThat(GatewayJwks.readLimited(new ByteArrayInputStream(new byte[10]))).hasSize(10);
    assertThat(GatewayJwks.describe(URL)).isEqualTo("https://gw.example/jwks");
    assertThat(GatewayJwks.describe(URI.create("http://127.0.0.1:8080/k")))
        .isEqualTo("http://127.0.0.1:8080/k");
  }

  @Test
  void checksThatPointsAreOnTheCurve() throws Exception {
    java.security.spec.ECParameterSpec spec = ec.toECPublicKey().getParams();
    assertThat(GatewayJwks.onCurve(ec.toECPublicKey().getW(), spec.getCurve())).isTrue();
    BigInteger p = ((java.security.spec.ECFieldFp) spec.getCurve().getField()).getP();
    assertThat(GatewayJwks.onCurve(new ECPoint(p, BigInteger.ONE), spec.getCurve())).isFalse();
    assertThat(GatewayJwks.base64url(null)).isNull();
    assertThat(GatewayJwks.base64url("a=")).isNull();
    assertThat(GatewayJwks.base64url("a")).isNull();
  }

  @Test
  void theHttpFetcherReadsTheJwksAndRefusesOtherStatuses() throws Exception {
    com.sun.net.httpserver.HttpServer server =
        com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
    byte[] body = set(ec.toPublicJWK().toJSONString()).getBytes(UTF_8);
    server.createContext(
        "/jwks",
        exchange -> {
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.createContext(
        "/gone",
        exchange -> {
          exchange.sendResponseHeaders(404, -1);
          exchange.close();
        });
    server.start();
    try {
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      GatewayJwks ok = GatewayJwks.http(URI.create(base + "/jwks"), List.of(), clock);
      ok.refreshInBackground();
      long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (ok.fetchedAt() == null && System.nanoTime() < end) {
        Thread.sleep(10);
      }
      assertThat(ok.fetchedAt()).isNotNull();
      assertThat(GatewayJwks.http(URI.create(base + "/gone"), List.of(), clock).refresh())
          .isFalse();
    } finally {
      server.stop(0);
    }
  }

  @Test
  void theHttpFetcherFailsForAnUnreachableGateway() {
    GatewayJwks jwks = GatewayJwks.http(URI.create("http://127.0.0.1:1/jwks"), List.of(), clock);
    assertThat(jwks.refresh()).isFalse();
    assertThat(jwks.keys()).isNull();
  }
}
