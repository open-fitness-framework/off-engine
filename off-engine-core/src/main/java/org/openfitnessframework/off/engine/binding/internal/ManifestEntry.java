package org.openfitnessframework.off.engine.binding.internal;

import java.util.Comparator;
import java.util.Objects;
import org.openfitnessframework.off.core.model.Digest;

/**
 * One file of a manifest.
 *
 * @param path the relative path, {@code /}-separated
 * @param size the size in bytes
 * @param digest the SHA-256 of the file bytes
 */
public record ManifestEntry(String path, long size, Digest digest) {

  /** Orders entries by the UTF-8 bytes of their path. */
  public static final Comparator<ManifestEntry> BY_PATH =
      Comparator.comparing(ManifestEntry::path, Utf8Order.INSTANCE);

  /** Creates an entry. */
  public ManifestEntry {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(digest, "digest");
    if (size < 0) {
      throw new IllegalArgumentException("size must not be negative");
    }
  }
}
