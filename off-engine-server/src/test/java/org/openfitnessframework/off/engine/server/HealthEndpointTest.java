package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.server.internal.GatewayJwks;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** {@code /livez}, {@code /readyz} and {@code /health} of the service (PROJ-3). */
class HealthEndpointTest {

  private static final String TOKEN = "test-health-token";
  private static final String AUTH = "Bearer " + TOKEN;

  @TempDir Path root;
  private ServerFixture fixture;
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

  @BeforeEach
  void setUp() throws IOException {
    fixture = new ServerFixture(root);
    logs.start();
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
  }

  @AfterEach
  void tearDown() throws IOException {
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
    fixture.close();
  }

  private void start(HealthSetup.SigningKeyProbe probe) {
    fixture.health = new HealthSetup(TOKEN, "1.2.3", "abc123", probe);
    fixture.start(ServiceSettings.localDefaults());
  }

  private void start() {
    String kid = fixture.kid();
    start(() -> kid);
  }

  private String logText() {
    StringBuilder text = new StringBuilder();
    logs.list.forEach(e ->
        text.append(e.getFormattedMessage()).append(' ').append(e.getKeyValuePairs()).append('\n'));
    return text.toString();
  }

  @Test
  void withoutOrWithAWrongTokenHealthAnswers401WithoutDetails() {
    start();
    for (String[] headers :
        new String[][] {
          {},
          {"Authorization", "Bearer wrong"},
          {"Authorization", "Basic " + TOKEN},
          {"Authorization", TOKEN}
        }) {
      HttpResponse<String> response = fixture.get("/health", headers);
      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(response.body())
          .doesNotContain("signing-key")
          .doesNotContain("storage")
          .doesNotContain("abc123")
          .doesNotContain(TOKEN);
      assertThat(ServerFixture.json(response).path("code").asString()).isEqualTo("UNAUTHORIZED");
    }
  }

  @Test
  void withTheTokenHealthReportsEveryConfiguredComponent() {
    start();
    HttpResponse<String> response = fixture.get("/health", "Authorization", AUTH);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    JsonNode health = ServerFixture.json(response);
    assertThat(health.path("status").asString()).isEqualTo("up");
    assertThat(health.path("version").asString()).isEqualTo("1.2.3");
    assertThat(health.path("commit").asString()).isEqualTo("abc123");
    assertThat(health.path("checksRunner").asString()).isEqualTo("local");
    // EC-1, EC-4: no runner with checks.runner=local, no gateway-jwks without a gateway
    assertThat(health.path("checks").propertyNames())
        .containsExactlyInAnyOrder("signing-key", "storage");
    for (String name : health.path("checks").propertyNames()) {
      JsonNode check = health.path("checks").path(name);
      assertThat(check.path("status").asString()).isEqualTo("up");
      assertThat(check.path("critical").asBoolean()).isTrue();
      assertThat(check.path("latencyMs").isIntegralNumber()).isTrue();
      assertThat(check.has("error")).isFalse();
    }
    String body = response.body();
    assertThat(body).doesNotContain(TOKEN).doesNotContain("\"d\"").doesNotContain(root.toString());
    assertThat(logText()).doesNotContain(TOKEN);
  }

  @Test
  void aSigningKeyWhoseKidIsNotPublishedIsCriticalAndMakesReadyz503() {
    start(() -> "https://ofe.test.example/issuer#other");
    HttpResponse<String> health = fixture.get("/health", "Authorization", AUTH);

    assertThat(health.statusCode()).isEqualTo(503);
    JsonNode json = ServerFixture.json(health);
    assertThat(json.path("status").asString()).isEqualTo("down");
    assertThat(json.path("checks").path("signing-key").path("status").asString()).isEqualTo("down");
    assertThat(json.path("checks").path("signing-key").path("error").asString())
        .isEqualTo("kid not in JWKS");
    assertThat(json.path("checks").path("signing-key").has("latencyMs")).isFalse();
    HttpResponse<String> readyz = fixture.get("/readyz");
    assertThat(readyz.statusCode()).isEqualTo(503);
    assertThat(readyz.body()).isEqualTo("{\"status\":\"unavailable\"}");
    assertThat(fixture.get("/livez").statusCode()).isEqualTo(200);
  }

