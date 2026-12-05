package org.openfitnessframework.off.engine.evidence;

import java.nio.file.Path;
import java.util.Objects;
import org.openfitnessframework.off.core.model.Digest;

/**
 * An evidence file of an issued report as it is stored (PROJ-8).
 *
 * @param digest the SHA-256 of the bytes; the file name is its hex value
 * @param mediaType the media type of the file's first use in the report (the sidecar keeps the
 *     media type of the file's first use in the store)
 * @param size the size in bytes
 * @param path the absolute path of the stored file, {@code <evidence directory>/<sha256-hex>}
 */
public record StoredEvidence(Digest digest, String mediaType, long size, Path path) {

  /** Checks that no component is {@code null} and the size is not negative. */
  public StoredEvidence {
    Objects.requireNonNull(digest, "digest");
    Objects.requireNonNull(mediaType, "mediaType");
    Objects.requireNonNull(path, "path");
    if (size < 0) {
      throw new IllegalArgumentException("size must not be negative");
    }
  }
}
