package org.openfitnessframework.off.engine.report;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA_CHECK;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.binding.internal.ManifestEntry;
import org.openfitnessframework.off.engine.binding.internal.ManifestWriter;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;

/** {@code assess} with data at URLs (PROJ-12): AC-1 to AC-5, AC-19 to AC-23 end to end. */
class AssessDownloadTest {

  private static final String IDS =
      "\"assetId\":\"https://data.example.org/a\",\"representationId\":"
          + "\"https://data.example.org/a/csv\",\"snapshotId\":\"https://data.example.org/a/s1\"";

  @TempDir Path temp;
  private AssessFixture fixture;
  private TestHttpsServer server;
  private final List<String> seen = Collections.synchronizedList(new ArrayList<>());

  private final byte[] buildings = "id,height\n1,10\n".getBytes(UTF_8);
  private final byte[] readme = "about".getBytes(UTF_8);

  @BeforeEach
  void setUp() throws IOException {
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("f")));
    server = new TestHttpsServer();
    server.ok("/data/buildings.csv", buildings);
    server.ok("/data/readme.txt", readme);
  }

  @AfterEach
  void tearDown() throws IOException {
    server.close();
  }

  private TestCheck recordingCheck() {
    return new TestCheck(
        SCHEMA_CHECK,
        "1.0.0",
        c -> {
          seen.add(c.snapshot().getFileName() + " " + c.files());
          seen.add(
              new String(
                  Files.readAllBytes(
                      c.files().isEmpty() ? c.snapshot() : c.snapshot().resolve(c.files().get(0))),
                  UTF_8));
          return CheckResult.test(Outcome.PASSED);
        },
        SCHEMA);
  }

  private Map<ConfigKey, String> downloadConfig() {
    Map<ConfigKey, String> config = new EnumMap<>(ConfigKey.class);
    config.put(ConfigKey.DOWNLOAD_ALLOWLIST, "localhost");
    config.put(ConfigKey.DOWNLOAD_CA_FILE, TestTls.get().caPem().toString());
    return config;
  }

  private EngineValidation<AssessmentResult> assess(String snapshotJson) {
    return assess(snapshotJson, downloadConfig());
  }

  private EngineValidation<AssessmentResult> assess(
      String snapshotJson, Map<ConfigKey, String> config) {
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":"
            + snapshotJson
            + ",\"statements\":[{\"id\":\"schema\",\"definition\":"
            + json(SCHEMA.ref().toJson())
            + ",\"parameters\":{\"schema\":"
            + json(SCHEMA.ref().toJson())
            + "}}]}";
    EngineValidation<Order> order = Order.read(json.getBytes(UTF_8), temp);
    assertThat(order.isValid()).as(order.violations().toString()).isTrue();
    return fixture.engine(List.of(recordingCheck()), config).assess(order.value(), null);
  }

  private static String binding(String kind, byte[] digested) {
    return "{"
        + IDS
        + ",\"digestKind\":\""
        + kind
        + "\",\"digest\":"
        + json(Digests.sha256(digested).toJson())
        + "}";
  }

  private byte[] manifest() {
    return ManifestWriter.write(
        List.of(
            new ManifestEntry("buildings.csv", buildings.length, Digests.sha256(buildings)),
            new ManifestEntry("docs/readme.txt", readme.length, Digests.sha256(readme))));
  }

  private String files(String... extra) {
    StringBuilder files =
        new StringBuilder(
            "{\"files\":[{\"path\":\"buildings.csv\",\"url\":\""
                + server.url("/data/buildings.csv")
                + "\"},{\"path\":\"docs/readme.txt\",\"url\":\""
                + server.url("/data/readme.txt?sig=abc")
                + "\"}");
    for (String e : extra) {
      files.append(",").append(e);
    }
    return files.append("]}").toString();
  }

  private static String json(JsonValue value) {
    return new String(Jcs.write(value).value(), UTF_8);
  }

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream()
        .map(v -> v.code() + " " + v.input() + " " + v.location())
        .toList();
  }

  private void assertJobDirectoriesDeleted() throws IOException {
    Path work = fixture.dir().resolve("work");
    if (Files.exists(work)) {
      try (Stream<Path> left = Files.list(work)) {
        assertThat(left).isEmpty();
      }
    }
  }

  // ------------------------------------------------------------------------------ content

  @Test
  void contentSnapshotWithBindingIsVerifiedBeforeTheChecks() throws IOException {
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("content", buildings)
                + ",\"location\":{\"url\":\""
                + server.url("/data/buildings.csv?v=2")
                + "\"}}");
    assertThat(result.isValid()).as(result.violations().toString()).isTrue();
    assertThat(result.value().bindingOrigin()).isEqualTo(BindingOrigin.VERIFIED);
    assertThat(result.value().report().credential().offReport().subject().digest())
        .isEqualTo(Digests.sha256(buildings));
    assertThat(seen).containsExactly("buildings.csv []", "id,height\n1,10\n");
    assertJobDirectoriesDeleted();
  }

  @Test
  void contentSnapshotWithoutBindingIsBoundAsDownloaded() throws IOException {
    byte[] gz = TestHttpsServer.gzip(buildings);
    server.route(
        "/gz",
        (r, out) ->
            out.write(TestHttpsServer.response(200, Map.of("Content-Encoding", "gzip"), gz)));
    EngineValidation<AssessmentResult> result =
        assess("{" + IDS + ",\"location\":{\"url\":\"" + server.url("/gz") + "\"}}");
    assertThat(result.isValid()).as(result.violations().toString()).isTrue();
    AssessmentResult outcome = result.value();
    assertThat(outcome.bindingOrigin()).isEqualTo(BindingOrigin.COMPUTED_FROM_DOWNLOAD);
    assertThat(outcome.bindingOrigin().label()).isEqualTo("computed-from-download");
    assertThat(outcome.binding().digest()).isEqualTo(Digests.sha256(buildings)); // decoded bytes
    assertThat(outcome.binding().assetId()).isEqualTo("https://data.example.org/a");
    assertThat(outcome.report().credential().offReport().subject()).isEqualTo(outcome.binding());
    assertThat(seen).containsExactly("gz []", "id,height\n1,10\n");
    assertJobDirectoriesDeleted();
  }

  @Test
  void contentDigestMismatchRejectsTheOrder() throws IOException {
    server.ok("/html", "<html>error</html>".getBytes(UTF_8));
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("content", buildings)
                + ",\"location\":{\"url\":\""
                + server.url("/html")
                + "\"}}");
    assertThat(codes(result)).containsExactly("BINDING_MISMATCH snapshot ");
    assertThat(seen).isEmpty();
    assertJobDirectoriesDeleted();
  }

  // ------------------------------------------------------------------------------ manifest

  @Test
  void fileListWithDownloadedManifestIsVerified() throws IOException {
    byte[] manifest = manifest();
    server.ok("/manifest.json", manifest);
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", manifest)
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"url\":\""
                + server.url("/manifest.json")
                + "\"}}");
    assertThat(result.isValid()).as(result.violations().toString()).isTrue();
    assertThat(result.value().bindingOrigin()).isEqualTo(BindingOrigin.VERIFIED);
    assertThat(seen)
        .containsExactly("snapshot [buildings.csv, docs/readme.txt]", "id,height\n1,10\n");
    assertJobDirectoriesDeleted();
  }

  @Test
  void fileListWithLocalManifestAndWithoutManifest() throws IOException {
    byte[] manifest = manifest();
    Path local = Files.write(temp.resolve("m.json"), manifest);
    EngineValidation<AssessmentResult> withLocal =
        assess(
            "{\"binding\":"
                + binding("manifest", manifest)
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"path\":\""
                + local
                + "\"}}");
    assertThat(withLocal.isValid()).as(withLocal.violations().toString()).isTrue();

    EngineValidation<AssessmentResult> rebuilt =
        assess("{\"binding\":" + binding("manifest", manifest) + ",\"location\":" + files() + "}");
    assertThat(rebuilt.isValid()).as(rebuilt.violations().toString()).isTrue();
    assertThat(rebuilt.value().bindingOrigin()).isEqualTo(BindingOrigin.VERIFIED);

    EngineValidation<AssessmentResult> unbound =
        assess("{" + IDS + ",\"location\":" + files() + "}");
    assertThat(unbound.value().bindingOrigin()).isEqualTo(BindingOrigin.COMPUTED_FROM_DOWNLOAD);
    assertThat(unbound.value().binding().digest()).isEqualTo(Digests.sha256(manifest));
  }

  @Test
  void manifestNotMatchingTheBindingRejectsBeforeDownloadingFiles() throws IOException {
    byte[] manifest = manifest();
    server.ok("/manifest.json", manifest);
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", "other".getBytes(UTF_8))
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"url\":\""
                + server.url("/manifest.json")
                + "\"}}");
    assertThat(codes(result)).containsExactly("BINDING_MISMATCH manifest ");
    assertThat(server.count("/data/buildings.csv")).isZero();
  }

  @Test
  void fileListDifferentFromTheManifestNamesEveryPathBeforeDownloading() {
    byte[] manifest = manifest();
    server.ok("/manifest.json", manifest);
    String list =
        "{\"files\":[{\"path\":\"buildings.csv\",\"url\":\""
            + server.url("/data/buildings.csv")
            + "\"},{\"path\":\"extra.txt\",\"url\":\""
            + server.url("/data/readme.txt")
            + "\"}]}";
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", manifest)
                + ",\"location\":"
                + list
                + ",\"manifest\":{\"url\":\""
                + server.url("/manifest.json")
                + "\"}}");
    assertThat(codes(result))
        .containsExactly(
            "BINDING_MISMATCH snapshot extra.txt", "BINDING_MISMATCH snapshot docs/readme.txt");
    assertThat(server.count("/data/buildings.csv")).isZero();
  }

  @Test
  void changedFilesAreNamedPerPath() {
    byte[] manifest = manifest();
    server.ok("/data/readme.txt", "changed!".getBytes(UTF_8));
    Path local;
    try {
      local = Files.write(temp.resolve("m.json"), manifest);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", manifest)
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"path\":\""
                + local
                + "\"}}");
    assertThat(codes(result)).containsExactly("BINDING_MISMATCH snapshot docs/readme.txt");
    assertThat(seen).isEmpty();

    EngineValidation<AssessmentResult> rebuilt =
        assess("{\"binding\":" + binding("manifest", manifest) + ",\"location\":" + files() + "}");
    assertThat(codes(rebuilt)).containsExactly("BINDING_MISMATCH snapshot ");
  }

  @Test
  void anInvalidDownloadedManifestIsRefused() {
    byte[] bad = "{\"files\":[]}".getBytes(UTF_8);
    server.ok("/bad.json", bad);
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", bad)
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"url\":\""
                + server.url("/bad.json")
                + "\"}}");
    assertThat(result.violations()).extracting(EngineViolation::input).contains("manifest");
    assertThat(seen).isEmpty();
  }

  // ------------------------------------------------------------------------------ kinds

  @Test
  void aLocationFormThatDoesNotFitTheBindingIsRefusedBeforeDownloading() {
    byte[] manifest = manifest();
    assertThat(
            codes(
                assess(
                    "{\"binding\":"
                        + binding("manifest", manifest)
                        + ",\"location\":{\"url\":\""
                        + server.url("/data/buildings.csv")
                        + "\"}}")))
        .containsExactly("KIND_MISMATCH binding ");
    assertThat(
            codes(
                assess(
                    "{\"binding\":"
                        + binding("content", buildings)
                        + ",\"location\":"
                        + files()
                        + "}")))
        .containsExactly("KIND_MISMATCH binding ");
    assertThat(
            codes(
                assess(
                    "{\"binding\":"
                        + binding("content", buildings)
                        + ",\"location\":{\"url\":\""
                        + server.url("/data/buildings.csv")
                        + "\"},\"manifest\":{\"path\":\"m.json\"}}")))
        .containsExactly("KIND_MISMATCH binding ");
    assertThat(
            codes(
                assess(
                    "{\"binding\":"
                        + binding("content", buildings)
                        + ",\"location\":{\"path\":\"x\"},\"manifest\":{\"url\":\""
                        + server.url("/m.json")
                        + "\"}}")))
        .containsExactly("KIND_MISMATCH binding ");
    assertThat(server.requests()).isEmpty();
  }

  // ------------------------------------------------------------------------------ controls

  @Test
  void blockedUrlsRejectTheOrderWithoutAnyConnection() throws IOException {
    EngineValidation<AssessmentResult> result =
        assess(
            "{"
                + IDS
                + ",\"location\":{\"files\":[{\"path\":\"a.csv\",\"url\":\""
                + server.url("/data/buildings.csv")
                + "\"},{\"path\":\"b.csv\",\"url\":\"http://localhost:"
                + server.port()
                + "/data/readme.txt?token=s3cr3t\"}]}}");
    assertThat(codes(result)).containsExactly("DOWNLOAD_BLOCKED snapshot b.csv");
    assertThat(result.violations().get(0).message())
        .isEqualTo("http://localhost/data/readme.txt: only https URLs are downloaded, not http");
    assertThat(server.connections()).isZero();
    assertThat(seen).isEmpty();
    assertJobDirectoriesDeleted();
  }

  @Test
  void withoutAllowlistLocalHostsAreBlocked() {
    Map<ConfigKey, String> noAllowlist = downloadConfig();
    noAllowlist.remove(ConfigKey.DOWNLOAD_ALLOWLIST);
    EngineValidation<AssessmentResult> result =
        assess(
            "{" + IDS + ",\"location\":{\"url\":\"https://localhost/data/buildings.csv\"}}",
            noAllowlist);
    assertThat(codes(result)).containsExactly("DOWNLOAD_BLOCKED snapshot ");
    assertThat(result.violations().get(0).message())
        .doesNotContain("127.0.0.1")
        .doesNotContain("::1");
  }

  @Test
  void everyFailedDownloadIsNamedAndNoCheckRuns() throws IOException {
    EngineValidation<AssessmentResult> result =
        assess(
            "{"
                + IDS
                + ",\"location\":"
                + files("{\"path\":\"missing.csv\",\"url\":\"" + server.url("/missing?k=1") + "\"}")
                + "}");
    assertThat(codes(result)).containsExactly("DOWNLOAD_FAILED snapshot missing.csv");
    assertThat(result.violations().get(0).message()).doesNotContain("k=1");
    assertThat(seen).isEmpty();
    assertJobDirectoriesDeleted();
  }

  @Test
  void manifestDownloadFailuresNameTheManifest() {
    byte[] manifest = manifest();
    EngineValidation<AssessmentResult> result =
        assess(
            "{\"binding\":"
                + binding("manifest", manifest)
                + ",\"location\":"
                + files()
                + ",\"manifest\":{\"url\":\""
                + server.url("/nowhere.json")
                + "\"}}");
    assertThat(codes(result)).containsExactly("DOWNLOAD_FAILED manifest ");
  }

  @Test
  void theSameOrderGivesTheSameReportThroughBothEntryPoints() {
    String snapshot =
        "{\"binding\":"
            + binding("content", buildings)
            + ",\"location\":{\"url\":\""
            + server.url("/data/buildings.csv")
            + "\"}}";
    EngineValidation<AssessmentResult> detailed = assess(snapshot);
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":"
            + snapshot
            + ",\"statements\":[{\"id\":\"schema\",\"definition\":"
            + json(SCHEMA.ref().toJson())
            + ",\"parameters\":{\"schema\":"
            + json(SCHEMA.ref().toJson())
            + "}}]}";
    var plain =
        fixture
            .engine(List.of(recordingCheck()), downloadConfig())
            .assess(Order.read(json.getBytes(UTF_8), temp).value());
    assertThat(plain.value().report().credential().offReport().subject())
        .isEqualTo(detailed.value().report().credential().offReport().subject());
  }
}
