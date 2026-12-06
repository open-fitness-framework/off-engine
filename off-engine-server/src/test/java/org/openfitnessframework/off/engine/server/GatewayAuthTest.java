package org.openfitnessframework.off.engine.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.server.internal.GatewayJwks;
import tools.jackson.databind.JsonNode;

/** The service behind a gateway: tokens, roles, ownership and the JWKS cache (AC-1 to AC-5). */
// Nimbus's claims take java.util.Date; tokens are split exactly at their two dots
@SuppressWarnings({"JavaUtilDate", "StringSplitter", "UnnecessaryLambda"})
class GatewayAuthTest {

  static final String ISSUER = "https://gateway.test.example";
  static final String AUDIENCE = "https://ofe.test.example";
  static final URI PUBLIC = URI.create("https://ofe.test.example/api/");

  private static ECKey ec;
  private static RSAKey rsa;
  private static ECKey stranger;

  @TempDir Path root;
  private ServerFixture fixture;
  private volatile @Nullable String jwks;
  private final AtomicInteger fetches = new AtomicInteger();

  @BeforeAll
  static void keys() throws Exception {
    ec = new ECKeyGenerator(Curve.P_256).keyID("ec-1").generate();
    rsa = new RSAKeyGenerator(2048).keyID("rsa-1").generate();
    stranger = new ECKeyGenerator(Curve.P_256).keyID("ec-1").generate();
  }

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    jwks = new JWKSet(List.of(ec.toPublicJWK(), rsa.toPublicJWK())).toString();
  }

  @AfterEach
  void tearDown() throws IOException {
    fixture.close();
  }

  private static ServiceSettings settings() {
    return new ServiceSettings(
        "127.0.0.1",
        new ServiceSettings.Gateway(
            ISSUER,
            AUDIENCE,
            URI.create("https://gateway.test.example/jwks"),
            "roles",
            "ofe:submit"),
        PUBLIC,
        ServiceSettings.RUNNER_LOCAL,
        100,
        2,
        10,
        Duration.ofHours(24),
        Duration.ofSeconds(5),
        ServiceSettings.DEFAULT_RUNNER_WAIT);
  }

  private GatewayJwks gatewayJwks() {
    return new GatewayJwks(
        URI.create("https://gateway.test.example/jwks"),
        Clock.systemUTC(),
        url -> {
          fetches.incrementAndGet();
          String current = jwks;
          if (current == null) {
            throw new IOException("unreachable");
          }
          return current.getBytes(UTF_8);
        });
  }

  private void start() {
    fixture.start(settings(), new ServicePaths(null, null), gatewayJwks(), UUID::randomUUID);
  }

  // ------------------------------------------------------------------------------ tokens

  static String token(JWK key, JWSAlgorithm alg, Consumer<JWTClaimsSet.Builder> claims)
      throws Exception {
    Instant now = Instant.now();
    JWTClaimsSet.Builder builder =
        new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .audience(AUDIENCE)
            .subject("github|1")
            .issueTime(Date.from(now))
            .notBeforeTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .claim("roles", List.of("ofe:submit"))
            .claim("email", "someone@example.org");
    claims.accept(builder);
    JWSSigner signer = key instanceof ECKey e ? new ECDSASigner(e) : new RSASSASigner((RSAKey) key);
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(alg).keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(),
            builder.build());
    jwt.sign(signer);
    return jwt.serialize();
  }

  static String es256(Consumer<JWTClaimsSet.Builder> claims) throws Exception {
    return token(ec, JWSAlgorithm.ES256, claims);
  }

  private static String[] bearer(String token) {
    return new String[] {"Authorization", "Bearer " + token};
  }

  private static Consumer<JWTClaimsSet.Builder> none() {
    return b -> {};
  }

  // ------------------------------------------------------------------------------ AC-1, AC-3

  @Test
  void es256AndRs256TokensWorkForEveryJobEndpoint() throws Exception {
    start();
    for (String token :
        List.of(es256(none()), token(rsa, JWSAlgorithm.RS256, b -> b.subject("github|2")))) {
      HttpResponse<String> submitted = fixture.post(fixture.order(), bearer(token));
      assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
      String id = ServerFixture.json(submitted).path("id").asString();
      assertThat(submitted.headers().firstValue("Location")).hasValue(PUBLIC + "v1/jobs/" + id);
      JsonNode done = fixture.await(id, "succeeded", bearer(token));
      assertThat(done.path("links").path("self").asString()).isEqualTo(PUBLIC + "v1/jobs/" + id);
      assertThat(fixture.get("/v1/jobs/" + id + "/report", bearer(token)).statusCode())
          .isEqualTo(200);
      assertThat(ServerFixture.json(fixture.get("/v1/jobs", bearer(token))).path("jobs"))
          .hasSize(1);
    }
  }

  @Test
  void everyInvalidTokenAnswersTheSame401() throws Exception {
    start();
    long now = Instant.now().getEpochSecond();
    List<@Nullable String> tokens = new ArrayList<>();
    tokens.add(null);
    tokens.add("not-a-token");
    tokens.add("a.b");
    tokens.add(es256(b -> b.expirationTime(new Date((now - 120) * 1000))));
    tokens.add(es256(b -> b.notBeforeTime(new Date((now + 120) * 1000))));
    tokens.add(es256(b -> b.expirationTime(null)));
    tokens.add(es256(b -> b.issuer("https://other.example")));
    tokens.add(es256(b -> b.issuer(null)));
    tokens.add(es256(b -> b.audience("https://other.example")));
    tokens.add(es256(b -> b.audience((String) null)));
    tokens.add(es256(b -> b.subject("")));
    tokens.add(es256(b -> b.subject(null)));
    tokens.add(token(stranger, JWSAlgorithm.ES256, none()));
    tokens.add(hs256());
    tokens.add(unsigned());
    tokens.add(tampered(es256(none())));
    tokens.add(withHeader("{\"alg\":\"ES256\",\"kid\":\"ec-1\",\"jku\":\"https://evil\"}"));
    tokens.add(withHeader("{\"alg\":\"ES256\",\"kid\":7}"));
    tokens.add(withHeader("{\"alg\":\"ES256\",\"kid\":\"ec-1\",\"crit\":[\"x\"]}"));
    tokens.add(token(rsa, JWSAlgorithm.RS256, none()).replace(".", ".=") + "");
    String expected = null;
    for (String token : tokens) {
      for (HttpResponse<String> response :
          List.of(
              token == null ? fixture.get("/v1/jobs") : fixture.get("/v1/jobs", bearer(token)),
              token == null
                  ? fixture.post(fixture.order())
                  : fixture.post(fixture.order(), bearer(token)))) {
        assertThat(response.statusCode()).as(String.valueOf(token)).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        if (expected == null) {
          expected = response.body();
        }
        assertThat(response.body()).isEqualTo(expected);
      }
    }
    assertThat(
            ServerFixture.json(fixture.get("/v1/jobs", "Authorization", "Basic abc"))
                .path("code")
                .asString())
        .isEqualTo("UNAUTHORIZED");
  }

  @Test
  void timesWithinTheToleranceAreAcceptedAndAudienceListsWork() throws Exception {
    start();
    long now = Instant.now().getEpochSecond();
    for (String token :
        List.of(
            es256(b -> b.expirationTime(new Date((now - 30) * 1000))),
            es256(b -> b.notBeforeTime(new Date((now + 30) * 1000))),
            es256(b -> b.notBeforeTime(null)),
            es256(b -> b.audience(List.of("https://other.example", AUDIENCE))))) {
      assertThat(fixture.get("/v1/jobs", bearer(token)).statusCode()).isEqualTo(200);
    }
    assertThat(fixture.get("/v1/jobs", "authorization", "bearer " + es256(none())).statusCode())
        .isEqualTo(200);
  }

  @Test
  void submittingNeedsTheRoleReadingDoesNot() throws Exception {
    start();
    String reader = es256(b -> b.claim("roles", List.of("ofe:read")));
    HttpResponse<String> forbidden = fixture.post(fixture.order(), bearer(reader));
    assertThat(forbidden.statusCode()).isEqualTo(403);
    assertThat(ServerFixture.json(forbidden).path("code").asString()).isEqualTo("FORBIDDEN");
    assertThat(
            fixture.post(fixture.order(), bearer(es256(b -> b.claim("roles", null)))).statusCode())
        .isEqualTo(403);
    assertThat(fixture.post(fixture.order(), bearer(es256(b -> b.claim("roles", 5)))).statusCode())
        .isEqualTo(403);
    assertThat(fixture.get("/v1/jobs", bearer(reader)).statusCode()).isEqualTo(200);
    String scoped = es256(b -> b.claim("roles", "ofe:read ofe:submit"));
    assertThat(fixture.post(fixture.order(), bearer(scoped)).statusCode()).isEqualTo(202);
  }

  // --------------------------------------------------------------------- PROJ-15 AC-4, AC-7

  @Test
  void rejectionsLogTheReasonAndClientAddressNeverTheToken() throws Exception {
    List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
    org.openfitnessframework.off.engine.events.EventListener listener =
        (event, fields) -> lines.add(event.eventName() + " " + fields);
    start();
    org.openfitnessframework.off.engine.events.OfeEvent.addListener(listener);
    String expired =
        es256(b -> b.expirationTime(new Date((Instant.now().getEpochSecond() - 120) * 1000)));
    String reader = es256(b -> b.claim("roles", List.of("ofe:read")));
    String writer = es256(none());
    try {
      fixture.get(
          "/v1/jobs", "Authorization", "Bearer " + expired, "X-Forwarded-For", "203.0.113.7");
      fixture.get("/v1/jobs", "X-Forwarded-For", "evil-host");
      fixture.post(fixture.order(), "Authorization", "Bearer " + reader);
      fixture.get("/v1/jobs", "Authorization", "Bearer " + tampered(writer));
      String id =
          ServerFixture.json(fixture.post(fixture.order(), bearer(writer))).path("id").asString();
      fixture.await(id, "succeeded", bearer(writer));
    } finally {
      org.openfitnessframework.off.engine.events.OfeEvent.removeListener(listener);
    }
    assertThat(lines)
        .contains(
            "auth.rejected {reason=EXPIRED, forwardedFor=203.0.113.7}",
            "auth.rejected {reason=NO_TOKEN, forwardedFor=invalid}",
            "auth.rejected {reason=ROLE_MISSING}",
            "auth.rejected {reason=SIGNATURE}");
    assertThat(lines)
        .filteredOn(l -> l.startsWith("job.accepted ") || l.startsWith("job.finished "))
        .hasSize(2)
        .allSatisfy(l -> assertThat(l).contains("client=github|1"));
    for (String token : List.of(expired, reader, writer)) {
      for (String part : token.split("\\.")) {
        assertThat(lines).noneSatisfy(l -> assertThat(l).contains(part));
      }
    }
    assertThat(lines)
        .noneSatisfy(l -> assertThat(l).contains("someone@example.org"))
        .noneSatisfy(l -> assertThat(l).contains("ofe:read"));
  }

  // ------------------------------------------------------------------------------ AC-4

  @Test
  void anotherSubjectSeesNothingOfAJob() throws Exception {
    start();
    String owner = es256(none());
    String other = es256(b -> b.subject("github|99"));
    String prefix = es256(b -> b.subject("github|"));
    String id =
        ServerFixture.json(fixture.post(fixture.order(), bearer(owner))).path("id").asString();
    fixture.await(id, "succeeded", bearer(owner));

    for (String token : List.of(other, prefix)) {
      for (HttpResponse<String> response :
          List.of(
              fixture.get("/v1/jobs/" + id, bearer(token)),
              fixture.get("/v1/jobs/" + id + "/report", bearer(token)),
              fixture.delete("/v1/jobs/" + id, bearer(token)))) {
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body())
            .isEqualTo(fixture.get("/v1/jobs/" + UUID.randomUUID(), bearer(token)).body());
      }
      assertThat(ServerFixture.json(fixture.get("/v1/jobs", bearer(token))).path("jobs")).isEmpty();
    }
  }

  // ------------------------------------------------------------------------------ AC-2, EC-6

  @Test
  void withoutAnyJwksTheJobApiAnswers503AndPublicEndpointsWork() throws Exception {
    jwks = null;
    start();
    for (HttpResponse<String> response :
        List.of(
            fixture.post(fixture.order()),
            fixture.get("/v1/jobs", bearer(es256(none()))),
            fixture.get("/v1/jobs/" + UUID.randomUUID()))) {
      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(ServerFixture.json(response).path("code").asString())
          .isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
      assertThat(response.headers().firstValue("Retry-After")).isPresent();
    }
    for (String path : List.of("/livez", "/readyz", "/openapi.json", "/.well-known/jwks.json")) {
      assertThat(fixture.get(path).statusCode()).as(path).isEqualTo(200);
    }
  }

  @Test
  void anUnknownKidRefreshesTheJwksOnce() throws Exception {
    start();
    assertThat(fixture.get("/v1/jobs", bearer(es256(none()))).statusCode()).isEqualTo(200);
    int before = fetches.get();
    ECKey rotated = new ECKeyGenerator(Curve.P_256).keyID("ec-2").generate();
    jwks = new JWKSet(List.of(ec.toPublicJWK(), rotated.toPublicJWK())).toString();

    assertThat(
            fixture
                .get("/v1/jobs", bearer(token(rotated, JWSAlgorithm.ES256, none())))
                .statusCode())
        .isEqualTo(200);
    assertThat(fetches.get()).isEqualTo(before + 1);

    ECKey unknown = new ECKeyGenerator(Curve.P_256).keyID("ec-3").generate();
    assertThat(
            fixture
                .get("/v1/jobs", bearer(token(unknown, JWSAlgorithm.ES256, none())))
                .statusCode())
        .isEqualTo(401);
    assertThat(
            fixture
                .get("/v1/jobs", bearer(token(unknown, JWSAlgorithm.ES256, none())))
                .statusCode())
        .isEqualTo(401);
    assertThat(fetches.get()).isEqualTo(before + 1);
  }

  // ------------------------------------------------------------------------------ helpers

  private static String hs256() throws Exception {
    byte[] secret = new byte[32];
    new SecureRandom().nextBytes(secret);
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("ec-1").build(),
            new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject("x")
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .build());
    jwt.sign(new MACSigner(secret));
    return jwt.serialize();
  }

  private static String unsigned() throws Exception {
    String[] parts = es256(none()).split("\\.");
    return b64("{\"alg\":\"none\"}") + "." + parts[1] + ".";
  }

  private static String tampered(String token) {
    String[] parts = token.split("\\.");
    String payload = new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8);
    return parts[0] + "." + b64(payload.replace("github|1", "github|2")) + "." + parts[2];
  }

  private static String withHeader(String header) throws Exception {
    String[] parts = es256(none()).split("\\.");
    return b64(header) + "." + parts[1] + "." + parts[2];
  }

  private static String b64(String text) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(UTF_8));
  }
}
