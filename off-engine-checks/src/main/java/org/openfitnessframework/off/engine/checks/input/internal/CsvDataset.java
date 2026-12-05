package org.openfitnessframework.off.engine.checks.input.internal;

import de.siegmar.fastcsv.reader.CommentStrategy;
import de.siegmar.fastcsv.reader.CsvParseException;
import de.siegmar.fastcsv.reader.CsvReader;
import de.siegmar.fastcsv.reader.CsvRecord;
import de.siegmar.fastcsv.reader.FieldMismatchStrategy;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A CSV file read by RFC 4180 (PROJ-9 AC-4): UTF-8, an optional byte order mark, comma as
 * separator, double quotes, a mandatory header row. Empty lines are not skipped: an empty line is a
 * row with one empty field (only the line break at the end of the file starts no new row, RFC 4180
 * section 2.2), so it is a record of a one-column file and an unreadable row otherwise. An empty
 * first line is no header row. Duplicate header names, a row with more or fewer fields than the
 * header, broken quoting or an oversized field make the file unreadable. Every field is text; an
 * empty field is missing.
 */
final class CsvDataset implements DatasetReader {

  private static final char BOM = '﻿';

  private final CsvReader<CsvRecord> csv;
  private final Iterator<CsvRecord> records;
  private final List<String> columns;
  private @Nullable CsvRecord current;
  private long position;

  private CsvDataset(CsvReader<CsvRecord> csv, Iterator<CsvRecord> records, List<String> columns) {
    this.csv = csv;
    this.records = records;
    this.columns = columns;
  }

  static CsvDataset open(Path file) throws UnreadableDatasetException {
    CsvReader<CsvRecord> csv;
    try {
      Reader reader =
          new BufferedReader(
              new InputStreamReader(
                  Files.newInputStream(file),
                  StandardCharsets.UTF_8
                      .newDecoder()
                      .onMalformedInput(CodingErrorAction.REPORT)
                      .onUnmappableCharacter(CodingErrorAction.REPORT)));
      csv =
          CsvReader.builder()
              .fieldSeparator(',')
              .quoteCharacter('"')
              .commentStrategy(CommentStrategy.NONE)
              .skipEmptyLines(false)
              .extraFieldStrategy(FieldMismatchStrategy.STRICT)
              .missingFieldStrategy(FieldMismatchStrategy.STRICT)
              .allowUnclosedQuote(false)
              .trimWhitespacesAroundQuotes(false)
              .ofCsvRecord(withoutBom(reader));
    } catch (IOException | UncheckedIOException e) {
      throw new UnreadableDatasetException("the CSV file cannot be read");
    }
    try {
      Iterator<CsvRecord> records = csv.iterator();
      CsvRecord header = nextRecord(records);
      if (header == null || isEmptyLine(header)) {
        throw new UnreadableDatasetException("the CSV file has no header row");
      }
      List<String> columns = List.copyOf(header.getFields());
      Set<String> seen = new HashSet<>();
      for (String column : columns) {
        if (!seen.add(column)) {
          throw new UnreadableDatasetException("the CSV header names a column more than once");
        }
      }
      return new CsvDataset(csv, records, columns);
    } catch (UnreadableDatasetException e) {
      closeQuietly(csv);
      throw e;
    }
  }

  /** An empty line (or a lone empty quoted field): one field, empty. */
  private static boolean isEmptyLine(CsvRecord header) {
    return header.getFieldCount() == 1 && header.getField(0).isEmpty();
  }

  private static Reader withoutBom(Reader reader) throws IOException {
    PushbackReader pushback = new PushbackReader(reader, 1);
    int first = pushback.read();
    if (first >= 0 && first != BOM) {
      pushback.unread(first);
    }
    return pushback;
  }

  private static @Nullable CsvRecord nextRecord(Iterator<CsvRecord> records)
      throws UnreadableDatasetException {
    try {
      return records.hasNext() ? records.next() : null;
    } catch (CsvParseException | UncheckedIOException | NoSuchElementException e) {
      throw new UnreadableDatasetException(
          "the CSV file is malformed (quoting, field count or field size)");
    }
  }

  @Override
  public List<String> columns() {
    return columns;
  }

  @Override
  public boolean textual() {
    return true;
  }

  @Override
  public boolean next() throws UnreadableDatasetException {
    CsvRecord record = nextRecord(records);
    current = record;
    if (record == null) {
      return false;
    }
    // FastCSV exempts empty lines from its field count check; an empty line is one empty field
    if (record.getFieldCount() != columns.size()) {
      current = null;
      throw new UnreadableDatasetException(
          "the CSV file is malformed (quoting, field count or field size)");
    }
    position++;
    return true;
  }

  @Override
  public long position() {
    return position;
  }

  @Override
  public @Nullable Object value(int column) {
    CsvRecord record = current;
    if (record == null) {
      throw new IllegalStateException("no current record");
    }
    String field = record.getField(column);
    return field.isEmpty() ? null : field;
  }

  @Override
  public void close() {
    closeQuietly(csv);
  }

  private static void closeQuietly(CsvReader<CsvRecord> csv) {
    try {
      csv.close();
    } catch (IOException | UncheckedIOException e) {
      // nothing was written; the file handle is released by the reader
    }
  }
}
