package org.openfitnessframework.off.engine.checks.input.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.checks.CheckLimitation;

/** PROJ-9 AC-5, AC-25: GeoPackages cannot load extensions, attach databases or write. */
class GeoPackageHardeningTest {

  @TempDir Path temp;

  /** A GeoPackage with one features table {@code t} and the extra statements. */
  private Path geoPackage(String name, String... sql) throws SQLException {
    Path file = temp.resolve(name);
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
        Statement s = c.createStatement()) {
      s.execute("PRAGMA trusted_schema = ON");
      s.execute("PRAGMA application_id = 1196444487");
      s.execute("CREATE TABLE gpkg_contents (table_name TEXT PRIMARY KEY, data_type TEXT)");
      s.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)");
      s.execute("INSERT INTO t (v) VALUES ('a'), (NULL)");
      for (String statement : sql) {
        s.execute(statement);
      }
    }
    return file;
  }

  /** Puts SQL that SQLite would refuse to create directly into the schema. */
  private static String[] crafted(String name, String safeSql, String craftedSql) {
    return new String[] {
      safeSql,
      "PRAGMA writable_schema = ON",
      "UPDATE sqlite_master SET sql = '"
          + craftedSql.replace("'", "''")
          + "' WHERE name = '"
          + name
          + "'",
      "PRAGMA writable_schema = OFF"
    };
  }

  private static CheckLimitation refused(Opened opened) {
    assertThat(opened).isInstanceOf(Opened.Refused.class);
    return ((Opened.Refused) opened).limitation();
  }

  @Test
  void theConnectionCannotLoadExtensionsAttachOrWrite() throws Exception {
    Path file = geoPackage("plain.gpkg", "INSERT INTO gpkg_contents VALUES ('t', 'features')");
    Path attached = temp.resolve("attached.db");
    try (Connection c = GeoPackageDataset.connect(file);
        Statement s = c.createStatement()) {
      assertThatThrownBy(() -> s.executeQuery("SELECT load_extension('" + temp.resolve("x") + "')"))
          .isInstanceOf(SQLException.class);
      assertThatThrownBy(() -> s.execute("ATTACH DATABASE '" + attached + "' AS other"))
          .isInstanceOf(SQLException.class);
      assertThatThrownBy(() -> s.execute("INSERT INTO t (v) VALUES ('b')"))
          .isInstanceOf(SQLException.class);
      assertThatThrownBy(() -> s.execute("CREATE TABLE u (id INTEGER)"))
          .isInstanceOf(SQLException.class);
    }
    assertThat(attached).doesNotExist();
  }

  @Test
  void aViewThatLoadsAnExtensionIsUnreadable() throws Exception {
    Path file =
        geoPackage(
            "view.gpkg",
            crafted(
                "v",
                "CREATE VIEW v AS SELECT abs(1) AS q",
                "CREATE VIEW v AS SELECT load_extension('" + temp.resolve("evil") + "') AS q"));
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
        Statement s = c.createStatement()) {
      s.execute("INSERT INTO gpkg_contents VALUES ('v', 'features')");
    }
    assertThat(refused(Datasets.open(file))).isEqualTo(CheckLimitation.UNREADABLE_DATASET);
  }

  @Test
  void aGeneratedColumnThatLoadsAnExtensionIsUnreadable() throws Exception {
    Path file =
        geoPackage(
            "generated.gpkg",
            crafted(
                "g",
                "CREATE TABLE g (id INTEGER PRIMARY KEY, z AS (abs(1)))",
                "CREATE TABLE g (id INTEGER PRIMARY KEY, z AS (load_extension('"
                    + temp.resolve("evil")
                    + "')))"));
    assertThat(refused(Datasets.open(file))).isEqualTo(CheckLimitation.UNREADABLE_DATASET);
  }

  @Test
  void triggersAndOtherViewsDoNotRunWhenTheDatasetIsRead() throws Exception {
    Path file =
        geoPackage(
            "trigger.gpkg",
            "INSERT INTO gpkg_contents VALUES ('t', 'features')",
            "CREATE TABLE log (x TEXT)",
            "CREATE TRIGGER tr AFTER INSERT ON t BEGIN INSERT INTO log VALUES (load_extension('x'));"
                + " END",
            "CREATE VIEW other AS SELECT * FROM t");
    Opened opened = Datasets.open(file);
    assertThat(opened).isInstanceOf(Opened.Ready.class);
    try (DatasetReader reader = ((Opened.Ready) opened).reader()) {
      assertThat(reader.columns()).containsExactly("id", "v");
      assertThat(reader.textual()).isFalse();
      assertThat(reader.next()).isTrue();
      assertThat(reader.position()).isEqualTo(1);
      assertThat(reader.value(1)).isEqualTo("a");
      assertThat(reader.next()).isTrue();
      assertThat(reader.value(1)).isNull();
      assertThat(reader.next()).isFalse();
    }
  }

  @Test
  void pathsWithSpecialCharactersAreNotReadAsParameters() throws Exception {
    Path file =
        Files.move(
            geoPackage("plain.gpkg", "INSERT INTO gpkg_contents VALUES ('t', 'features')"),
            temp.resolve("we?ird #%name&mode=rw.gpkg"));
    assertThat(GeoPackageDataset.fileUri(file))
        .startsWith("file:/")
        .endsWith("we%3Fird%20%23%25name%26mode%3Drw.gpkg?mode=ro&immutable=1");
    Opened opened = Datasets.open(file);
    assertThat(opened).isInstanceOf(Opened.Ready.class);
    ((Opened.Ready) opened).reader().close();
    try (var files = Files.list(temp)) {
      assertThat(files.filter(p -> p.getFileName().toString().endsWith("-journal"))).isEmpty();
    }
  }

  @Test
  void aDatasetEntryThatIsMissingIsUnreadable() throws Exception {
    Path file = geoPackage("missing.gpkg", "INSERT INTO gpkg_contents VALUES ('nope', 'features')");
    assertThat(refused(Datasets.open(file))).isEqualTo(CheckLimitation.UNREADABLE_DATASET);
  }
}
