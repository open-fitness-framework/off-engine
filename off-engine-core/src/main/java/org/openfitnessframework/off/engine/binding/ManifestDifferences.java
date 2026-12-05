package org.openfitnessframework.off.engine.binding;

import java.util.List;

/**
 * The differences between a directory and the bound manifest, each list sorted by the UTF-8 bytes
 * of the path.
 *
 * @param changed paths in both whose size or digest differs, or that are no regular file locally
 * @param added paths present locally but not in the manifest, including entries the path rules
 *     forbid such as symbolic links
 * @param removed paths in the manifest that are missing locally
 */
public record ManifestDifferences(List<String> changed, List<String> added, List<String> removed) {

  /** Creates the differences from copies of the lists. */
  public ManifestDifferences {
    changed = List.copyOf(changed);
    added = List.copyOf(added);
    removed = List.copyOf(removed);
  }

  /**
   * Tells whether there is no difference at all.
   *
   * @return {@code true} if all three lists are empty
   */
  public boolean isEmpty() {
    return changed.isEmpty() && added.isEmpty() && removed.isEmpty();
  }
}
