package org.openfitnessframework.off.engine.report;

/**
 * How the binding a report names came about (PROJ-12 AC-4).
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4</a>
 */
public enum BindingOrigin {
  /** The order gave a binding and the data was verified against it before any check ran. */
  VERIFIED("verified"),
  /** The order gave only the three ids; the engine bound the local data. */
  COMPUTED("computed"),
  /** The order gave only the three ids; the engine bound exactly the downloaded bytes. */
  COMPUTED_FROM_DOWNLOAD("computed-from-download");

  private final String label;

  BindingOrigin(String label) {
    this.label = label;
  }

  /**
   * The name used in machine-readable output.
   *
   * @return {@code verified}, {@code computed} or {@code computed-from-download}
   */
  public String label() {
    return label;
  }
}
