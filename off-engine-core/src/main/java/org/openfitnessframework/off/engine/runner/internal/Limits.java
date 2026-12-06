package org.openfitnessframework.off.engine.runner.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;

/**
 * The OFE's own hard resource limits and the number of tasks its user runs, read from {@code /proc}
 * on Linux, so that the limits of a check never exceed what the OFE may set.
 *
 * @param addressSpace the hard {@code RLIMIT_AS}, or empty for unlimited or unknown
 * @param cpuSeconds the hard {@code RLIMIT_CPU}
 * @param fileSize the hard {@code RLIMIT_FSIZE}
 * @param processes the hard {@code RLIMIT_NPROC}
 */
record Limits(
    OptionalLong addressSpace,
    OptionalLong cpuSeconds,
    OptionalLong fileSize,
    OptionalLong processes) {

  private static final Path PROC = Path.of("/proc");
  private static final java.util.regex.Pattern SPLIT = java.util.regex.Pattern.compile("\\s+");

  /** The hard limits of the OFE process; every limit is empty when it cannot be read. */
  static Limits current() {
    List<String> lines;
    try {
      lines = Files.readAllLines(PROC.resolve("self/limits"), StandardCharsets.UTF_8);
    } catch (IOException | RuntimeException e) {
      lines = List.of();
    }
    return new Limits(
        hard(lines, "Max address space"),
        hard(lines, "Max cpu time"),
        hard(lines, "Max file size"),
        hard(lines, "Max processes"));
  }

  /** The hard column of one line of {@code /proc/self/limits}. */
  static OptionalLong hard(List<String> lines, String name) {
    for (String line : lines) {
      if (line.startsWith(name + " ")) {
        String[] columns = SPLIT.split(line.substring(name.length()).strip(), -1);
        if (columns.length >= 2) {
          try {
            return OptionalLong.of(Long.parseLong(columns[1]));
          } catch (NumberFormatException e) {
            return OptionalLong.empty(); // unlimited
          }
        }
      }
    }
    return OptionalLong.empty();
  }

  /**
   * The number of tasks (processes and threads) of the OFE's real user: {@code RLIMIT_NPROC} counts
   * them all, the JVM's threads included.
   *
   * @return the count, 0 if it cannot be read
   */
  static long tasksOfCurrentUser() {
    String uid = realUid(PROC.resolve("self"));
    if (uid == null) {
      return 0;
    }
    long tasks = 0;
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(PROC)) {
      for (Path entry : entries) {
        String name = entry.getFileName().toString();
        if (name.isEmpty() || !name.chars().allMatch(Character::isDigit)) {
          continue;
        }
        tasks += threadsOf(entry, uid);
      }
    } catch (IOException | RuntimeException e) {
      return tasks;
    }
    return tasks;
  }

  private static @org.jspecify.annotations.Nullable String realUid(Path entry) {
    try {
      for (String line : Files.readAllLines(entry.resolve("status"), StandardCharsets.UTF_8)) {
        if (line.startsWith("Uid:")) {
          String[] parts = SPLIT.split(line.substring(4).strip(), -1);
          return parts.length > 0 ? parts[0] : null;
        }
      }
    } catch (IOException | RuntimeException e) {
      return null;
    }
    return null;
  }

  private static long threadsOf(Path entry, String uid) {
    try {
      boolean mine = false;
      long threads = 0;
      for (String line : Files.readAllLines(entry.resolve("status"), StandardCharsets.UTF_8)) {
        if (line.startsWith("Uid:")) {
          String[] parts = SPLIT.split(line.substring(4).strip(), -1);
          mine = parts.length > 0 && parts[0].equals(uid);
        } else if (line.startsWith("Threads:")) {
          threads = Long.parseLong(line.substring(8).strip());
        }
      }
      return mine ? threads : 0;
    } catch (IOException | RuntimeException e) {
      return 0;
    }
  }
}
