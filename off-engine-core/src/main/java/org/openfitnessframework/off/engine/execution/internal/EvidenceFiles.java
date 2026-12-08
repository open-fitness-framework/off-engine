package org.openfitnessframework.off.engine.execution.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.produce.EvidenceItems;
import org.openfitnessframework.off.engine.execution.AcceptedEvidence;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/**
 * Checks the evidence files of a result and cleans up the output directory (OFF 0.3 §6.4).
 *
 * <p>Violation codes (pointer {@code /evidence/<i>…}): {@code INVALID_PATH} (absolute, empty,
 * {@code .} or {@code ..} segments, backslash or colon, outside the output directory after symbolic
 * links, not a regular file), {@code NOT_FOUND}, {@code DUPLICATE_ENTRY} (the same file twice),
 * {@code INVALID_MEDIA_TYPE}, {@code INVALID_ENUM_VALUE} (no role). The description is free text.
 */
public final class EvidenceFiles {

  private EvidenceFiles() {}

  /**
   * Checks every evidence file and assigns local evidence ids {@code <recordId>-e1}, … in order.
   *
   * @param outputDirectory the statement's output directory
   * @param recordId the local record id
   * @param files the files of the result
   * @return the accepted files, or every problem
   */
  public static Validation<List<AcceptedEvidence>> accept(
      Path outputDirectory, String recordId, List<EvidenceFile> files) {
    Path root;
    try {
      root = outputDirectory.toRealPath();
    } catch (IOException e) {
      return Validation.invalid(
          new Violation(ViolationCode.NOT_FOUND, "/evidence", "the output directory is gone"));
    }
    List<Violation> problems = new ArrayList<>();
    List<AcceptedEvidence> accepted = new ArrayList<>();
    Set<Path> seen = new HashSet<>();
    for (int i = 0; i < files.size(); i++) {
      String pointer = "/evidence/" + i;
      EvidenceFile file = files.get(i);
      if (file == null) {
        problems.add(new Violation(ViolationCode.INVALID_VALUE, pointer, "null evidence file"));
        continue;
      }
      Path real = resolve(root, file.path(), pointer, problems);
      boolean ok = real != null;
      if (real != null && !seen.add(real)) {
        problems.add(
            new Violation(ViolationCode.DUPLICATE_ENTRY, pointer + "/path", "file listed twice"));
        ok = false;
      }
      if (!mediaTypeAndRoleValid(file, pointer, problems)) {
        ok = false;
      }
      if (ok && real != null) {
        accepted.add(
            new AcceptedEvidence(
                recordId + "-e" + (accepted.size() + 1),
                file.path(),
                real,
                file.mediaType(),
                file.role(),
                file.description()));
      }
    }
    return problems.isEmpty() ? Validation.valid(accepted) : Validation.invalid(problems);
  }

  /**
   * Checks accepted evidence files against the seals of the check runner (runner protocol v4,
   * PROJ-20 AC-20): each file must have a seal for its path, and its bytes must still have that
   * SHA-256; otherwise {@code DIGEST_MISMATCH} at {@code /evidence/<i>/path}.
   *
   * @param accepted the accepted files, in result order
   * @param seals the SHA-256 (lowercase hex) by path
   * @return the files with their seals, or every problem
   */
  public static Validation<List<AcceptedEvidence>> checkSeals(
      List<AcceptedEvidence> accepted, Map<String, String> seals) {
    List<Violation> problems = new ArrayList<>();
    List<AcceptedEvidence> sealed = new ArrayList<>();
    for (int i = 0; i < accepted.size(); i++) {
      AcceptedEvidence file = accepted.get(i);
      String expected = seals.get(file.path());
      String actual = sha256(file.file());
      if (expected == null || !expected.equals(actual)) {
        problems.add(
            new Violation(
                ViolationCode.DIGEST_MISMATCH,
                "/evidence/" + i + "/path",
                "the file changed after its check reported"));
      } else {
        sealed.add(file.sealed(expected));
      }
    }
    return problems.isEmpty() ? Validation.valid(sealed) : Validation.invalid(problems);
  }

