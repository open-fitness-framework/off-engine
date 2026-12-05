package org.openfitnessframework.off.engine.checks;

/**
 * The limitation codes of the OFE's built-in checks (PROJ-9). A record that carries one of them has
 * a limitation line {@code <CODE>: <short English text>}; the line never contains attribute values,
 * file paths or schema contents.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §7.2, §7.3</a>
 */
public enum CheckLimitation {
  /**
   * The snapshot is a directory ({@code manifest}); the checks read single-file ({@code content})
   * snapshots only. The record is {@code earl:untested} or {@code executionStatus: notExecuted}.
   */
  UNSUPPORTED_SNAPSHOT("the snapshot is a directory; this check reads single-file snapshots only"),
  /**
   * The file is neither a GeoPackage nor UTF-8 text. The record is {@code earl:untested} or {@code
   * executionStatus: notExecuted}.
   */
  UNSUPPORTED_FORMAT("the file is neither a GeoPackage nor UTF-8 text (CSV)"),
  /**
   * The GeoPackage has no or more than one table with {@code data_type} {@code features} or {@code
   * attributes} in {@code gpkg_contents}. The record is {@code earl:untested} or {@code
   * executionStatus: notExecuted}.
   */
  AMBIGUOUS_DATASET(
      "the GeoPackage does not have exactly one features or attributes table in gpkg_contents"),
  /**
   * The file was detected as CSV or GeoPackage but cannot be read as one. The record is {@code
   * earl:cantTell} with reason {@code EXECUTION_ERROR} or {@code executionStatus: error}.
   */
  UNREADABLE_DATASET("the file cannot be read as a CSV file or GeoPackage"),
  /**
   * The {@code attribute} parameter names no column of the dataset. The record is {@code
   * executionStatus: error}.
   */
  ATTRIBUTE_NOT_FOUND("the attribute is not a column of the dataset"),
  /**
   * The {@code schema} is not in the configured artifact directories, does not match its digest or
   * exceeds the size limit. The record is {@code earl:cantTell} with reason {@code
   * EXECUTION_ERROR}.
   */
  SCHEMA_NOT_AVAILABLE("the pinned schema is not available in the artifact directories"),
  /**
   * The schema is not a valid JSON Schema 2020-12 document in JSON. The record is {@code
   * earl:cantTell} with reason {@code EXECUTION_ERROR}.
   */
  SCHEMA_INVALID("the pinned schema is not a valid JSON Schema 2020-12 document in JSON"),
  /**
   * The schema references another document ({@code $ref} to a remote resource). The record is
   * {@code earl:cantTell} with reason {@code INCONCLUSIVE}.
   */
  SCHEMA_REF_UNRESOLVED("the pinned schema references another document; remote $ref is off"),
  /**
   * The schema needs something the validator does not implement: another dialect in {@code
   * $schema}, a required vocabulary outside 2020-12, or a regular expression it cannot compile. The
   * record is {@code earl:cantTell} with reason {@code INCONCLUSIVE}.
   */
  SCHEMA_UNSUPPORTED("the pinned schema uses a feature the validator does not support");

  private final String text;

  CheckLimitation(String text) {
    this.text = text;
  }

  /**
   * The limitation line of a record: the code and a short English text.
   *
   * @return e.g. {@code UNSUPPORTED_FORMAT: the file is neither a GeoPackage nor UTF-8 text (CSV)}
   */
  public String line() {
    return name() + ": " + text;
  }
}
