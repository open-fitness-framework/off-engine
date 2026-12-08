package org.openfitnessframework.off.engine.registry.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;

/**
 * Private copies of plug-in JARs (PROJ-21 AC-12): each JAR is read once as a byte stream, its
 * SHA-256 is computed over exactly these bytes and they are written to a folder only the process
 * user can open ({@code 0700}, files {@code 0600} on POSIX). Everything the engine later reads of
 * the JAR (manifest, definition documents, classes, also classes loaded lazily during a job) comes
 * from the copy, so a JAR swapped on disk after startup changes nothing until a restart. The copies
 * are deleted when the process ends, or at once by {@link #delete()}.
 */
public final class JarSnapshots {

  private final Path folder;

  private JarSnapshots(Path folder) {
    this.folder = folder;
  }

  /**
   * One copied JAR.
   *
   * @param copy the private copy
   * @param sha256 the SHA-256 of the bytes read from the original and written to the copy
   */
  public record Snapshot(Path copy, Digest sha256) {}

  /**
   * Creates a new private folder in the temporary directory.
   *
   * @return the snapshots
   * @throws IOException if the folder cannot be created
   */
  public static JarSnapshots create() throws IOException {
    return create(null);
  }

  /**
   * Creates a new private folder below a given folder.
   *
   * @param parent the existing parent folder, or {@code null} for the temporary directory
   * @return the snapshots
   * @throws IOException if the folder cannot be created
   */
  public static JarSnapshots create(@Nullable Path parent) throws IOException {
    Path folder;
    if (parent == null) {
      folder =
          posix()
              ? Files.createTempDirectory("ofe-plugins-", owner("rwx------"))
              : Files.createTempDirectory("ofe-plugins-");
    } else {
      folder =
          posix()
              ? Files.createTempDirectory(parent, "ofe-plugins-", owner("rwx------"))
              : Files.createTempDirectory(parent, "ofe-plugins-");
    }
    folder.toFile().deleteOnExit();
    return new JarSnapshots(folder);
  }

  /**
   * Reads a JAR once, computes its SHA-256 and writes the same bytes to a private copy. A symbolic
   * link is followed: the bytes read through it are the bytes digested and copied (EC-4).
   *
   * @param fileName the JAR's file name (a direct child name of the plug-in directory)
   * @param jar the JAR in the plug-in directory
   * @return the copy and its digest
   * @throws IOException if the JAR cannot be read or the copy cannot be written
   */
  public Snapshot copy(String fileName, Path jar) throws IOException {
    Path copy = folder.resolve(fileName);
    if (!folder.equals(copy.getParent())) {
      throw new IOException("not a plain file name");
    }
    MessageDigest digest = sha256();
    try (InputStream in = Files.newInputStream(jar);
        OutputStream out =
            posix()
                ? Files.newOutputStream(
                    Files.createFile(copy, owner("rw-------")), StandardOpenOption.WRITE)
                : Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW)) {
      copy.toFile().deleteOnExit();
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) > 0) {
        digest.update(buffer, 0, n);
        out.write(buffer, 0, n);
      }
    } catch (IOException e) {
      Files.deleteIfExists(copy);
      throw e;
    }
    return new Snapshot(copy, new Digest("sha-256", HexFormat.of().formatHex(digest.digest())));
  }

  /**
   * Deletes one copy at once (an unlisted JAR is never kept).
   *
   * @param snapshot the copy
   */
  public static void discard(Snapshot snapshot) {
    try {
      Files.deleteIfExists(snapshot.copy());
    } catch (IOException e) {
      // the copy is deleted when the process ends
    }
  }

  /** Deletes every copy and the folder at once (startup failed, nothing of them is used). */
  public void delete() {
    try (var files = Files.list(folder)) {
      for (Path file : files.toList()) {
        Files.deleteIfExists(file);
      }
      Files.deleteIfExists(folder);
    } catch (IOException e) {
      // the copies are deleted when the process ends
    }
  }

  private static boolean posix() {
    return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
  }

  private static FileAttribute<?> owner(String permissions) {
    return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions));
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is missing from the JDK", e);
    }
  }
}
