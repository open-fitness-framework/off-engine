package org.openfitnessframework.off.engine.e2e.appendixa;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Generates the Appendix A buildings dataset (PROJ-10 AC-1) deterministically from a fixed seed:
 * 1,000 buildings, 987 with a {@code height} and 13 without, as a GeoPackage with one features
 * table and as a CSV file with the same rows and attribute columns. Also writes the derived
 * fixtures (the two re-pinned profiles, the artifact index and the digest list).
 *
 * <p>Run through {@code scripts/generate-appendix-a-fixtures}; {@code FixturesTest} runs it into a
 * temporary folder and compares the result with the committed files.
 */
public final class BuildingsGenerator {

  /** The fixed seed. */
  public static final long SEED = 20261101L;

  /** Number of buildings. */
  public static final int BUILDINGS = 1000;

  /** Number of buildings without a height. */
  public static final int WITHOUT_HEIGHT = 13;

  /** The features table. */
  public static final String TABLE = "buildings";

  static final String[] USES = {"residential", "commercial", "industrial", "public"};

  /** Fixed time for {@code gpkg_contents.last_change}, so the content never depends on "now". */
  static final String LAST_CHANGE = "2026-11-01T00:00:00.000Z";

  private static final int WGS84 = 4326;

  /** One building. */
  public record Building(
      int fid,
      double x,
      double y,
      String buildingId,
      String use,
      int storeys,
      @Nullable String height) {}

  private BuildingsGenerator() {}

  /**
   * Generates every fixture into a folder.
   *
   * @param args the output folder (default: the committed fixture folder)
   * @throws Exception if writing fails
   */
  public static void main(String[] args) throws Exception {
    Path out = Path.of(args.length > 0 ? args[0] : AppendixAFixtures.SOURCE_DIR);
    writeAll(out);
    System.err.println("generated the Appendix A fixtures in " + out);
  }

  /**
   * Writes the dataset files and the derived fixtures. The schema must already be in the folder
   * unless it is the committed one; it is copied from the classpath if missing.
   *
   * @param out the folder
   * @throws IOException if writing fails
   * @throws SQLException if the GeoPackage cannot be written
   */
  public static void writeAll(Path out) throws IOException, SQLException {
    Files.createDirectories(out);
    List<Building> buildings = buildings();
    Path gpkg = out.resolve(AppendixAFixtures.GPKG);
    Files.deleteIfExists(gpkg);
    writeGeoPackage(gpkg, buildings);
    Files.write(out.resolve(AppendixAFixtures.CSV), csv(buildings));
    Path schemaFile = out.resolve(AppendixAFixtures.SCHEMA);
    if (!Files.exists(schemaFile)) {
      Files.write(schemaFile, AppendixAFixtures.resource(AppendixAFixtures.SCHEMA));
    }
    byte[] schema = Files.readAllBytes(schemaFile);
    byte[] loose = AppendixAFixtures.profile(schema, false);
    byte[] strict = AppendixAFixtures.profile(schema, true);
    Files.write(out.resolve(AppendixAFixtures.PROFILE_098), loose);
    Files.write(out.resolve(AppendixAFixtures.PROFILE_0995), strict);
    Files.write(
        out.resolve(AppendixAFixtures.INDEX), AppendixAFixtures.index(schema, loose, strict));
    Files.writeString(
        out.resolve(AppendixAFixtures.DIGESTS),
        AppendixAFixtures.digestList(out),
        StandardCharsets.UTF_8);
  }

  /**
   * The buildings, always the same for the fixed seed.
   *
   * @return the buildings in {@code fid} order
   */
  public static List<Building> buildings() {
    Random random = new Random(SEED);
    List<Integer> fids = new ArrayList<>();
    for (int fid = 1; fid <= BUILDINGS; fid++) {
      fids.add(fid);
    }
    Collections.shuffle(fids, random);
    Set<Integer> withoutHeight = new HashSet<>(fids.subList(0, WITHOUT_HEIGHT));
    List<Building> buildings = new ArrayList<>();
    for (int fid = 1; fid <= BUILDINGS; fid++) {
      // integer steps, so every coordinate and height has an exact short decimal form
      double x = 13_300_000 + random.nextInt(100_000);
      double y = 52_500_000 + random.nextInt(50_000);
      String use = USES[random.nextInt(USES.length)];
      int storeys = 1 + random.nextInt(12);
      int tenths = storeys * 30 + random.nextInt(30);
      String height = withoutHeight.contains(fid) ? null : (tenths / 10) + "." + (tenths % 10);
      buildings.add(
          new Building(
              fid,
              x / 1_000_000,
              y / 1_000_000,
              String.format(java.util.Locale.ROOT, "B-%04d", fid),
              use,
              storeys,
              height));
    }
    return buildings;
  }

