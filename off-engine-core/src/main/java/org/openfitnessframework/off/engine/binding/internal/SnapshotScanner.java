package org.openfitnessframework.off.engine.binding.internal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.binding.BindingCode;

/**
 * Lists the entries of a directory snapshot without following links and applies the path rules of
 * manifest format v1.
 */
public final class SnapshotScanner {

  private SnapshotScanner() {}

  /**
   * A regular file of the snapshot.
   *
   * @param path the relative path, {@code /}-separated, as the filesystem reports it
   * @param file the file
   * @param size the size seen while listing
   */
  public record LocalFile(String path, Path file, long size) {}

  /**
   * An entry the path rules forbid.
   *
   * @param path the relative path ({@code /}-separated, as far as it can be shown)
   * @param code {@code SYMBOLIC_LINK}, {@code SPECIAL_FILE}, {@code NON_UTF8_NAME} or {@code
   *     CASE_COLLISION}
   * @param message English description
   */
  public record Problem(String path, BindingCode code, String message) {}

  /**
   * The entries of a snapshot.
   *
   * @param files the regular files with valid names, sorted by the UTF-8 bytes of the path
   * @param problems the forbidden entries, sorted by path; case collisions are not included
   */
  public record Scan(List<LocalFile> files, List<Problem> problems) {

    /** Creates a scan from copies of the lists. */
    public Scan {
      files = List.copyOf(files);
      problems = List.copyOf(problems);
    }
  }

  /**
   * Lists a directory.
   *
   * @param root the directory (not a link)
   * @return the files and the forbidden entries
   * @throws SnapshotException {@code UNREADABLE} if a directory or entry cannot be read
   */
  public static Scan scan(Path root) throws SnapshotException {
    Visitor visitor = new Visitor(root);
    try {
      Files.walkFileTree(root, visitor);
    } catch (IOException e) {
      throw FileDigester.unreadable("", e);
    }
    SnapshotException failure = visitor.failure;
    if (failure != null) {
      throw failure;
    }
    List<LocalFile> files = new ArrayList<>(visitor.files);
    files.sort(Comparator.comparing(LocalFile::path, Utf8Order.INSTANCE));
    List<Problem> problems = new ArrayList<>(visitor.problems);
    problems.sort(Comparator.comparing(Problem::path, Utf8Order.INSTANCE));
    return new Scan(files, problems);
  }

  /**
   * Finds paths that differ only in case; every path of such a group is reported.
   *
   * @param files the files, sorted by path
   * @return one {@code CASE_COLLISION} problem per colliding path, sorted by path
   */
  public static List<Problem> caseCollisions(List<LocalFile> files) {
    Map<String, List<String>> byFolded = new LinkedHashMap<>();
    for (LocalFile file : files) {
      byFolded.computeIfAbsent(fold(file.path()), k -> new ArrayList<>()).add(file.path());
    }
    List<Problem> problems = new ArrayList<>();
    for (List<String> group : byFolded.values()) {
      if (group.size() > 1) {
        for (String path : group) {
          List<String> others = group.stream().filter(p -> !p.equals(path)).toList();
          problems.add(
              new Problem(
                  path,
                  BindingCode.CASE_COLLISION,
                  "differs only in case from " + String.join(", ", others)));
        }
      }
    }
    problems.sort(Comparator.comparing(Problem::path, Utf8Order.INSTANCE));
    return problems;
  }

  private static String fold(String path) {
    return path.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
  }

  /**
   * Tells whether a name, as Java reports it, is exactly the name on disk and valid Unicode. Names
   * that are not valid UTF-8 are decoded lossily (U+FFFD, or {@code ?} with a non-UTF-8 platform
   * encoding); resolving the decoded name then finds no entry.
   */
  private static boolean representable(Path entry) {
    Path name = entry.getFileName();
    Path parent = entry.getParent();
    if (name == null || parent == null) {
      return true;
    }
    String s = name.toString();
    if (!wellFormed(s)) {
      return false;
    }
    if (s.indexOf('�') < 0 && s.indexOf('?') < 0) {
      return true;
    }
    try {
      return Files.exists(parent.resolve(s), LinkOption.NOFOLLOW_LINKS);
    } catch (RuntimeException e) {
      return false;
    }
  }

  private static boolean wellFormed(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
          return false;
        }
        i++;
      } else if (Character.isLowSurrogate(c)) {
        return false;
      }
    }
    return true;
  }

  private static final class Visitor implements FileVisitor<Path> {
    private final Path root;
    private final List<LocalFile> files = new ArrayList<>();
    private final List<Problem> problems = new ArrayList<>();
    private @Nullable SnapshotException failure;

    Visitor(Path root) {
      this.root = root;
    }

    private String relative(Path entry) {
      StringBuilder out = new StringBuilder();
      for (Path name : root.relativize(entry)) {
        if (!out.isEmpty()) {
          out.append('/');
        }
        out.append(name);
      }
      return out.toString();
    }

    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
      if (dir.equals(root) || representable(dir)) {
        return FileVisitResult.CONTINUE;
      }
      problems.add(
          new Problem(relative(dir), BindingCode.NON_UTF8_NAME, "the name is not valid UTF-8"));
      return FileVisitResult.SKIP_SUBTREE;
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
      String path = relative(file);
      if (attrs.isSymbolicLink()) {
        problems.add(
            new Problem(
                path, BindingCode.SYMBOLIC_LINK, "is a symbolic link; links are not followed"));
      } else if (!attrs.isRegularFile()) {
        problems.add(
            new Problem(
                path,
                BindingCode.SPECIAL_FILE,
                "is a special file (device, socket, pipe or other), not a regular file"));
      } else if (!representable(file)) {
        problems.add(new Problem(path, BindingCode.NON_UTF8_NAME, "the name is not valid UTF-8"));
      } else {
        files.add(new LocalFile(path, file, attrs.size()));
      }
      return FileVisitResult.CONTINUE;
    }

    @Override
    public FileVisitResult visitFileFailed(Path file, IOException exc) {
      failure = FileDigester.unreadable(relative(file), exc);
      return FileVisitResult.TERMINATE;
    }

    @Override
    public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException exc) {
      if (exc != null) {
        failure = FileDigester.unreadable(relative(dir), exc);
        return FileVisitResult.TERMINATE;
      }
      return FileVisitResult.CONTINUE;
    }
  }
}
