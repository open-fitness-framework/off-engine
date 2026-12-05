package org.openfitnessframework.off.engine.checks;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** Builds small GeoPackages at test time (no binary fixtures in the repository). */
final class TestGeoPackages {

  /** {@code GPKG} */
  static final int APPLICATION_ID = 0x47504B47;

  private TestGeoPackages() {}

  /**
   * Creates a GeoPackage with the core tables and runs the statements.
   *
   * @param file the new file
   * @param applicationId the {@code application_id}
   * @param sql further statements
   * @return the file
   */
  static Path create(Path file, int applicationId, String... sql) throws SQLException {
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file);
        Statement s = c.createStatement()) {
      s.execute("PRAGMA trusted_schema = ON");
      s.execute("PRAGMA application_id = " + applicationId);
      s.execute(
          "CREATE TABLE gpkg_contents (table_name TEXT NOT NULL PRIMARY KEY, data_type TEXT NOT"
              + " NULL, identifier TEXT UNIQUE, description TEXT DEFAULT '', last_change DATETIME,"
              + " min_x DOUBLE, min_y DOUBLE, max_x DOUBLE, max_y DOUBLE, srs_id INTEGER)");
      s.execute(
          "CREATE TABLE gpkg_geometry_columns (table_name TEXT NOT NULL, column_name TEXT NOT"
              + " NULL, geometry_type_name TEXT NOT NULL, srs_id INTEGER NOT NULL, z TINYINT NOT"
              + " NULL, m TINYINT NOT NULL, CONSTRAINT pk_geom_cols PRIMARY KEY (table_name,"
              + " column_name))");
      for (String statement : sql) {
        s.execute(statement);
      }
    }
    return file;
  }

  /**
   * A GeoPackage with one features table {@code buildings} (geometry column {@code geom}).
   *
   * @param file the new file
   * @param columns the further column definitions, e.g. {@code height REAL, name TEXT}
   * @param inserts {@code INSERT} statements
   * @return the file
   */
  static Path buildings(Path file, String columns, String... inserts) throws SQLException {
    String[] sql = new String[inserts.length + 3];
    sql[0] =
        "CREATE TABLE buildings (fid INTEGER PRIMARY KEY AUTOINCREMENT, geom BLOB, "
            + columns
            + ")";
    sql[1] = "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('buildings', 'features')";
    sql[2] = "INSERT INTO gpkg_geometry_columns VALUES ('buildings', 'geom', 'POINT', 4326, 0, 0)";
    System.arraycopy(inserts, 0, sql, 3, inserts.length);
    return create(file, APPLICATION_ID, sql);
  }
}
