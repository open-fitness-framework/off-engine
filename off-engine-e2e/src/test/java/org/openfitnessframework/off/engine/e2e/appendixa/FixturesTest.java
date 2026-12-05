package org.openfitnessframework.off.engine.e2e.appendixa;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.engine.checks.TestConfiguration;

/** PROJ-10 AC-1 to AC-3: the Appendix A fixtures, their generator and the re-pinned profiles. */
class FixturesTest {

  @TempDir Path dir;

  private static byte[] committed(String name) {
    return AppendixAFixtures.resource(name);
  }

  private Path committedFile(String name) throws IOException {
    Path file = dir.resolve("committed-" + name);
    return Files.write(file, committed(name));
  }

  @Test
  @DisplayName("AC-1: a fresh generation equals the committed files (GeoPackage by content)")
  void generatorReproducesTheCommittedFiles() throws Exception {
    Path fresh = dir.resolve("fresh");

    BuildingsGenerator.writeAll(fresh);

    for (String name :
        List.of(
            AppendixAFixtures.CSV,
            AppendixAFixtures.SCHEMA,
            AppendixAFixtures.PROFILE_098,
            AppendixAFixtures.PROFILE_0995,
            AppendixAFixtures.INDEX)) {
      assertThat(Files.readAllBytes(fresh.resolve(name))).as(name).isEqualTo(committed(name));
    }
    // EC-3: GeoPackage bytes may differ between SQLite versions; the content must not
    assertThat(content(fresh.resolve(AppendixAFixtures.GPKG)))
        .isEqualTo(content(committedFile(AppendixAFixtures.GPKG)));
    Map<String, String> recorded = recordedDigests();
    Map<String, String> generated =
        AppendixAFixtures.parseDigestList(
            Files.readString(fresh.resolve(AppendixAFixtures.DIGESTS), StandardCharsets.UTF_8));
    recorded.remove(AppendixAFixtures.GPKG);
    generated.remove(AppendixAFixtures.GPKG);
    assertThat(generated).isEqualTo(recorded);
  }

  @Test
  @DisplayName("AC-1: the recorded digests match the committed bytes")
  void recordedDigestsMatchTheCommittedFiles() {
    Map<String, String> recorded = recordedDigests();
    assertThat(recorded.keySet()).containsExactlyElementsOf(AppendixAFixtures.RECORDED);
    recorded.forEach((name, digest) ->
        assertThat(Digests.sha256(committed(name)).value()).as(name).isEqualTo(digest));
  }

  private static Map<String, String> recordedDigests() {
    return new LinkedHashMap<>(
        AppendixAFixtures.parseDigestList(
            new String(committed(AppendixAFixtures.DIGESTS), StandardCharsets.UTF_8)));
  }

  @Test
  @DisplayName("AC-1: the generator is deterministic and has 1,000 buildings, 13 without height")
  void datasetFacts() throws Exception {
    assertThat(BuildingsGenerator.buildings()).isEqualTo(BuildingsGenerator.buildings());
    assertThat(BuildingsGenerator.csv(BuildingsGenerator.buildings()))
        .isEqualTo(committed(AppendixAFixtures.CSV));

    Path gpkg = committedFile(AppendixAFixtures.GPKG);
    assertThat(query(gpkg, "PRAGMA application_id")).containsExactly("1196444487");
    assertThat(query(gpkg, "SELECT table_name, data_type FROM gpkg_contents"))
        .containsExactly("buildings|features");
    assertThat(query(gpkg, "SELECT count(*) FROM buildings")).containsExactly("1000");
    assertThat(query(gpkg, "SELECT count(height) FROM buildings")).containsExactly("987");
    assertThat(query(gpkg, "SELECT count(*) FROM buildings WHERE height IS NULL"))
        .containsExactly("13");

    String[] lines =
        new String(committed(AppendixAFixtures.CSV), StandardCharsets.UTF_8).split("\r\n", -1);
    assertThat(lines[0]).isEqualTo("fid,buildingId,use,storeys,height");
    assertThat(lines).hasSize(1 + 1000 + 1); // header, rows, nothing after the last CRLF
    assertThat(lines[lines.length - 1]).isEmpty();
    assertThat(List.of(lines).subList(1, 1001)).filteredOn(l -> l.endsWith(",")).hasSize(13);
  }

