package org.openfitnessframework.off.engine.keys.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks that a private key file is accessible by its owner only. Symbolic links (typical for
 * secret mounts) are followed: the target file is checked. Where POSIX permissions do not exist
 * (Windows), the check is skipped with a warning.
 */
public final class KeyFilePermissions {

  private static final Logger LOG = LoggerFactory.getLogger(KeyFilePermissions.class);

  private static final Set<PosixFilePermission> NOT_ALLOWED =
      EnumSet.of(
          PosixFilePermission.GROUP_READ,
          PosixFilePermission.GROUP_WRITE,
          PosixFilePermission.GROUP_EXECUTE,
          PosixFilePermission.OTHERS_READ,
          PosixFilePermission.OTHERS_WRITE,
          PosixFilePermission.OTHERS_EXECUTE);

  private KeyFilePermissions() {}

  /**
   * Checks the permissions of a key file.
   *
   * @param file the key file
   * @return a {@link OfeCode#KEY_FILE_PERMISSIONS} problem, or {@code null} if the file is safe or
   *     the file system has no POSIX permissions
   * @throws IOException if the permissions cannot be read
   */
  public static @Nullable Problem check(Path file) throws IOException {
    return check(file, "key file");
  }

  /**
   * Checks the permissions of a secret file.
   *
   * @param file the file
   * @param what what the file is, for the messages, e.g. {@code health token file}
   * @return a {@link OfeCode#KEY_FILE_PERMISSIONS} problem, or {@code null} if the file is safe or
   *     the file system has no POSIX permissions
   * @throws IOException if the permissions cannot be read
   */
  public static @Nullable Problem check(Path file, String what) throws IOException {
    PosixFileAttributeView view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
    if (view == null) {
      LOG.warn(
          "keys.permissions.unchecked: the file system has no POSIX permissions; the permissions"
              + " of the {} {} are not checked",
          what,
          file);
      return null;
    }
    Set<PosixFilePermission> permissions = view.readAttributes().permissions();
    for (PosixFilePermission permission : permissions) {
      if (NOT_ALLOWED.contains(permission)) {
        return new Problem(
            OfeCode.KEY_FILE_PERMISSIONS,
            "file " + file,
            "the "
                + what
                + " is accessible by group or others (mode "
                + PosixFilePermissions.toString(permissions)
                + "); restrict it to the owner, e.g. chmod 600");
      }
    }
    return null;
  }
}
