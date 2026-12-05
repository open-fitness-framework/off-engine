package org.openfitnessframework.off.engine.order;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Where the bound manifest of a {@code manifest} snapshot is: a local file ({@code {"path"}}) or a
 * URL ({@code {"url"}}, downloaded under the same controls as the data, PROJ-12).
 */
public sealed interface ManifestLocation {

  /**
   * A local manifest file.
   *
   * @param path the absolute path
   */
  record Local(Path path) implements ManifestLocation {
    /** Checks the path. */
    public Local {
      Objects.requireNonNull(path, "path");
    }
  }

  /**
   * A manifest to download.
   *
   * @param url the URL as given in the order
   */
  record Url(String url) implements ManifestLocation {
    /** Checks the URL. */
    public Url {
      Objects.requireNonNull(url, "url");
    }
  }
}
