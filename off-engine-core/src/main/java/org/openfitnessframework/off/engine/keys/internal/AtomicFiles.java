package org.openfitnessframework.off.engine.keys.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Writes files so that an interrupted write never leaves a half-written file at the target: the
 * content goes to a temporary file in the same folder, is flushed to disk and then renamed.
 */
public final class AtomicFiles {

  /** Writes the content of a file to a stream. */
  @FunctionalInterface
  public interface Content {
    /**
     * Writes the content.
     *
     * @param out the stream of the temporary file
     * @throws IOException if writing fails
     */
    void writeTo(OutputStream out) throws IOException;
  }

  private AtomicFiles() {}

  /**
   * Writes a new file; an existing target is never overwritten.
   *
   * @param target the target path
   * @param bytes the content
   * @param ownerOnly {@code true} for mode {@code 0600} (private keys), else {@code 0644}
   * @throws FileAlreadyExistsException if the target exists
   * @throws IOException if writing fails; the target is then unchanged
   */
  public static void writeNew(Path target, byte[] bytes, boolean ownerOnly) throws IOException {
    write(target, false, ownerOnly, out -> out.write(bytes));
  }

  /**
   * Writes a file, replacing an existing one only when the new content is complete.
   *
   * @param target the target path
   * @param bytes the content
   * @param ownerOnly {@code true} for mode {@code 0600}, else {@code 0644}
   * @throws IOException if writing fails; the previous content is then intact
   */
  public static void replace(Path target, byte[] bytes, boolean ownerOnly) throws IOException {
    write(target, true, ownerOnly, out -> out.write(bytes));
  }

  /**
   * Writes a file through a temporary file and a rename.
   *
   * @param target the target path
   * @param replace whether an existing target may be replaced
   * @param ownerOnly {@code true} for mode {@code 0600}, else {@code 0644}
   * @param content writes the content
   * @throws FileAlreadyExistsException if {@code replace} is {@code false} and the target exists
   * @throws IOException if writing fails; the target is then unchanged
   */
  public static void write(Path target, boolean replace, boolean ownerOnly, Content content)
      throws IOException {
    Path absolute = target.toAbsolutePath();
    Path folder = absolute.getParent();
    if (folder == null) {
      throw new IOException("the target has no folder");
    }
    if (!replace && Files.exists(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      throw new FileAlreadyExistsException(target.toString());
    }
    boolean posix = Files.getFileAttributeView(folder, PosixFileAttributeView.class) != null;
    FileAttribute<?>[] attributes =
        posix
            ? new FileAttribute<?>[] {
              PosixFilePermissions.asFileAttribute(
                  PosixFilePermissions.fromString(ownerOnly ? "rw-------" : "rw-r--r--"))
            }
            : new FileAttribute<?>[0];
    Path temporary =
        Files.createTempFile(folder, "." + absolute.getFileName() + ".", ".tmp", attributes);
    boolean moved = false;
    try {
      try (FileChannel channel =
          FileChannel.open(
              temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        OutputStream out = Channels.newOutputStream(channel);
        content.writeTo(out);
        out.flush();
        channel.force(true);
      }
      if (posix) {
        // createTempFile applies the umask; set the mode explicitly.
        Files.setPosixFilePermissions(
            temporary, PosixFilePermissions.fromString(ownerOnly ? "rw-------" : "rw-r--r--"));
      }
      if (!replace && Files.exists(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        throw new FileAlreadyExistsException(target.toString());
      }
      Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE);
      moved = true;
    } finally {
      if (!moved) {
        Files.deleteIfExists(temporary);
      }
    }
  }
}
