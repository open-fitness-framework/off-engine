package org.openfitnessframework.off.engine.e2e.external;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.ExternalCheck;

/**
 * PROJ-11 AC-19, AC-20: the Java attribute completeness check and the Python reference check
 * (enabled exactly as an operator would: the external-checks directory plus the Java check in
 * {@code checksDisable}, run through the real launcher and protocol) give identical status, value
 * string, details and limitations on the parity fixture set.
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
@SuppressWarnings("NullAway") // measurement records always carry a status
class PythonParityTest {

  private static final Path REFERENCE_CHECKS = Path.of("..", "checks").toAbsolutePath().normalize();
  private static final String PYTHON_ID =
      "https://open-fitness-framework.org/ofe/checks/python-attribute-completeness";

  @TempDir static Path temp;

  private static CheckRegistry java;
  private static CheckRegistry python;

  /** One fixture: a snapshot and the attribute. */
  private record Case(String name, CheckSnapshot snapshot, String attribute) {}

  @BeforeAll
  static void registries() {
    java = CheckRegistry.load(null).value();
    python =
        CheckRegistry.fromConfig(
                ConfigLoader.load(
                        Map.of(),
                        null,
                        Map.of(
                            ConfigKey.EXTERNAL_CHECKS_DIRECTORY,
                            REFERENCE_CHECKS.toString(),
                            ConfigKey.CHECKS_DISABLE,
                            AttributeCompletenessCheck.ID))
                    .value())
            .value();
  }

  @Test
  void theRegistriesHoldTheJavaAndThePythonCheckForTheSameDefinition() {
    RegisteredCheck javaCheck = java.find(OfeDefinitions.ATTRIBUTE_COMPLETENESS).orElseThrow();
    RegisteredCheck pythonCheck = python.find(OfeDefinitions.ATTRIBUTE_COMPLETENESS).orElseThrow();
    assertThat(javaCheck.id()).isEqualTo(AttributeCompletenessCheck.ID);
    assertThat(pythonCheck.id()).isEqualTo(PYTHON_ID);
    assertThat(pythonCheck.check()).isInstanceOf(ExternalCheck.class);
    assertThat(pythonCheck.source().toString())
        .isEqualTo("external: " + REFERENCE_CHECKS.resolve("python-attribute-completeness"));
  }

  @Test
  void thePythonCheckShipsTheExactDefinitionBytesOfTheJavaCheck() throws IOException {
    try (InputStream in =
        Objects.requireNonNull(
            AttributeCompletenessCheck.class.getResourceAsStream(
                OfeDefinitions.ATTRIBUTE_COMPLETENESS_RESOURCE))) {
      assertThat(
              Files.readAllBytes(
                  REFERENCE_CHECKS.resolve(
                      "python-attribute-completeness/definitions/attribute-completeness-1.0.json")))
          .isEqualTo(in.readAllBytes());
    }
  }

  @Test
  void bothChecksGiveIdenticalResultsOnTheParitySet() throws Exception {
    List<Case> cases = cases();
    List<String> differences = new ArrayList<>();
    for (Case c : cases) {
      Map<String, String> expected = run(java, c);
      Map<String, String> actual = run(python, c);
      if (!expected.equals(actual)) {
        differences.add(c.name() + ": java " + expected + " python " + actual);
      }
    }
    assertThat(differences).isEmpty();
    // the set covers every outcome of the definition
    List<String> statuses = new ArrayList<>();
    for (Case c : cases) {
      statuses.add(run(java, c).get("status"));
    }
    assertThat(statuses).contains("completed", "inconclusive", "error", "notExecuted");
  }

  private static Map<String, String> run(CheckRegistry registry, Case c) throws IOException {
    Path work = Files.createTempDirectory(temp, "work");
    JsonObject parameters = new JsonObject(Map.of("attribute", new JsonString(c.attribute())));
    CheckExecutor executor =
        new CheckExecutor(
            registry, new ExecutionSettings(1, Duration.ofMinutes(2)), Clock.systemUTC());
    AssertionRecord record =
        executor
            .execute(
                c.snapshot(),
                List.of(
                    new CheckStatement(
                        "completeness",
                        RecordKind.MEASUREMENT,
                        OfeDefinitions.ATTRIBUTE_COMPLETENESS,
                        parameters,
                        null)),
                work)
            .value()
            .get(0)
            .record();
    Map<String, String> result = new LinkedHashMap<>();
    result.put("status", record.executionStatus().specName());
    result.put("value", record.value() == null ? "-" : record.value().toString());
    JsonObject details = record.details();
    result.put("details", details == null ? "-" : details(details));
    result.put("limitations", String.join(" | ", record.limitations()));
    return result;
  }

  private static String details(JsonObject details) {
    StringBuilder text = new StringBuilder();
    for (Map.Entry<String, JsonValue> e : new java.util.TreeMap<>(details.members()).entrySet()) {
      text.append(e.getKey()).append('=').append(e.getValue()).append(';');
    }
    return text.toString();
  }

  // -------------------------------------------------------------------------------- fixtures

  private static List<Case> cases() throws IOException, SQLException {
    List<Case> cases = new ArrayList<>();
    Path csv = copy("buildings.csv");
    Path gpkg = copy("buildings.gpkg");
    for (String attribute : List.of("height", "use", "storeys", "fid")) {
      cases.add(new Case("PROJ-10 buildings.csv " + attribute, CheckSnapshot.file(csv), attribute));
    }
    for (String attribute : List.of("height", "use", "geom", "fid")) {
      cases.add(
          new Case("PROJ-10 buildings.gpkg " + attribute, CheckSnapshot.file(gpkg), attribute));
    }
    cases.add(file("2 of 3 present (CSV)", "fid,height\n1,10\n2,\n3,7.5\n", "height"));
    cases.add(
        gpkg(
            "2 of 3 present (GeoPackage)",
            "height REAL",
            "height",
            "INSERT INTO buildings (height) VALUES (1.0), (NULL), (0.0)"));
    cases.add(file("zero records (CSV)", "fid,height\n", "height"));
    cases.add(gpkg("zero records (GeoPackage)", "height REAL", "height"));
    cases.add(file("missing column (CSV)", "fid,Height\n1,2\n", "height"));
    cases.add(
        gpkg(
            "missing column (GeoPackage)",
            "Height REAL",
            "height",
            "INSERT INTO buildings (Height) VALUES (1.0)"));
    cases.add(file("empty strings (CSV)", "a,b\n\"\",1\n,2\nx,3\n", "a"));
    cases.add(
        gpkg(
            "empty strings (GeoPackage)",
            "name TEXT",
            "name",
            "INSERT INTO buildings (name) VALUES (''), ('x'), (NULL), ('')"));
    cases.add(file("whitespace-only values (CSV)", "a,b\n\" \",1\n\"\t\",2\n,3\n", "a"));
    cases.add(
        gpkg(
            "whitespace-only values (GeoPackage)",
            "name TEXT",
            "name",
            "INSERT INTO buildings (name) VALUES (' '), ('  '), (NULL)"));
    cases.add(file("unreadable file (field count)", "a,b\n1,2\n3\n", "a"));
    cases.add(file("unreadable file (duplicate header)", "a,a\n1,2\n", "a"));
    cases.add(file("unreadable file (unclosed quote)", "a,b\n\"1,2\n", "a"));
    cases.add(corruptGeoPackage());
    cases.add(
        gpkg(
            "ambiguous GeoPackage (two tables)",
            "height REAL",
            "height",
            "CREATE TABLE more (fid INTEGER PRIMARY KEY, height REAL)",
            "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('more', 'attributes')"));
    cases.add(
        gpkg(
            "ambiguous GeoPackage (no table)",
            "height REAL",
            "height",
            "DELETE FROM gpkg_contents"));
    Path directory = Files.createDirectories(temp.resolve("directory-snapshot"));
    Files.copy(csv, directory.resolve("buildings.csv"));
    cases.add(
        new Case(
            "directory snapshot",
            new CheckSnapshot(directory, List.of("buildings.csv")),
            "height"));
    // further edge cases of PROJ-9
    cases.add(fileBytes("not UTF-8", new byte[] {'a', '\n', (byte) 0xff, '\n'}, "a"));
    cases.add(file("BOM, CRLF and quoted line breaks", "﻿a,b\r\n\"x\ny\",1\r\n,2\r\n", "a"));
    cases.add(file("empty line in a one-column file", "a\n1\n\n2\n", "a"));
    cases.add(file("empty file", "", "a"));
    cases.add(file("truncated ratio", "a\n1\n1\n\n", "a"));
    cases.add(
        gpkg(
            "blob in a text column",
            "name TEXT",
            "name",
            "INSERT INTO buildings (name) VALUES (x''), (x'00'), (NULL)"));
    return cases;
  }

  private static Path copy(String name) throws IOException {
    Path target = temp.resolve(name);
    if (!Files.exists(target)) {
      try (InputStream in =
          Objects.requireNonNull(
              PythonParityTest.class.getResourceAsStream("/appendix-a/" + name), name)) {
        Files.copy(in, target);
      }
    }
    return target;
  }

  private static int counter;

  private static int nextId() {
    counter++;
    return counter;
  }

  private static Case file(String name, String text, String attribute) throws IOException {
    return fileBytes(name, text.getBytes(StandardCharsets.UTF_8), attribute);
  }

  private static Case fileBytes(String name, byte[] bytes, String attribute) throws IOException {
    Path path = temp.resolve("case-" + nextId() + ".dat");
    Files.write(path, bytes);
    return new Case(name, CheckSnapshot.file(path), attribute);
  }

  private static Case gpkg(String name, String columns, String attribute, String... sql)
      throws SQLException {
    Path path = temp.resolve("case-" + nextId() + ".gpkg");
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
        Statement s = c.createStatement()) {
      s.execute("PRAGMA application_id = 1196444487");
      s.execute(
          "CREATE TABLE gpkg_contents (table_name TEXT NOT NULL PRIMARY KEY, data_type TEXT NOT"
              + " NULL, identifier TEXT UNIQUE)");
      s.execute(
          "CREATE TABLE gpkg_geometry_columns (table_name TEXT NOT NULL, column_name TEXT NOT"
              + " NULL, geometry_type_name TEXT NOT NULL, srs_id INTEGER NOT NULL, z TINYINT NOT"
              + " NULL, m TINYINT NOT NULL)");
      s.execute("CREATE TABLE buildings (fid INTEGER PRIMARY KEY, geom BLOB, " + columns + ")");
      s.execute(
          "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('buildings', 'features')");
      s.execute(
          "INSERT INTO gpkg_geometry_columns VALUES ('buildings', 'geom', 'POINT', 4326, 0, 0)");
      for (String statement : sql) {
        s.execute(statement);
      }
    }
    return new Case(name, CheckSnapshot.file(path), attribute);
  }

  private static Case corruptGeoPackage() throws SQLException, IOException {
    String[] rows = new String[1];
    StringBuilder insert = new StringBuilder("INSERT INTO buildings (height) VALUES (1.0)");
    for (int i = 0; i < 500; i++) {
      insert.append(", (").append(i).append(".5)");
    }
    rows[0] = insert.toString();
    Case base = gpkg("unreadable file (corrupt GeoPackage)", "height REAL", "height", rows);
    Path path = base.snapshot().root();
    byte[] bytes = Files.readAllBytes(path);
    for (int i = 100; i < bytes.length; i++) {
      bytes[i] = 0x13;
    }
    Files.write(path, bytes);
    return base;
  }
}
