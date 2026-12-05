package org.openfitnessframework.off.engine.binding.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.binding.BindingCode;

/**
 * Streams a file through SHA-256 in fixed blocks, so file size does not matter for memory, and
 * detects changes during reading (EC-1).
 *
 * <p>off-core 0.1.0's {@code Digests.sha256} takes a byte array only; this computes the same digest
 * incrementally and returns it as an off-core {@link Digest}.
 */
public final class FileDigester {

  private static final int BLOCK = 64 * 1024;

  private FileDigester() {}

  /**
   * The size and digest of a file.
   *
   * @param size the number of bytes read
   * @param digest the SHA-256 of the bytes
   */
  public record Hashed(long size, Digest digest) {}

  /**
   * Hashes a regular file without following links.
   *
   * @param file the file
   * @param path the relative path for messages
   * @return the size and digest
   * @throws SnapshotException {@code SNAPSHOT_CHANGED} if size or modification time differ before
   *     and after reading or the number of bytes read differs from the size; {@code UNREADABLE} if
   *     the file cannot be read
   */
  public static Hashed hash(Path file, String path) throws SnapshotException {
    MessageDigest md = sha256();
    try {
      BasicFileAttributes before =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      long read = 0;
      byte[] buffer = new byte[BLOCK];
      try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
          md.update(buffer, 0, n);
          read += n;
        }
      }
      BasicFileAttributes after =
          Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (before.size() != after.size()
          || read != after.size()
          || !sameTime(before.lastModifiedTime(), after.lastModifiedTime())) {
        throw new SnapshotException(
            BindingCode.SNAPSHOT_CHANGED, path, "the file changed while it was read");
      }
      return new Hashed(read, new Digest(Digest.SHA_256, HexFormat.of().formatHex(md.digest())));
    } catch (IOException e) {
      throw unreadable(path, e);
    }
  }

  /**
   * Turns an I/O failure into an {@code UNREADABLE} exception; the message names only the failure
   * type, never file contents.
   *
   * @param path the relative path
   * @param e the failure
   * @return the exception
   */
  public static SnapshotException unreadable(String path, IOException e) {
    return new SnapshotException(
        BindingCode.UNREADABLE, path, "cannot be read (" + e.getClass().getSimpleName() + ")");
  }

  private static boolean sameTime(FileTime a, FileTime b) {
    return a.compareTo(b) == 0;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
