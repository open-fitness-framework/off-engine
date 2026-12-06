package org.openfitnessframework.off.engine.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-3 AC-11, AC-12 with the built image: a second Compose project from {@code
 * deploy/compose.test.yml} itself (another host port), started with {@code --wait}, so the
 * healthchecks of both services ({@code ofe runner --probe} and {@code /livez}) must pass. Then the
 * runner container is stopped: {@code /readyz} must answer 503 and {@code /health} {@code down}
 * with the runner down, while {@code /livez} stays 200; after the runner is started again the OFE
 * is ready again.
 *
 * <p>Runs in the pipeline's test environment, which provides the image ({@code IMAGE}) and Docker;
 * skipped where either is missing. Its own project leaves the pipeline's test environment alone.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HealthContainerE2EIT {

  private static final String PROJECT = "ofe-health-e2e";
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private Path compose;
  private Path log;
  private int port;
  private boolean started;

  @BeforeAll
  void startTheContainers() throws Exception {
    String image = System.getenv("IMAGE");
    Assumptions.assumeTrue(image != null && !image.isBlank(), "IMAGE is not set");
    Assumptions.assumeTrue(dockerAvailable(), "docker is not available");
    compose = Path.of("..", "deploy", "compose.test.yml").toAbsolutePath().normalize();
    assertThat(compose).exists();
    Files.createDirectories(Path.of("target"));
    log = Files.createTempFile(Path.of("target").toAbsolutePath(), "health-e2e-", ".log");
    port = freePort();
    started = true;
    Process up = compose("up", "-d", "--wait", "--wait-timeout", "240");
    assertThat(up.waitFor(300, TimeUnit.SECONDS)).isTrue();
    assertThat(up.exitValue()).as(logs()).isZero();
    awaitStatus("/readyz", 200, Duration.ofMinutes(2));
  }

  @AfterAll
  void stopTheContainers() throws Exception {
    if (started) {
      Process down = compose("down", "-v", "--remove-orphans");
      down.waitFor(120, TimeUnit.SECONDS);
    }
  }

  @Test
  void aStoppedRunnerMakesReadyz503AndHealthDown() throws Exception {
    JsonNode ready = json(health());
    assertThat(ready.path("checks").path("runner").path("status").asString()).isEqualTo("up");

    Process stop = compose("stop", "runner");
    assertThat(stop.waitFor(120, TimeUnit.SECONDS)).isTrue();
    assertThat(stop.exitValue()).as(logs()).isZero();

    awaitStatus("/readyz", 503, Duration.ofSeconds(30));
    HttpResponse<String> readyz = send("/readyz");
    assertThat(readyz.body()).isEqualTo("{\"status\":\"unavailable\"}");
    HttpResponse<String> health = health();
    assertThat(health.statusCode()).isEqualTo(503);
    JsonNode down = json(health);
    assertThat(down.path("status").asString()).isEqualTo("down");
    assertThat(down.path("checks").path("runner").path("status").asString()).isEqualTo("down");
    assertThat(down.path("checks").path("runner").path("error").asString()).isNotEmpty();
    assertThat(send("/livez").statusCode()).isEqualTo(200);
    assertThat(send("/health").statusCode()).isEqualTo(401);

    Process start = compose("start", "runner");
    assertThat(start.waitFor(120, TimeUnit.SECONDS)).isTrue();
    awaitStatus("/readyz", 200, Duration.ofMinutes(2));
  }

  private HttpResponse<String> health() {
    return send("/health", "Authorization", "Bearer " + HealthE2EIT.TEST_TOKEN);
  }

  private static JsonNode json(HttpResponse<String> response) {
    return E2EClient.JSON.readTree(response.body());
  }

  private void awaitStatus(String path, int status, Duration timeout) throws Exception {
    long end = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < end) {
      try {
        if (send(path).statusCode() == status) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(500);
    }
    throw new AssertionError(path + " did not answer " + status + logs());
  }

  private HttpResponse<String> send(String path, String... headers) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(30));
    for (int i = 0; i + 1 < headers.length; i += 2) {
      request.header(headers[i], headers[i + 1]);
    }
    try {
      return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private Process compose(String... args) throws IOException {
    List<String> command =
        new ArrayList<>(List.of("docker", "compose", "-p", PROJECT, "-f", compose.toString()));
    command.addAll(List.of(args));
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("IMAGE", Objects.requireNonNull(System.getenv("IMAGE")));
    builder.environment().put("OFE_PORT", Integer.toString(port));
    builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
    return builder.start();
  }

  private String logs() {
    try {
      Process logs = compose("logs", "--no-color", "--tail", "200");
      logs.waitFor(60, TimeUnit.SECONDS);
      return "\n" + Files.readString(log);
    } catch (Exception e) {
      return "\n(no logs: " + e + ")";
    }
  }

  private static boolean dockerAvailable() {
    try {
      Process version =
          new ProcessBuilder("docker", "compose", "version")
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      return version.waitFor(30, TimeUnit.SECONDS) && version.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }
}
