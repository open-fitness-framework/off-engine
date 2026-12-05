package org.openfitnessframework.off.engine.binding;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DigestKind;

/**
 * The result of binding a file or a directory snapshot.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4</a>
 */
public final class BindResult {

  private final AssetBinding binding;
  private final byte @Nullable [] manifest;
  private final long fileCount;
  private final long totalSize;

  /**
   * Creates a result.
   *
   * @param binding the binding
   * @param manifest the manifest bytes, exactly for a {@code manifest} binding
   * @param fileCount the number of files bound
   * @param totalSize the sum of their sizes in bytes
   * @throws IllegalArgumentException if the manifest is present exactly when the binding is not a
   *     {@code manifest} binding
   */
  public BindResult(
      AssetBinding binding, byte @Nullable [] manifest, long fileCount, long totalSize) {
    this.binding = Objects.requireNonNull(binding, "binding");
    if ((manifest != null) != (binding.digestKind() == DigestKind.MANIFEST)) {
      throw new IllegalArgumentException("a manifest belongs to exactly the manifest bindings");
    }
    this.manifest = manifest == null ? null : manifest.clone();
    this.fileCount = fileCount;
    this.totalSize = totalSize;
  }

  /**
   * Returns the binding.
   *
   * @return the binding with the ids as given, the digest kind and the digest
   */
  public AssetBinding binding() {
    return binding;
  }

  /**
   * Returns the manifest bytes (JCS) the binding digest covers.
   *
   * @return a fresh copy for a {@code manifest} binding, {@code null} for a {@code content} binding
   */
  public byte @Nullable [] manifest() {
    return manifest == null ? null : manifest.clone();
  }

  /**
   * Returns the number of files bound.
   *
   * @return 1 for a file, the number of manifest entries for a directory
   */
  public long fileCount() {
    return fileCount;
  }

  /**
   * Returns the total size of the files bound.
   *
   * @return the sum of the file sizes in bytes
   */
  public long totalSize() {
    return totalSize;
  }
}
