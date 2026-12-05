package org.openfitnessframework.off.engine.checks.schema.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;

/**
 * The value-free evidence of a schema conformity run (PROJ-9 AC-23): the number of records, of
 * invalid records and of errors, and the first {@value #MAX_ERRORS} errors with record position,
 * JSON Pointer and schema keyword. It never holds a value, a validator message or a schema excerpt.
 * Written as JCS (sorted members, no whitespace).
 */
public final class ValidationLog {

  /** The largest number of errors listed. */
  public static final int MAX_ERRORS = 1000;

  private final List<JsonValue> errors = new ArrayList<>();
  private long records;
  private long invalidRecords;
  private long errorCount;

  /** An empty log. */
  public ValidationLog() {}

  /**
   * Counts one record.
   *
   * @param valid whether the record had no error
   */
  public void record(boolean valid) {
    records++;
    if (!valid) {
      invalidRecords++;
    }
  }

  /**
   * Adds an error; only the first {@value #MAX_ERRORS} are listed, all are counted.
   *
   * @param position the record position
   * @param pointer the JSON Pointer into the record (a column, or the record itself)
   * @param keyword the failing schema keyword
   */
  public void error(long position, String pointer, String keyword) {
    errorCount++;
    if (errors.size() < MAX_ERRORS) {
      Map<String, JsonValue> error = new LinkedHashMap<>();
      error.put("record", number(position));
      error.put("pointer", new JsonString(pointer));
      error.put("keyword", new JsonString(keyword));
      errors.add(new JsonObject(error));
    }
  }

  /**
   * The number of records counted.
   *
   * @return the number
   */
  public long records() {
    return records;
  }

  /**
   * The number of invalid records.
   *
   * @return the number
   */
  public long invalidRecords() {
    return invalidRecords;
  }

  /**
   * The log as JCS bytes.
   *
   * @return the bytes
   */
  public byte[] toBytes() {
    Map<String, JsonValue> root = new LinkedHashMap<>();
    root.put("records", number(records));
    root.put("invalidRecords", number(invalidRecords));
    root.put("errorCount", number(errorCount));
    root.put("truncated", errorCount > errors.size() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    root.put("errors", new JsonArray(errors));
    Validation<byte[]> bytes = Jcs.write(new JsonObject(root));
    if (!bytes.isValid()) {
      throw new IllegalStateException(
          "the validation log cannot be written: " + bytes.violations());
    }
    return bytes.value();
  }

  private static JsonNumber number(long value) {
    return new JsonNumber(Long.toString(value));
  }
}
