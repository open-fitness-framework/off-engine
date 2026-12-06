package org.openfitnessframework.off.engine.keys;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.keys.internal.KeyFilePermissions;

/**
 * Reads a short secret (a token) from a file, with the file rules of the signing key (PROJ-5): the
 * file must not be accessible by group or others on POSIX file systems ({@link
 * OfeCode#KEY_FILE_PERMISSIONS}); symbolic links, typical for secret mounts, are followed and the
 * target is checked. Surrounding whitespace is removed. Messages never contain the content.
 */
public final class SecretFile {

  /** Upper limit for the size of a secret file. */
  public static final long MAX_SIZE = 16 * 1024;

  private SecretFile() {}

  /**
   * Reads the secret.
   *
   * @param file the file
   * @param what what the file is, for messages, e.g. {@code health token file}
   * @return the secret without surrounding whitespace, empty when nothing is left; or the problems
   *     ({@link OfeCode#KEY_FILE_PERMISSIONS}, {@link OfeCode#INVALID_CONFIG} for a missing, too
   *     large, unreadable or non-UTF-8 file)
   */
  public static Checked<Optional<String>> read(Path file, String what) {
    String source = "file " + file;
    List<Problem> problems = new ArrayList<>();
    byte[] bytes;
    try {
      if (!Files.isRegularFile(file)) {
        return Checked.failed(
            OfeCode.INVALID_CONFIG,
            source,
            "the " + what + " does not exist or is not a regular file");
      }
      Problem permissions = KeyFilePermissions.check(file, what);
      if (permissions != null) {
        problems.add(permissions);
        return Checked.failed(problems);
      }
      if (Files.size(file) > MAX_SIZE) {
        return Checked.failed(OfeCode.INVALID_CONFIG, source, "the " + what + " is too large");
      }
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      return Checked.failed(OfeCode.INVALID_CONFIG, source, "the " + what + " cannot be read");
    }
    String text;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(java.nio.ByteBuffer.wrap(bytes))
              .toString();
    } catch (CharacterCodingException e) {
      return Checked.failed(OfeCode.INVALID_CONFIG, source, "the " + what + " is not UTF-8 text");
    }
    String secret = text.strip();
    return Checked.ok(secret.isEmpty() ? Optional.empty() : Optional.of(secret));
  }
}
