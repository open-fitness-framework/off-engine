package org.openfitnessframework.off.engine.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.RecordingListener;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.TestReports;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-28: the service behind a gateway whose certificate comes from an internal CA, configured
 * through the settings and started with the real JWKS client.
 */
class GatewayCaServiceTest {

  private static final String HEALTH_TOKEN = "health-token-for-tests";

  private static final String FETCHED = "gateway_jwks.fetched";
  private static final String FAILED = "gateway_jwks.fetch_failed";

  private static ECKey key;

  /** The gateway's CA, trusted by neither the downloads nor the OFC client. */
  private static TestTls gatewayTls;

  @TempDir Path root;
  private ServerFixture fixture;
  private @Nullable TestHttpsServer gateway;
  private final RecordingListener events = new RecordingListener();

  @BeforeAll
  static void material(@TempDir Path dir) throws Exception {
    key = new ECKeyGenerator(Curve.P_256).keyID("gw-1").generate();
    gatewayTls = TestTls.create(dir, "localhost");
  }

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    OfeEvent.addListener(events);
    String kid = fixture.kid();
    fixture.health = new HealthSetup(HEALTH_TOKEN, "1.2.3", "abc123", () -> kid);
  }

  @AfterEach
  void tearDown() throws IOException {
    OfeEvent.removeListener(events);
    fixture.close();
    if (gateway != null) {
      gateway.close();
    }
  }

  /** Starts the service and waits for the outcome of the fetch in the background. */
  private void start(TestTls server, @Nullable Path caFile, String outcome) throws Exception {
    TestHttpsServer started = new TestHttpsServer(server.trustedServer());
    gateway = started;
    started.ok("/jwks", new JWKSet(key.toPublicJWK()).toString().getBytes(UTF_8));
    Map<ConfigKey, String> options = new EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.CHECKS_RUNNER, "local");
    options.put(ConfigKey.BIND, "127.0.0.1");
    options.put(ConfigKey.PUBLIC_BASE_URL, GatewayAuthTest.PUBLIC.toString());
    options.put(ConfigKey.GATEWAY_ISSUER, GatewayAuthTest.ISSUER);
    options.put(ConfigKey.GATEWAY_AUDIENCE, GatewayAuthTest.AUDIENCE);
    options.put(ConfigKey.GATEWAY_JWKS_URL, started.url("/jwks"));
    if (caFile != null) {
      options.put(ConfigKey.GATEWAY_CA_FILE, caFile.toString());
    }
    fixture.startWithGatewayClient(
        ServiceSettings.from(ConfigLoader.load(Map.of(), null, options).value()).value());
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (events.count(FETCHED) + events.count(FAILED) == 0 && System.nanoTime() < end) {
      Thread.sleep(10);
    }
    assertThat(events.count(outcome)).isEqualTo(1);
  }

  private static String[] bearer() throws Exception {
    return new String[] {
      "Authorization", "Bearer " + GatewayAuthTest.token(key, JWSAlgorithm.ES256, b -> {})
    };
  }

  private String health(String component) {
    return ServerFixture.json(fixture.get("/health", "Authorization", "Bearer " + HEALTH_TOKEN))
        .path("checks")
        .path(component)
        .path("status")
        .asString();
  }

  private void assertGatewayUnavailable() throws Exception {
    HttpResponse<String> response = fixture.post(fixture.order(), bearer());
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(ServerFixture.json(response).path("code").asString())
        .isEqualTo("GATEWAY_JWKS_UNAVAILABLE");
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
    assertThat(health("gateway-jwks")).isEqualTo("down");
  }

  @Test
  void acceptsJobsBehindAGatewayWithACaFromTheFile() throws Exception {
    // AC-3, EC-3: the file is not read again after the start
    Path ca = Files.copy(gatewayTls.caPem(), root.resolve("gateway-ca.pem"));
    start(gatewayTls, ca, FETCHED);
    Files.writeString(ca, "replaced");
    HttpResponse<String> submitted = fixture.post(fixture.order(), bearer());
    assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
    fixture.await(ServerFixture.json(submitted).path("id").asString(), "succeeded", bearer());
    assertThat(health("gateway-jwks")).isEqualTo("up");
  }

  @Test
  void withoutTheFileTheJobApiIsUnavailable() throws Exception {
    // AC-4
    start(gatewayTls, null, FAILED);
    assertGatewayUnavailable();
  }

  @Test
  void aCaForTheGatewayIsNotTrustedForDownloads() throws Exception {
    // AC-7
    start(gatewayTls, gatewayTls.caPem(), FETCHED);
    try (TestHttpsServer data = new TestHttpsServer(gatewayTls.trustedServer())) {
      data.ok("/data/buildings.csv", ServerFixture.BUILDINGS);
      HttpResponse<String> submitted =
          fixture.post(fixture.order(data.url("/data/buildings.csv")), bearer());
      assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(202);
      JsonNode job =
          fixture.await(ServerFixture.json(submitted).path("id").asString(), "failed", bearer());
      assertThat(job.toString()).contains("DOWNLOAD");
      assertThat(data.requests()).isEmpty();
    }
  }

  @Test
  void aCaForDownloadsAndTheOfcIsNotTrustedForTheGateway() throws Exception {
    // AC-4 (another CA only), AC-7: the fixture's downloads trust the test CA, and so does the OFC
    try (StandInOfc ofc = new StandInOfc()) {
      publish(ofc, List.of(TestTls.get().ca()));
      start(TestTls.get(), gatewayTls.caPem(), FAILED);
      assertGatewayUnavailable();
      assertThat(health("ofc")).isEqualTo("up");
    }
  }

  @Test
  void aCaForTheGatewayIsNotTrustedForTheOfc() throws Exception {
    // AC-7
    try (StandInOfc ofc = new StandInOfc()) {
      publish(ofc, List.of());
      start(TestTls.get(), TestTls.get().caPem(), FETCHED);
      assertThat(fixture.get("/v1/jobs", bearer()).statusCode()).isEqualTo(200);
      assertThat(health("gateway-jwks")).isEqualTo("up");
      assertThat(health("ofc")).isEqualTo("down");
      assertThat(ofc.requests()).isEmpty();
    }
  }

  private void publish(StandInOfc ofc, List<X509Certificate> ca) throws IOException {
    ofc.token("ofc-token-for-tests", true);
    Path token = TestReports.tokenFile(root.resolve("ofc-token"), "ofc-token-for-tests");
    fixture.publish =
        new PublishSettings(URI.create(ofc.baseUrl()), token, ca, Duration.ofMinutes(1), 1);
  }
}
