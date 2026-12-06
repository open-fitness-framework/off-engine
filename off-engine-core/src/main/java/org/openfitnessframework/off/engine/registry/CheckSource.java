package org.openfitnessframework.off.engine.registry;

import org.jspecify.annotations.Nullable;

/**
 * Where a registered check comes from: built in, a plug-in JAR of the plug-in directory, or an
 * external check directory (PROJ-11).
 *
 * @param jarFileName the file name of the plug-in JAR, or {@code null}
 * @param externalDirectory the directory of an external check, or {@code null}
 */
public record CheckSource(@Nullable String jarFileName, @Nullable String externalDirectory) {

  /** The source of built-in checks. */
  public static final CheckSource BUILT_IN = new CheckSource(null, null);

  /**
   * Checks that at most one of the two is set.
   *
   * @throws IllegalArgumentException if both are set
   */
  public CheckSource {
    if (jarFileName != null && externalDirectory != null) {
      throw new IllegalArgumentException("a check is either from a plug-in JAR or external");
    }
  }

  /**
   * The source of a built-in check ({@code null}) or a check from a plug-in JAR.
   *
   * @param jarFileName the file name of the JAR, or {@code null} for built-in
   */
  public CheckSource(@Nullable String jarFileName) {
    this(jarFileName, null);
  }

  /**
   * The source of a check from a plug-in JAR.
   *
   * @param jarFileName the file name of the JAR (without directory)
   * @return the source
   */
  public static CheckSource plugin(String jarFileName) {
    return new CheckSource(jarFileName, null);
  }

  /**
   * The source of an external check.
   *
   * @param directory the check directory
   * @return the source
   */
  public static CheckSource external(String directory) {
    return new CheckSource(null, directory);
  }

  /**
   * Whether the check is built in.
   *
   * @return {@code true} for a built-in check
   */
  public boolean isBuiltIn() {
    return jarFileName == null && externalDirectory == null;
  }

  /**
   * Whether the check is an external check (PROJ-11).
   *
   * @return {@code true} for an external check
   */
  public boolean isExternal() {
    return externalDirectory != null;
  }

  /**
   * A short description for output and problems.
   *
   * @return {@code built-in}, {@code plug-in <jar file name>} or {@code external: <directory>}
   */
  @Override
  public String toString() {
    if (externalDirectory != null) {
      return "external: " + externalDirectory;
    }
    return jarFileName == null ? "built-in" : "plug-in " + jarFileName;
  }
}
