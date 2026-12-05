package org.openfitnessframework.off.engine.checks.schema.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.engine.checks.input.internal.DatasetReader;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns the current record of a dataset into the JSON object that is validated (PROJ-9 AC-20,
 * AC-21): one property per column, a missing value (SQL {@code NULL}, empty CSV field) is absent,
 * geometry and binary values are left out.
 *
 * <ul>
 *   <li>GeoPackage: {@code INTEGER} → integer, {@code REAL} → number, {@code TEXT} → string; a
 *       {@code REAL} NaN or infinity is a {@code type} error of the record and the property is
 *       absent.
 *   <li>CSV: every field is a string, except where the root schema's {@code
 *       properties.<column>.type} names {@code integer} or {@code number} and the text has JSON
 *       number syntax (then a number), or names {@code boolean} and the text is {@code true} or
 *       {@code false} (then a boolean). Any other text stays a string, so the schema reports it.
 * </ul>
 */
public final class RecordConverter {

  /** JSON number syntax (RFC 8259): no {@code +}, no leading zeros, no bare {@code .}. */
  private static final Pattern JSON_NUMBER =
      Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

  /** Longer numbers are not converted (off-core's JSON number length limit). */
  private static final int MAX_NUMBER_LENGTH = 1000;

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  /**
   * An error found while converting, before validation.
   *
   * @param pointer the JSON Pointer of the property
   * @param keyword the schema keyword the error counts as ({@code type})
   */
  public record ConversionError(String pointer, String keyword) {}

  private final List<String> columns;
  private final String[] pointers;
  private final Map<String, Set<String>> declaredTypes;
  private final boolean textual;

  /**
   * Creates the converter for a dataset.
   *
   * @param columns the column names
   * @param declaredTypes the convertible types declared per property
   * @param textual {@code true} for CSV (every value is text and may be converted)
   */
  public RecordConverter(
      List<String> columns, Map<String, Set<String>> declaredTypes, boolean textual) {
    this.columns = List.copyOf(columns);
    this.pointers = new String[columns.size()];
    for (int i = 0; i < columns.size(); i++) {
      pointers[i] = JsonPointer.append("", columns.get(i));
    }
    this.declaredTypes = Map.copyOf(declaredTypes);
    this.textual = textual;
  }

  /**
   * The JSON Pointer of a column.
   *
   * @param column the index
   * @return e.g. {@code /height}
   */
  public String pointer(int column) {
    return pointers[column];
  }

  /**
   * Converts the current record.
   *
   * @param reader the reader, positioned on a record
   * @param errors receives conversion errors (non-finite numbers)
   * @return the JSON object
   */
  public ObjectNode convert(DatasetReader reader, List<ConversionError> errors) {
    ObjectNode object = NODES.objectNode();
    for (int i = 0; i < columns.size(); i++) {
      String name = columns.get(i);
      switch (reader.value(i)) {
        case null -> {}
        case String text -> {
          if (textual) {
            object.put(name, text);
            convertText(object, name, text);
          } else {
            object.put(name, text);
          }
        }
        case Long number -> object.put(name, number.longValue());
        case Double number -> {
          if (Double.isFinite(number)) {
            object.put(name, number.doubleValue());
          } else {
            errors.add(new ConversionError(pointers[i], "type"));
          }
        }
        default -> {} // geometry or binary: left out
      }
    }
    return object;
  }

  private void convertText(ObjectNode object, String name, String text) {
    Set<String> types = declaredTypes.get(name);
    if (types == null) {
      return;
    }
    if ((types.contains("integer") || types.contains("number"))
        && text.length() <= MAX_NUMBER_LENGTH
        && JSON_NUMBER.matcher(text).matches()) {
      if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
        object.put(name, new BigInteger(text));
      } else {
        object.put(name, new BigDecimal(text));
      }
    } else if (types.contains("boolean") && (text.equals("true") || text.equals("false"))) {
      object.put(name, Boolean.parseBoolean(text));
    }
  }
}
