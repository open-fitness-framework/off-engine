package org.openfitnessframework.off.engine.binding.internal;

import org.jspecify.annotations.Nullable;

/**
 * The path rules of manifest format v1: relative, {@code /} as separator, no leading or trailing
 * {@code /}, no empty, {@code .} or {@code ..} segments. Names are compared exactly, without
 * Unicode normalisation.
 */
public final class PathRules {

  private PathRules() {}

  /**
   * Checks a manifest path.
   *
   * @param path the path
   * @return {@code null} if the path follows the rules, otherwise a description of the problem
   */
  public static @Nullable String problem(String path) {
    if (path.isEmpty()) {
      return "path must not be empty";
    }
    if (path.startsWith("/")) {
      return "path must be relative (no leading \"/\")";
    }
    if (path.endsWith("/")) {
      return "path must not end with \"/\"";
    }
    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty()) {
        return "path must not contain empty segments";
      }
      if (segment.equals(".") || segment.equals("..")) {
        return "path must not contain \".\" or \"..\" segments";
      }
    }
    return null;
  }
}