  /**
   * The CSV file: RFC 4180, CRLF, a header row; a missing height is an empty field.
   *
   * @param buildings the buildings
   * @return the bytes (UTF-8)
   */
  public static byte[] csv(List<Building> buildings) {
    StringBuilder text = new StringBuilder("fid,buildingId,use,storeys,height\r\n");
    for (Building b : buildings) {
      text.append(b.fid())
          .append(',')
          .append(b.buildingId())
          .append(',')
          .append(b.use())
          .append(',')
          .append(b.storeys())
          .append(',')
          .append(b.height() == null ? "" : b.height())
          .append("\r\n");
    }
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Writes the GeoPackage: the required GeoPackage tables, one features table {@value #TABLE} with
   * a point geometry and the attribute columns.
   *
   * @param file the new file
   * @param buildings the buildings
   * @throws SQLException if writing fails
   */
  public static void writeGeoPackage(Path file, List<Building> buildings) throws SQLException {
    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        Statement sql = db.createStatement()) {
      sql.execute("PRAGMA application_id = 1196444487"); // 'GPKG'
      sql.execute("PRAGMA user_version = 10300");
      sql.execute(
          "CREATE TABLE gpkg_spatial_ref_sys (srs_name TEXT NOT NULL, srs_id INTEGER PRIMARY KEY,"
              + " organization TEXT NOT NULL, organization_coordsys_id INTEGER NOT NULL,"
              + " definition TEXT NOT NULL, description TEXT)");
      sql.execute(
          "INSERT INTO gpkg_spatial_ref_sys VALUES"
              + " ('Undefined cartesian SRS', -1, 'NONE', -1, 'undefined', NULL),"
              + " ('Undefined geographic SRS', 0, 'NONE', 0, 'undefined', NULL),"
              + " ('WGS 84 geodetic', 4326, 'EPSG', 4326, 'GEOGCS[\"WGS 84\",DATUM[\"WGS_1984\","
              + "SPHEROID[\"WGS 84\",6378137,298.257223563]],PRIMEM[\"Greenwich\",0],"
              + "UNIT[\"degree\",0.0174532925199433]]', NULL)");
      sql.execute(
          "CREATE TABLE gpkg_contents (table_name TEXT NOT NULL PRIMARY KEY, data_type TEXT NOT"
              + " NULL, identifier TEXT UNIQUE, description TEXT DEFAULT '', last_change DATETIME"
              + " NOT NULL, min_x DOUBLE, min_y DOUBLE, max_x DOUBLE, max_y DOUBLE, srs_id INTEGER,"
              + " CONSTRAINT fk_gc_r_srs_id FOREIGN KEY (srs_id) REFERENCES"
              + " gpkg_spatial_ref_sys(srs_id))");
      sql.execute(
          "CREATE TABLE gpkg_geometry_columns (table_name TEXT NOT NULL, column_name TEXT NOT NULL,"
              + " geometry_type_name TEXT NOT NULL, srs_id INTEGER NOT NULL, z TINYINT NOT NULL,"
              + " m TINYINT NOT NULL, CONSTRAINT pk_geom_cols PRIMARY KEY (table_name,"
              + " column_name), CONSTRAINT fk_gc_tn FOREIGN KEY (table_name) REFERENCES"
              + " gpkg_contents(table_name), CONSTRAINT fk_gc_srs FOREIGN KEY (srs_id) REFERENCES"
              + " gpkg_spatial_ref_sys (srs_id))");
      sql.execute(
          "CREATE TABLE "
              + TABLE
              + " (fid INTEGER PRIMARY KEY NOT NULL, geom POINT, buildingId TEXT NOT NULL,"
              + " use TEXT NOT NULL, storeys INTEGER NOT NULL, height REAL)");
      double minX = Double.MAX_VALUE;
      double minY = Double.MAX_VALUE;
      double maxX = -Double.MAX_VALUE;
      double maxY = -Double.MAX_VALUE;
      for (Building b : buildings) {
        minX = Math.min(minX, b.x());
        minY = Math.min(minY, b.y());
        maxX = Math.max(maxX, b.x());
        maxY = Math.max(maxY, b.y());
      }
      try (PreparedStatement contents =
          db.prepareStatement(
              "INSERT INTO gpkg_contents VALUES (?, 'features', ?, ?, ?, ?, ?, ?, ?, ?)")) {
        contents.setString(1, TABLE);
        contents.setString(2, TABLE);
        contents.setString(3, "Buildings of OFF 0.3 Appendix A (test fixture of PROJ-10)");
        contents.setString(4, LAST_CHANGE);
        contents.setDouble(5, minX);
        contents.setDouble(6, minY);
        contents.setDouble(7, maxX);
        contents.setDouble(8, maxY);
        contents.setInt(9, WGS84);
        contents.executeUpdate();
      }
      sql.execute(
          "INSERT INTO gpkg_geometry_columns VALUES ('"
              + TABLE
              + "', 'geom', 'POINT', 4326, 0, 0)");
      db.setAutoCommit(false);
      try (PreparedStatement insert =
          db.prepareStatement("INSERT INTO " + TABLE + " VALUES (?, ?, ?, ?, ?, ?)")) {
        for (Building b : buildings) {
          insert.setInt(1, b.fid());
          insert.setBytes(2, point(b.x(), b.y()));
          insert.setString(3, b.buildingId());
          insert.setString(4, b.use());
          insert.setInt(5, b.storeys());
          if (b.height() == null) {
            insert.setNull(6, Types.REAL);
          } else {
            insert.setDouble(6, Double.parseDouble(b.height()));
          }
          insert.addBatch();
        }
        insert.executeBatch();
      }
      db.commit();
    }
  }

  /** A GeoPackage binary point: header (little endian, no envelope, SRS 4326) plus WKB. */
  static byte[] point(double x, double y) {
    ByteBuffer buffer = ByteBuffer.allocate(8 + 21).order(ByteOrder.LITTLE_ENDIAN);
    buffer.put((byte) 'G').put((byte) 'P').put((byte) 0).put((byte) 0x01).putInt(WGS84);
    buffer.put((byte) 1).putInt(1).putDouble(x).putDouble(y);
    return buffer.array();
  }
}
