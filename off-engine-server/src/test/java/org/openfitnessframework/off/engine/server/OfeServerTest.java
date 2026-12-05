package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OfeServerTest {

  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @TempDir Path root;

  private ServerConfig config(Path data, Path jobs) {
    return new ServerConfig("127.0.0.1", 0, data, jobs);
  }

  @Test
  void livezAndReadyzAnswer200WithWritableDirectories() throws Exception {
    Path data = root.resolve("data");
    Path jobs = root.resolve("jobs");
    try (OfeServer server = OfeServer.start(config(data, jobs))) {
      HttpResponse<String> livez = get(server, "/livez");
      HttpResponse<String> readyz = get(server, "/readyz");

      assertThat(livez.statusCode()).isEqualTo(200);
      assertThat(livez.body()).isEqualTo("{\"status\":\"ok\"}");
      assertThat(livez.headers().firstValue("Content-Type"))
          .hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
      assertThat(readyz.statusCode()).isEqualTo(200);
      assertThat(data).isDirectory();
      assertThat(jobs).isDirectory();
      assertThat(data).isEmptyDirectory();
    }
  }

  @Test
  void readyzAnswers503WhenTheDataDirectoryIsNotWritable() throws Exception {
    Path data = Files.createDirectory(root.resolve("data"));
    Path jobs = root.resolve("jobs");
    Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("r-xr-xr-x"));
    try (OfeServer server = OfeServer.start(config(data, jobs))) {
      HttpResponse<String> livez = get(server, "/livez");
      HttpResponse<String> readyz = get(server, "/readyz");

      assertThat(livez.statusCode()).isEqualTo(200);
      assertThat(readyz.statusCode()).isEqualTo(503);
      assertThat(readyz.body()).isEqualTo("{\"status\":\"unavailable\"}");

      Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxr-xr-x"));
      assertThat(get(server, "/readyz").statusCode()).isEqualTo(200);
    } finally {
      Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
  }

  @Test
  void readyzAnswers503WhenTheJobDirectoryCannotBeCreated() throws Exception {
    Path blocker = Files.writeString(root.resolve("file"), "not a directory");
    try (OfeServer server =
        OfeServer.start(config(root.resolve("data"), blocker.resolve("jobs")))) {
      assertThat(get(server, "/livez").statusCode()).isEqualTo(200);
      assertThat(get(server, "/readyz").statusCode()).isEqualTo(503);
    }
  }

  @Test
  void servesTheOpenApiDocumentAsJson() throws Exception {
    try (OfeServer server = OfeServer.start(config(root.resolve("d"), root.resolve("j")))) {
      HttpResponse<String> response = get(server, "/openapi.json");

      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode document = JsonMapper.builder().build().readTree(response.body());
      assertThat(document.path("openapi").asString()).startsWith("3.1.");
      assertThat(document.path("paths").propertyNames())
          .containsExactlyInAnyOrder("/livez", "/readyz", "/openapi.json");
    }
  }

  @Test
  void unknownPathsAnswer404() throws Exception {
    try (OfeServer server = OfeServer.start(config(root.resolve("d"), root.resolve("j")))) {
      assertThat(get(server, "/v1/jobs").statusCode()).isEqualTo(404);
    }
  }

  private static HttpResponse<String> get(OfeServer server, String path)
      throws IOException, InterruptedException {
    return HTTP.send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
