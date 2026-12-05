package org.openfitnessframework.off.engine.order;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.AssetBinding;

/**
 * The snapshot of an order: either a binding that is verified against the data, or the three ids
 * from which the engine binds the data.
 *
 * @param binding the asset binding to verify, or {@code null} to bind the data
 * @param assetId with {@code binding == null}: the asset id
 * @param representationId with {@code binding == null}: the representation id
 * @param snapshotId with {@code binding == null}: the snapshot id
 * @param location where the data is: a local path, one URL or a list of files with URLs
 * @param manifest the bound manifest of a {@code manifest} binding (a local path or a URL), or
 *     {@code null}
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §4.4</a>
 */
public record OrderSnapshot(
    @Nullable AssetBinding binding,
    @Nullable String assetId,
    @Nullable String representationId,
    @Nullable String snapshotId,
    SnapshotLocation location,
    @Nullable ManifestLocation manifest) {

  /**
   * Checks that either the binding or all three ids are given, and a manifest only with a binding.
   * Whether the location form fits the binding is checked by the engine ({@code KIND_MISMATCH}).
   *
   * @throws IllegalArgumentException if the combination is not allowed
   */
  public OrderSnapshot {
    Objects.requireNonNull(location, "location");
    boolean ids = assetId != null && representationId != null && snapshotId != null;
    boolean anyId = assetId != null || representationId != null || snapshotId != null;
    if (binding == null ? !ids : anyId) {
      throw new IllegalArgumentException("either a binding or all three ids are required");
    }
    if (binding == null && manifest != null) {
      throw new IllegalArgumentException("a manifest needs a binding");
    }
  }
}
