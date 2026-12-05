package org.openfitnessframework.off.engine.binding.internal;

import java.util.Comparator;

/**
 * Orders strings by their UTF-8 bytes, compared as unsigned bytes. For well-formed strings this is
 * the order of code points, which differs from {@link String#compareTo} (UTF-16 code units) for
 * characters above U+FFFF versus U+E000 … U+FFFF.
 */
public enum Utf8Order implements Comparator<String> {
  /** The only instance. */
  INSTANCE;

  @Override
  public int compare(String a, String b) {
    int i = 0;
    int j = 0;
    while (i < a.length() && j < b.length()) {
      int ca = a.codePointAt(i);
      int cb = b.codePointAt(j);
      if (ca != cb) {
        return Integer.compare(ca, cb);
      }
      i += Character.charCount(ca);
      j += Character.charCount(cb);
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }
}
