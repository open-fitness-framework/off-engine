package org.openfitnessframework.off.engine.runner.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Resolves programs for external checks (PROJ-11 AC-8): on the fixed {@code PATH} or relative to
 * the check directory, never through a shell.
 */
public final class Commands {

  /** The fixed {@code PATH} of every external check process. */
  public static final String PATH = "/usr/local/bin:/usr/bin:/bin";

  private static final List<String> PATH_DIRECTORIES =
      List.of(java.util.regex.Pattern.compile(":").split(PATH, -1));

  private static final int MAX_SHEBANG = 256;

  private Commands() {}

  /**
   * Whether the OFE runs on Linux, where the process limits and session handling apply.
   *
   * @return {@code true} on Linux
   */
  public static boolean isLinux() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("linux");
  }

  /**
   * Finds a program by name on the fixed {@code PATH}.
   *
   * @param name a name without {@code /}
   * @return the absolute path of an executable regular file, or empty
   */
  public static Optional<Path> onPath(String name) {
    if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
      return Optional.empty();
    }
    for (String directory : PATH_DIRECTORIES) {
      try {
        Path candidate = Path.of(directory, name);
        if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
          return Optional.of(candidate);
        }
      } catch (InvalidPathException e) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /**
   * Resolves the first {@code command} element: an executable file relative to the check directory
   * (staying inside it), otherwise a name on the fixed {@code PATH}.
   *
   * @param checkDirectory the absolute, normalized check directory
   * @param program the first element
   * @return the absolute path, or empty
   */
  public static Optional<Path> resolve(Path checkDirectory, String program) {
    Path relative;
    try {
      relative = Path.of(program);
    } catch (InvalidPathException e) {
      return Optional.empty();
    }
    if (!relative.isAbsolute()) {
      Path candidate = checkDirectory.resolve(relative).normalize();
      if (candidate.startsWith(checkDirectory)
          && !candidate.equals(checkDirectory)
          && Files.isRegularFile(candidate)
          && Files.isExecutable(candidate)) {
        return Optional.of(candidate);
      }
    }
    return onPath(program);
  }

  /**
   * The interpreter a script's {@code #!} line needs, if it cannot be found: {@code /usr/bin/env
   * NAME} needs {@code NAME} on the fixed {@code PATH}, any other interpreter must be an executable
   * file.
   *
   * @param program the resolved program
   * @return a description of the missing interpreter, or {@code null} if nothing is missing (also
   *     for a file without {@code #!} line)
   */
  public static @Nullable String missingInterpreter(Path program) {
    byte[] head;
    try (InputStream in = Files.newInputStream(program)) {
      head = in.readNBytes(MAX_SHEBANG);
    } catch (IOException e) {
      return null;
    }
    if (head.length < 2 || head[0] != '#' || head[1] != '!') {
      return null;
    }
    String line = new String(head, 2, head.length - 2, StandardCharsets.UTF_8);
    int end = line.indexOf('\n');
    if (end >= 0) {
      line = line.substring(0, end);
    }
    String[] parts = line.strip().split("[ \\t]+", -1);
    if (parts.length == 0 || parts[0].isEmpty()) {
      return "an interpreter (empty #! line)";
    }
    String interpreter = parts[0];
    Path path;
    try {
      path = Path.of(interpreter);
    } catch (InvalidPathException e) {
      return interpreter;
    }
    if (!path.isAbsolute() || !Files.isRegularFile(path) || !Files.isExecutable(path)) {
      return interpreter;
    }
    if (path.getFileName() != null && path.getFileName().toString().equals("env")) {
      for (int i = 1; i < parts.length; i++) {
        String part = parts[i];
        if (part.startsWith("-") || part.contains("=")) {
          continue;
        }
        return onPath(part).isPresent() ? null : part + " (on " + PATH + ")";
      }
      return "a program after " + interpreter;
    }
    return null;
  }
}
