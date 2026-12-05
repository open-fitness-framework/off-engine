package org.openfitnessframework.off.engine.checks.completeness.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** The completeness value (PROJ-9 AC-13): present / eligible, truncated to 12 decimal places. */
public final class Ratio {

  /** Decimal places of the value. */
  public static final int SCALE = 12;

  private Ratio() {}

  /**
   * The truncated ratio.
   *
   * @param present the numerator, 0 … {@code eligible}
   * @param eligible the denominator, at least 1
   * @return the value, truncated downward to 12 decimal places
   */
  public static BigDecimal of(BigInteger present, BigInteger eligible) {
    if (eligible.signum() <= 0 || present.signum() < 0 || present.compareTo(eligible) > 0) {
      throw new IllegalArgumentException("not a valid ratio");
    }
    return new BigDecimal(present).divide(new BigDecimal(eligible), SCALE, RoundingMode.DOWN);
  }

  /**
   * The value as a decimal string without trailing zeros, e.g. {@code 0.987}, {@code 1}, {@code 0}.
   *
   * @param present the numerator
   * @param eligible the denominator, at least 1
   * @return the string
   */
  public static String text(long present, long eligible) {
    BigDecimal value = of(BigInteger.valueOf(present), BigInteger.valueOf(eligible));
    return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
  }
}
