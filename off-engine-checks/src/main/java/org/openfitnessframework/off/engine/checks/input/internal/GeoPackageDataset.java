package org.openfitnessframework.off.engine.checks.input.internal;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.checks.CheckLimitation;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteLimits;
import org.sqlite.SQLiteOpenMode;

/**
 * A GeoPackage read through sqlite-jdbc (PROJ-9 AC-5, AC-25).
 *
 * <p>The file is opened read-only and immutable, with extension loading off (the sqlite-jdbc
 * default, never switched on here), no attached databases allowed, {@code trusted_schema} off and
 * {@code query_only} on: SQL stored in the file cannot load code, attach or write anything. The
 * dataset is the single table with {@code data_type} {@code features} or {@code attributes} in
 * {@code gpkg_contents}; it must be a table (not a view). Records are read in {@code rowid} order;
 * the geometry column (from {@code gpkg_geometry_columns}) and columns declared {@code BLOB} are
 * only tested for {@code NULL}, and a binary value in any other column is replaced by an empty blob
 * inside SQLite: binary content is never read into memory.
 */
final class GeoPackageDataset implements DatasetReader {

  private final Connection connection;
  private final Statement statement;
  private final ResultSet rows;
  private final List<String> columns;
  private final boolean[] opaque;

  private GeoPackageDataset(
      Connection connection,
      Statement statement,
      ResultSet rows,
      List<String> columns,
      boolean[] opaque) {
    this.connection = connection;
    this.statement = statement;
    this.rows = rows;
    this.columns = columns;
    this.opaque = opaque;
  }

  static Opened open(Path file) throws UnreadableDatasetException {
    Connection connection = connect(file);
    try {
      String table = datasetTable(connection);
      if (table == null) {
        close(connection);
        return new Opened.Refused(CheckLimitation.AMBIGUOUS_DATASET);
      }
      if (!isTable(connection, table)) {
        throw new UnreadableDatasetException("the GeoPackage dataset is not a table");
      }
      Set<String> geometry = geometryColumns(connection, table);
      List<String> columns = new ArrayList<>();
      List<Boolean> opaqueColumns = new ArrayList<>();
      try (PreparedStatement info =
          connection.prepareStatement("SELECT name, type FROM pragma_table_info(?) ORDER BY cid")) {
        info.setString(1, table);
        try (ResultSet rs = info.executeQuery()) {
          while (rs.next()) {
            String name = rs.getString(1);
            String type = rs.getString(2);
            columns.add(name);
            opaqueColumns.add(
                geometry.contains(name)
                    || (type != null && type.strip().toUpperCase(Locale.ROOT).equals("BLOB")));
          }
        }
      }
      if (columns.isEmpty() || new HashSet<>(columns).size() != columns.size()) {
        throw new UnreadableDatasetException("the GeoPackage table has no or duplicate columns");
      }
      StringBuilder sql = new StringBuilder("SELECT rowid");
      boolean[] opaque = new boolean[columns.size()];
      for (int i = 0; i < columns.size(); i++) {
        opaque[i] = opaqueColumns.get(i);
        String quoted = quote(columns.get(i));
        // binary values are never read: a blob in any column arrives as an empty blob
        sql.append(", ")
            .append(
                opaque[i]
                    ? "(" + quoted + " IS NULL)"
                    : "CASE typeof(" + quoted + ") WHEN 'blob' THEN x'' ELSE " + quoted + " END");
      }
      sql.append(" FROM ").append(quote(table)).append(" ORDER BY rowid");
      Statement statement = connection.createStatement();
      try {
        ResultSet rows = statement.executeQuery(sql.toString());
        return new Opened.Ready(
            new GeoPackageDataset(connection, statement, rows, List.copyOf(columns), opaque));
      } catch (SQLException e) {
        statement.close();
        throw e;
      }
    } catch (SQLException | RuntimeException e) {
      close(connection);
      throw new UnreadableDatasetException("the GeoPackage cannot be read");
    } catch (UnreadableDatasetException e) {
      close(connection);
      throw e;
    }
  }

