package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PROJ-9 AC-10: both checks read 1,000,000 records with a maximum heap of 256 MB; each run is a
 * separate JVM started with {@code -Xmx256m}.
 */
class LargeDatasetTest {

  private static final int RECORDS = 1_000_000;

  @TempDir static Path temp;

  private static Path csv;
  private static Path geoPackage;
  private static Path schema;

  @BeforeAll
  static void createData() throws Exception {
    csv = temp.resolve("large.csv");
    try (BufferedWriter out = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
      out.write("id,height,name\n");
      for (int i = 1; i <= RECORDS; i++) {
        out.write(
            i + "," + (i % 100 == 0 ? "" : Integer.toString(i % 37)) + ",building " + i + "\n");
      }
    }
    geoPackage = temp.resolve("large.gpkg");
    TestGeoPackages.buildings(geoPackage, "height REAL, name TEXT");
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + geoPackage)) {
      c.setAutoCommit(false);
      try (PreparedStatement insert =
          c.prepareStatement("INSERT INTO buildings (geom, height, name) VALUES (x'00', ?, ?)")) {
        for (int i = 1; i <= RECORDS; i++) {
          if (i % 100 == 0) {
            insert.setNull(1, java.sql.Types.REAL);
          } else {
            insert.setDouble(1, i % 37);
          }
          insert.setString(2, "building " + i);
          insert.addBatch();
          if (i % 10_000 == 0) {
            insert.executeBatch();
          }
        }
      }
      c.commit();
      try (Statement s = c.createStatement()) {
        s.execute("PRAGMA user_version = 1");
      }
    }
    schema =
        Files.writeString(
            temp.resolve("schema.json"),
            "{\"type\":\"object\",\"required\":[\"id\",\"name\"],\"properties\":{\"id\":{\"type\":"
                + "\"integer\",\"minimum\":1},\"height\":{\"type\":\"number\",\"maximum\":30},"
                + "\"name\":{\"type\":\"string\",\"maxLength\":20}}}");
  }

  private static List<String> run(String check, Path snapshot) throws Exception {
    Path java = Path.of(System.getProperty("java.home"), "bin", "java");
    Path output = temp.resolve("out-" + check + "-" + snapshot.getFileName());
    Process process =
        new ProcessBuilder(
                java.toString(),
                "-Xmx256m",
                "-cp",
                System.getProperty("java.class.path"),
                LargeDatasetRun.class.getName(),
                check,
                snapshot.toString(),
                schema.toString(),
                output.toString())
            .redirectErrorStream(true)
            .start();
    String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor(5, TimeUnit.MINUTES)).isTrue();
    assertThat(process.exitValue()).as(out).isZero();
    return out.lines().toList();
  }

  @Test
  void completenessOfAMillionCsvRecords() throws Exception {
    assertThat(run("completeness", csv)).contains("completed 0.99");
  }

  @Test
  void completenessOfAMillionGeoPackageRecords() throws Exception {
    assertThat(run("completeness", geoPackage)).contains("completed 0.99");
  }

  @Test
  void schemaConformityOfAMillionCsvRecords() throws Exception {
    List<String> lines = run("schema", csv);
    assertThat(lines).contains("earl:failed []");
    assertThat(lines.stream().filter(l -> l.startsWith("maxMemory ")).findFirst().orElseThrow())
        .satisfies(
            l -> assertThat(Long.parseLong(l.substring(10))).isLessThanOrEqualTo(256L << 20));
  }

  @Test
  void schemaConformityOfAMillionGeoPackageRecords() throws Exception {
    assertThat(run("schema", geoPackage)).contains("earl:failed []");
  }
}
