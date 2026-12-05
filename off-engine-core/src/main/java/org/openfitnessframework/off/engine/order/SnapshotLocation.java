package org.openfitnessframework.off.engine.order;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Where the data of an order is: a local file or directory ({@code {"path"}}), one URL for a {@code
 * content} snapshot ({@code {"url"}}) or a list of files with URLs for a {@code manifest} snapshot
 * ({@code {"files": [{"path", "url"}, …]}}, PROJ-12).
 */
public sealed interface SnapshotLocation {

  /**
   * A local file or directory.
   *
   * @param path the absolute path
   */
  record Local(Path path) implements SnapshotLocation {
    /** Checks the path. */
    public Local {
      Objects.requireNonNull(path, "path");
    }
  }

  /**
   * One URL whose bytes are a {@code content} snapshot.
   *
   * @param url the URL as given in the order
   */
  record Url(String url) implements SnapshotLocation {
    /** Checks the URL. */
    public Url {
      Objects.requireNonNull(url, "url");
    }
  }

  /**
   * The files of a {@code manifest} snapshot, each downloaded to its relative path.
   *
   * @param files the files, at least one, with unique paths
   */
  record FileList(List<RemoteFile> files) implements SnapshotLocation {
    /**
     * Copies the files.
     *
     * @throws IllegalArgumentException if the list is empty
     */
    public FileList {
      files = List.copyOf(files);
      if (files.isEmpty()) {
        throw new IllegalArgumentException("a file list needs at least one file");
      }
    }
  }

  /**
   * One file of a downloaded {@code manifest} snapshot.
   *
   * @param path the relative path (manifest path rules of PROJ-4)
   * @param url the URL as given in the order
   */
  record RemoteFile(String path, String url) {
    /** Checks the components. */
    public RemoteFile {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(url, "url");
    }
  }
}