  /** Opens the database read-only, immutable, without extensions and without attachments. */
  static Connection connect(Path file) throws UnreadableDatasetException {
    SQLiteConfig config = new SQLiteConfig();
    config.setReadOnly(true);
    config.setOpenMode(SQLiteOpenMode.OPEN_URI);
    Connection connection;
    try {
      connection = config.createConnection("jdbc:sqlite:" + fileUri(file));
    } catch (SQLException | RuntimeException e) {
      throw new UnreadableDatasetException("the GeoPackage cannot be opened");
    }
    try {
      connection.unwrap(SQLiteConnection.class).setLimit(SQLiteLimits.SQLITE_LIMIT_ATTACHED, 0);
      try (Statement pragma = connection.createStatement()) {
        pragma.execute("PRAGMA trusted_schema = OFF");
        pragma.execute("PRAGMA query_only = ON");
      }
      return connection;
    } catch (SQLException | RuntimeException e) {
      close(connection);
      throw new UnreadableDatasetException("the GeoPackage cannot be opened");
    }
  }

  /**
   * An SQLite URI filename for the absolute path, opened read-only and immutable (the snapshot does
   * not change while it is checked), percent-encoded so that no part of the path is read as a
   * parameter.
   */
  static String fileUri(Path file) {
    byte[] path =
        file.toAbsolutePath()
            .normalize()
            .toString()
            .replace('\\', '/')
            .getBytes(StandardCharsets.UTF_8);
    StringBuilder uri = new StringBuilder("file:");
    if (path.length == 0 || path[0] != '/') {
      uri.append('/');
    }
    for (byte b : path) {
      int c = b & 0xFF;
      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || c == '-'
          || c == '.'
          || c == '_'
          || c == '~'
          || c == '/'
          || c == ':') {
        uri.append((char) c);
      } else {
        uri.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)));
        uri.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
      }
    }
    return uri.append("?mode=ro&immutable=1").toString();
  }

  /** The single features/attributes table, or {@code null} for none or several. */
  private static @Nullable String datasetTable(Connection connection) throws SQLException {
    try (Statement s = connection.createStatement();
        ResultSet exists =
            s.executeQuery(
                "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name ="
                    + " 'gpkg_contents'")) {
      if (!exists.next() || exists.getInt(1) == 0) {
        return null;
      }
    }
    List<String> tables = new ArrayList<>();
    try (Statement s = connection.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT table_name FROM gpkg_contents WHERE data_type IN ('features',"
                    + " 'attributes')")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    return tables.size() == 1 ? tables.get(0) : null;
  }

  private static boolean isTable(Connection connection, String table) throws SQLException {
    try (PreparedStatement s =
        connection.prepareStatement(
            "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = ?")) {
      s.setString(1, table);
      try (ResultSet rs = s.executeQuery()) {
        return rs.next() && rs.getInt(1) == 1;
      }
    }
  }

  private static Set<String> geometryColumns(Connection connection, String table)
      throws SQLException {
    Set<String> names = new HashSet<>();
    if (!isTable(connection, "gpkg_geometry_columns")) {
      return names;
    }
    try (PreparedStatement s =
        connection.prepareStatement(
            "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ?")) {
      s.setString(1, table);
      try (ResultSet rs = s.executeQuery()) {
        while (rs.next()) {
          String name = rs.getString(1);
          if (name != null) {
            names.add(name);
          }
        }
      }
    }
    return names;
  }

  private static String quote(String identifier) {
    return '"' + identifier.replace("\"", "\"\"") + '"';
  }

  @Override
  public List<String> columns() {
    return columns;
  }

  @Override
  public boolean textual() {
    return false;
  }

  @Override
  public boolean next() throws UnreadableDatasetException {
    try {
      return rows.next();
    } catch (SQLException | RuntimeException e) {
      throw new UnreadableDatasetException("the GeoPackage cannot be read");
    }
  }

  @Override
  public long position() {
    try {
      return rows.getLong(1);
    } catch (SQLException e) {
      throw new IllegalStateException("no current record", e);
    }
  }

  @Override
  public @Nullable Object value(int column) {
    Object value;
    try {
      value = rows.getObject(column + 2);
    } catch (SQLException e) {
      throw new IllegalStateException("no current record", e);
    }
    if (opaque[column]) {
      return value instanceof Number n && n.intValue() == 1 ? null : Opaque.PRESENT;
    }
    return switch (value) {
      case null -> null;
      case Integer i -> (long) i;
      case Long l -> l;
      case Double d -> d;
      case Float f -> (double) f;
      case String s -> s;
      default -> Opaque.PRESENT; // binary value
    };
  }

  @Override
  public void close() {
    try {
      rows.close();
      statement.close();
    } catch (SQLException e) {
      // read-only; nothing to keep
    }
    close(connection);
  }

  private static void close(Connection connection) {
    try {
      connection.close();
    } catch (SQLException e) {
      // read-only; nothing to keep
    }
  }
}
