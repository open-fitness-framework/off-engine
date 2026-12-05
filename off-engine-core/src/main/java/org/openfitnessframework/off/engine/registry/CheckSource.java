package org.openfitnessframework.off.engine.registry;

import org.jspecify.annotations.Nullable;

/**
 * Where a registered check comes from: built in, or a plug-in JAR of the plug-in directory.
 *
 * @param jarFileName the file name of the plug-in JAR, or {@code null} for a built-in check
 */
public record CheckSource(@Nullable String jarFileName) {

  /** The source of built-in checks. */
  public static final CheckSource BUILT_IN = new CheckSource(null);

  /**
   * The source of a check from a plug-in JAR.
   *
   * @param jarFileName the file name of the JAR (without directory)
   * @return the source
   */
  public static CheckSource plugin(String jarFileName) {
    return new CheckSource(jarFileName);
  }

  /**
   * Whether the check is built in.
   *
   * @return {@code true} for a built-in check
   */
  public boolean isBuiltIn() {
    return jarFileName == null;
  }

  /**
   * A short description for output and problems.
   *
   * @return {@code built-in} or {@code plug-in <jar file name>}
   */
  @Override
  public String toString() {
    return jarFileName == null ? "built-in" : "plug-in " + jarFileName;
  }
}
