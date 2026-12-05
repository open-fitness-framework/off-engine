package org.openfitnessframework.off.engine.checks.input.internal;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Reads the records of one dataset, one at a time (streaming). Not thread-safe.
 *
 * <p>A value is {@code null} (missing: SQL {@code NULL} or an empty CSV field), a {@link String}, a
 * {@link Long} (GeoPackage {@code INTEGER}), a {@link Double} (GeoPackage {@code REAL}) or {@link
 * Opaque#PRESENT} (geometry or binary value, not read).
 */
public interface DatasetReader extends AutoCloseable {

  /**
   * The column names in dataset order: the CSV header or the GeoPackage table's columns.
   *
   * @return the names, unique
   */
  List<String> columns();

  /**
   * Whether every value is text that a schema may convert (CSV), rather than typed by the file
   * (GeoPackage).
   *
   * @return {@code true} for CSV
   */
  boolean textual();

  /**
   * Moves to the next record.
   *
   * @return {@code false} at the end of the dataset
   * @throws UnreadableDatasetException if the data cannot be read
   */
  boolean next() throws UnreadableDatasetException;

  /**
   * The position of the current record: the CSV data row number starting at 1, or the GeoPackage
   * {@code rowid}.
   *
   * @return the position
   */
  long position();

  /**
   * A value of the current record.
   *
   * @param column the index in {@link #columns()}
   * @return the value, or {@code null} if it is missing
   */
  @Nullable Object value(int column);

  /** Releases the file. */
  @Override
  void close();
}