  @Test
  @DisplayName("AC-1: both formats carry the same rows")
  void csvAndGeoPackageHaveTheSameRows() throws Exception {
    List<String> fromGpkg =
        query(
            committedFile(AppendixAFixtures.GPKG),
            "SELECT fid, buildingId, use, storeys, ifnull(height, '') FROM buildings ORDER BY"
                + " fid");
    String csv = new String(committed(AppendixAFixtures.CSV), StandardCharsets.UTF_8);
    List<String> fromCsv =
        List.of(csv.split("\r\n")).subList(1, 1001).stream()
            .map(line -> line.replace(',', '|'))
            .toList();
    assertThat(fromGpkg).isEqualTo(fromCsv);
  }

  @Test
  @DisplayName("AC-2: the schema is JSON Schema 2020-12, pinned with its real digest in the index")
  void schemaIsPinned() {
    byte[] schema = committed(AppendixAFixtures.SCHEMA);
    Map<String, JsonValue> members = ((JsonObject) OffJson.parse(schema).value()).members();
    assertThat(members.get("$schema"))
        .isEqualTo(new JsonString("https://json-schema.org/draft/2020-12/schema"));
    assertThat(members.get("$id")).isEqualTo(new JsonString(AppendixAFixtures.SCHEMA_ID));

    List<ArtifactRef> indexed = indexed();
    assertThat(indexed)
        .contains(new ArtifactRef(AppendixAFixtures.SCHEMA_ID, Digests.sha256(schema)));
  }

  private static List<ArtifactRef> indexed() {
    return AppendixAFixtures.indexEntries(committed(AppendixAFixtures.INDEX)).stream()
        .map(FixturesTest::ref)
        .toList();
  }

  @Test
  @DisplayName("AC-2: every index entry points at a file with its digest")
  void indexPathsMatch() {
    for (JsonValue entry : AppendixAFixtures.indexEntries(committed(AppendixAFixtures.INDEX))) {
      Map<String, JsonValue> members = ((JsonObject) entry).members();
      String path = ((JsonString) Objects.requireNonNull(members.get("path"))).value();
      assertThat(ref(entry).digest()).as(path).isEqualTo(Digests.sha256(committed(path)));
    }
  }

  @Test
  @DisplayName("AC-3: both profiles differ from A.1 only in the pinned digests, threshold, version")
  void profilesAreRePinnedCopiesOfA1() {
    byte[] schema = committed(AppendixAFixtures.SCHEMA);
    List<String> a1 = lines(AppendixAFixtures.classpath(AppendixAFixtures.A1_RESOURCE));
    List<String> loose = lines(committed(AppendixAFixtures.PROFILE_098));
    List<String> strict = lines(committed(AppendixAFixtures.PROFILE_0995));
    String realDigest = "\"value\": \"" + Digests.sha256(schema).value() + "\"";

    assertThat(differences(a1, loose)).containsExactly(realDigest);
    assertThat(differences(a1, strict))
        .containsExactly(
            AppendixAFixtures.STRICT_VERSION + ",",
            realDigest,
            AppendixAFixtures.STRICT_THRESHOLD + ",");

    FitnessProfile looseProfile =
        FitnessProfile.read(committed(AppendixAFixtures.PROFILE_098)).value();
    FitnessProfile strictProfile =
        FitnessProfile.read(committed(AppendixAFixtures.PROFILE_0995)).value();
    for (FitnessProfile profile : List.of(looseProfile, strictProfile)) {
      assertThat(profile.id()).isEqualTo(AppendixAFixtures.PROFILE_ID);
      List<Requirement> requirements = profile.requirements();
      assertThat(requirements.get(0).statement().definition())
          .isEqualTo(TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY);
      assertThat(requirements.get(1).statement().definition())
          .isEqualTo(TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS);
    }
    assertThat(looseProfile.version()).isEqualTo("1.0.0");
    assertThat(strictProfile.version()).isEqualTo("1.1.0");
    assertThat(indexed())
        .contains(
            new ArtifactRef(
                AppendixAFixtures.PROFILE_ID,
                Digests.sha256(committed(AppendixAFixtures.PROFILE_098))),
            new ArtifactRef(
                AppendixAFixtures.PROFILE_ID,
                Digests.sha256(committed(AppendixAFixtures.PROFILE_0995))));
  }

