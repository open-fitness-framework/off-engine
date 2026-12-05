package org.openfitnessframework.off.engine.execution.internal;

import java.util.Collection;
import java.util.TreeSet;
import org.openfitnessframework.off.engine.OfeCode;

/** The fixed limitation lines of replaced records: the code and a short English text only. */
public final class Limitations {

  private Limitations() {}

  /**
   * The limitation line for a code.
   *
   * @param code {@code CHECK_FAILED}, {@code CHECK_TIMEOUT}, {@code CHECK_OUTPUT_INVALID} or {@code
   *     NO_CHECK}
   * @param violationCodes for {@code CHECK_OUTPUT_INVALID} the violation codes (sorted and
   *     de-duplicated in the line); ignored otherwise
   * @return the line
   * @throws IllegalArgumentException for another code
   */
  public static String line(OfeCode code, Collection<String> violationCodes) {
    return switch (code) {
      case CHECK_FAILED -> "CHECK_FAILED: the check failed without returning a result";
      case CHECK_TIMEOUT -> "CHECK_TIMEOUT: the check did not finish before its deadline";
      case CHECK_OUTPUT_INVALID ->
          "CHECK_OUTPUT_INVALID: the check returned an invalid result ("
              + String.join(", ", new TreeSet<>(violationCodes))
              + ")";
      case NO_CHECK -> "NO_CHECK: no check is registered for this definition";
      default -> throw new IllegalArgumentException("not a limitation code: " + code);
    };
  }
}