  @Test
  void aKeyThatNoLongerLoadsIsDown() {
    start(() -> null);
    JsonNode json = ServerFixture.json(fixture.get("/health", "Authorization", AUTH));
    assertThat(json.path("checks").path("signing-key").path("error").asString())
        .isEqualTo("key not loadable");
  }

  @Test
  void aStorageDirectoryThatIsNotWritableIsDown() throws Exception {
    Path data = Files.createDirectory(root.resolve("data"));
    Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("r-xr-xr-x"));
    try {
      start();
      HttpResponse<String> response = fixture.get("/health", "Authorization", AUTH);
      assertThat(response.statusCode()).isEqualTo(503);
      JsonNode storage = ServerFixture.json(response).path("checks").path("storage");
      assertThat(storage.path("status").asString()).isEqualTo("down");
      assertThat(storage.path("error").asString()).isEqualTo("data directory not writable");
      assertThat(response.body()).doesNotContain(root.toString());
      assertThat(logText()).contains("health.down [component=\"storage\"");
    } finally {
      Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void withoutATokenHealthAlwaysAnswers401AndTheServiceRuns() {
    fixture.health = new HealthSetup(null, "1.2.3", "abc123", null);
    fixture.start(ServiceSettings.localDefaults());
    assertThat(fixture.get("/health").statusCode()).isEqualTo(401);
    assertThat(fixture.get("/health", "Authorization", "Bearer ").statusCode()).isEqualTo(401);
    assertThat(fixture.get("/health", "Authorization", "Bearer null").statusCode()).isEqualTo(401);
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
  }

  @Test
  void anUnreachableGatewayIsDegradedButNeverCritical() {
    AtomicInteger fetches = new AtomicInteger();
    GatewayJwks jwks =
        new GatewayJwks(
            URI.create("https://gateway.test.example/jwks"),
            Clock.systemUTC(),
            url -> {
              fetches.incrementAndGet();
              throw new IOException("unreachable");
            });
    String kid = fixture.kid();
    fixture.health = new HealthSetup(TOKEN, "1.2.3", "abc123", () -> kid);
    ServiceSettings settings =
        new ServiceSettings(
            "127.0.0.1",
            new ServiceSettings.Gateway(
                "https://gateway.test.example",
                "https://ofe.test.example/",
                URI.create("https://gateway.test.example/jwks"),
                "roles",
                "ofe:submit"),
            URI.create("https://ofe.test.example/"),
            ServiceSettings.RUNNER_LOCAL,
            10,
            2,
            10,
            Duration.ofHours(1),
            Duration.ZERO,
            Duration.ofMinutes(5));
    fixture.start(settings, new ServicePaths(null, null), jwks, UUID::randomUUID);

    HttpResponse<String> response = fixture.get("/health", "Authorization", AUTH);
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode json = ServerFixture.json(response);
    assertThat(json.path("status").asString()).isEqualTo("degraded");
    JsonNode gateway = json.path("checks").path("gateway-jwks");
    assertThat(gateway.path("status").asString()).isEqualTo("down");
    assertThat(gateway.path("critical").asBoolean()).isFalse();
    assertThat(gateway.path("error").asString()).isEqualTo("refresh failed");
    assertThat(fixture.get("/readyz").statusCode()).isEqualTo(200);
  }

  @Test
  void manyConcurrentRequestsCheckTheSigningKeyOnce() throws Exception {
    String kid = fixture.kid();
    AtomicInteger loads = new AtomicInteger();
    start(() -> {
      loads.incrementAndGet();
      return kid;
    });
    Thread[] threads = new Thread[20];
    for (int i = 0; i < threads.length; i++) {
      threads[i] =
          Thread.ofVirtual()
              .start(() -> fixture.get("/health", "Authorization", AUTH).statusCode());
    }
    for (Thread thread : threads) {
      thread.join();
    }
    assertThat(loads.get()).isBetween(1, 2);
  }
}