  @Test
  @DisplayName("Plug-in JAR: the test configuration and both checks, nothing of the engine")
  void pluginJar() throws IOException {
    Path jar = AppendixAPlugin.write(dir.resolve("plugins"));
    try (java.util.jar.JarFile file = new java.util.jar.JarFile(jar.toFile())) {
      List<String> names = file.stream().map(java.util.jar.JarEntry::getName).toList();
      assertThat(names)
          .contains(
              "META-INF/services/org.openfitnessframework.off.engine.spi.Check",
              "org/openfitnessframework/off/engine/checks/TestConfiguration.class",
              "appendix-a/schema-conformity-1.0.json",
              "appendix-a/attribute-completeness-1.0.json")
          .noneMatch(n -> n.contains("SchemaConformityCheck.class") && n.contains("/schema/"));
    }
  }

  /** The ArtifactRef of an index entry (without its {@code path}). */
  private static ArtifactRef ref(JsonValue entry) {
    Map<String, JsonValue> members = new LinkedHashMap<>(((JsonObject) entry).members());
    members.remove("path");
    return ArtifactRef.read(new JsonObject(members)).value();
  }

  private static List<String> lines(byte[] bytes) {
    return List.of(new String(bytes, StandardCharsets.UTF_8).split("\n", -1));
  }

  /** The changed lines of the copy (stripped), in order; both must have the same line count. */
  private static List<String> differences(List<String> original, List<String> copy) {
    assertThat(copy).hasSameSizeAs(original);
    List<String> changed = new ArrayList<>();
    for (int i = 0; i < original.size(); i++) {
      if (!original.get(i).equals(copy.get(i))) {
        changed.add(copy.get(i).strip());
      }
    }
    return changed;
  }

  /** Every table's rows and the GeoPackage pragmas, as text (EC-3). */
  private static List<String> content(Path gpkg) throws SQLException {
    List<String> rows = new ArrayList<>();
    rows.addAll(query(gpkg, "PRAGMA application_id"));
    rows.addAll(query(gpkg, "PRAGMA user_version"));
    for (String table : query(gpkg, "SELECT name FROM sqlite_master ORDER BY name")) {
      rows.add("table " + table);
      rows.addAll(query(gpkg, "SELECT sql FROM sqlite_master WHERE name = '" + table + "'"));
      if (!table.startsWith("sqlite_autoindex")) {
        rows.addAll(query(gpkg, "SELECT * FROM \"" + table + "\" ORDER BY 1"));
      }
    }
    return rows;
  }

  private static List<String> query(Path gpkg, String sql) throws SQLException {
    List<String> rows = new ArrayList<>();
    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + gpkg.toAbsolutePath());
        Statement statement = db.createStatement();
        ResultSet result = statement.executeQuery(sql)) {
      int columns = result.getMetaData().getColumnCount();
      while (result.next()) {
        List<String> values = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
          Object value = result.getObject(i);
          values.add(
              value instanceof byte[] bytes
                  ? java.util.HexFormat.of().formatHex(bytes)
                  : String.valueOf(value));
        }
        rows.add(String.join("|", values));
      }
    }
    return rows;
  }
}