  /**
   * The SHA-256 of a file.
   *
   * @param file the file
   * @return the lowercase hex digest, or {@code null} if it cannot be read
   */
  public static @Nullable String sha256(Path file) {
    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) > 0) {
        digest.update(buffer, 0, n);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
      return null;
    }
  }

  private static @Nullable Path resolve(
      Path root, @Nullable String path, String pointer, List<Violation> problems) {
    String where = pointer + "/path";
    if (path == null || !isSafeRelative(path)) {
      problems.add(new Violation(ViolationCode.INVALID_PATH, where, "not a safe relative path"));
      return null;
    }
    Path candidate = root.resolve(path).normalize();
    if (!candidate.startsWith(root)) {
      problems.add(
          new Violation(ViolationCode.INVALID_PATH, where, "outside the output directory"));
      return null;
    }
    if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
      problems.add(new Violation(ViolationCode.NOT_FOUND, where, "the file does not exist"));
      return null;
    }
    Path real;
    try {
      real = candidate.toRealPath();
    } catch (IOException e) {
      problems.add(new Violation(ViolationCode.NOT_FOUND, where, "the file cannot be resolved"));
      return null;
    }
    if (!real.startsWith(root)) {
      problems.add(
          new Violation(ViolationCode.INVALID_PATH, where, "outside the output directory"));
      return null;
    }
    if (!Files.isRegularFile(real)) {
      problems.add(new Violation(ViolationCode.INVALID_PATH, where, "not a regular file"));
      return null;
    }
    return real;
  }

  private static boolean isSafeRelative(String path) {
    if (path.isEmpty()
        || path.startsWith("/")
        || path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0
        || path.indexOf('\0') >= 0) {
      return false;
    }
    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return false;
      }
    }
    return true;
  }

  private static boolean mediaTypeAndRoleValid(
      EvidenceFile file, String pointer, List<Violation> problems) {
    boolean ok = true;
    if (file.role() == null) {
      problems.add(new Violation(ViolationCode.INVALID_ENUM_VALUE, pointer + "/role", "no role"));
      ok = false;
    }
    String mediaType = file.mediaType();
    if (mediaType == null) {
      problems.add(
          new Violation(ViolationCode.INVALID_MEDIA_TYPE, pointer + "/mediaType", "no media type"));
      return false;
    }
    // off-core's evidence item check decides the media type syntax (§6.4)
    org.openfitnessframework.off.core.model.EvidenceRole role =
        file.role() == null
            ? org.openfitnessframework.off.core.model.EvidenceRole.OTHER
            : file.role();
    var probe =
        EvidenceItems.item(
            "e", "urn:x-ofe:evidence", new byte[0], "https://evidence.invalid/e", mediaType, role);
    if (!probe.isValid()
        && probe.violations().stream()
            .anyMatch(v -> v.code() == ViolationCode.INVALID_MEDIA_TYPE)) {
      problems.add(
          new Violation(
              ViolationCode.INVALID_MEDIA_TYPE, pointer + "/mediaType", "invalid media type"));
      ok = false;
    }
    return ok;
  }

  /**
   * Deletes everything in the output directory except the kept files (and the directories that
   * contain them). Symbolic links are deleted, never followed. Errors are ignored: the job
   * directory is deleted at the end of the job anyway.
   *
   * @param outputDirectory the statement's output directory
   * @param keep real paths of the files to keep
   */
  public static void cleanUp(Path outputDirectory, Set<Path> keep) {
    Path root;
    try {
      root = outputDirectory.toRealPath();
    } catch (IOException e) {
      return;
    }
    try {
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              if (!keep.contains(file)) {
                deleteQuietly(file);
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
              deleteQuietly(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException exc) {
              if (!dir.equals(root)) {
                deleteQuietly(dir); // fails, as intended, if it still holds a kept file
              }
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException | RuntimeException e) {
      // best effort
    }
  }

  private static void deleteQuietly(Path path) {
    try {
      Files.deleteIfExists(path);
    } catch (IOException | RuntimeException e) {
      // best effort
    }
  }
}
