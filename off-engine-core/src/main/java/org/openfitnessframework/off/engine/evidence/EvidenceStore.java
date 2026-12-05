package org.openfitnessframework.off.engine.evidence;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;

/**
 * The write-once, content-addressed evidence store (PROJ-8): a directory with one file {@code
 * <sha256-hex>} per distinct evidence file and its sidecar {@code <sha256-hex>.json} ({@code
 * {"mediaType": …, "size": …}}, JCS).
 *
 * <p>A file is written to a temporary file in the same directory, flushed, re-read and checked
 * against its digest, and then published under its name without ever replacing an existing file. An
 * existing file is reused only if its bytes match its name; otherwise the store refuses with {@link
 * OfeCode#EVIDENCE_STORE_CORRUPT} and leaves the file as it is. An existing sidecar is never
 * changed. The store never deletes evidence.
 *
 * <p>The CLI points it at {@code --evidence-dir}; the service at {@code <data directory>/evidence}
 * ({@link #inDataDirectory(Path)}).
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §6.4</a>
 */
public final class EvidenceStore {

  /** The folder of evidence files inside the service's data directory. */
  public static final String DATA_DIRECTORY_FOLDER = "evidence";

  /** The file name suffix of sidecars. */
  public static final String SIDECAR_SUFFIX = ".json";

  private static final String MODE = "rw-r--r--";

  private final Path directory;

  /**
   * Creates a store; the directory is created when the first file is stored.
   *
   * @param directory the evidence directory
   */
  public EvidenceStore(Path directory) {
    this.directory = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
  }

  /**
   * The store of the service: {@code <data directory>/evidence}.
   *
   * @param dataDirectory the data directory
   * @return the store
   */
  public static EvidenceStore inDataDirectory(Path dataDirectory) {
    return new EvidenceStore(dataDirectory.resolve(DATA_DIRECTORY_FOLDER));
  }

  /**
   * The evidence directory.
   *
   * @return the absolute directory
   */
  public Path directory() {
    return directory;
  }

  /**
   * Stores one evidence file, or reuses the stored file with the same digest.
   *
   * @param bytes the bytes
   * @param mediaType the media type for a new sidecar
   * @return the stored file
   * @throws AssessmentFailedException with {@link OfeCode#EVIDENCE_STORE_CORRUPT} if a stored file
   *     with this name has other bytes, or {@link OfeCode#EVIDENCE_STORE_FAILED} if the file cannot
   *     be written or verified
   */
  public Stored store(byte[] bytes, String mediaType) {
    Digest digest = Digests.sha256(bytes);
    String hex = digest.value();
    Path target = directory.resolve(hex);
    boolean reused;
    try {
      Files.createDirectories(directory);
      reused = publish(target, bytes, hex, true);
      verify(target, digest, bytes.length);
      publishSidecar(hex, mediaType, bytes.length);
    } catch (IOException e) {
      throw new AssessmentFailedException(
          OfeCode.EVIDENCE_STORE_FAILED,
          "evidence file sha-256 " + hex + " cannot be stored (" + e.getClass().getName() + ")");
    }
    return new Stored(new StoredEvidence(digest, mediaType, bytes.length, target), reused);
  }

  /**
   * The outcome of {@link #store(byte[], String)}.
   *
   * @param evidence the stored file
   * @param reused whether the file existed already
   */
  public record Stored(StoredEvidence evidence, boolean reused) {}

  private void publishSidecar(String hex, String mediaType, long size) throws IOException {
    Path sidecar = directory.resolve(hex + SIDECAR_SUFFIX);
    if (Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("mediaType", new JsonString(mediaType));
    members.put("size", new JsonNumber(Long.toString(size)));
    byte[] json = Jcs.write(new JsonObject(members)).value();
    publish(sidecar, json, hex, false);
  }

  /**
   * Publishes the bytes under the target name unless it exists.
   *
   * @return {@code true} if the target existed already (then it is checked when {@code checked})
   */
  private boolean publish(Path target, byte[] bytes, String hex, boolean checked)
      throws IOException {
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
      if (checked) {
        verifyExisting(target, hex, bytes.length);
      }
      return true;
    }
    boolean posix = Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null;
    FileAttribute<?>[] attributes =
        posix
            ? new FileAttribute<?>[] {
              PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(MODE))
            }
            : new FileAttribute<?>[0];
    Path temporary = Files.createTempFile(directory, "." + hex + ".", ".tmp", attributes);
    try {
      try (FileChannel channel =
          FileChannel.open(
              temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
      if (posix) {
        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString(MODE));
      }
      if (checked) {
        verify(temporary, Digests.sha256(bytes), bytes.length);
      }
      try {
        try {
          // a hard link never replaces an existing name
          Files.createLink(target, temporary);
        } catch (UnsupportedOperationException | SecurityException e) {
          Files.move(temporary, target);
        } catch (FileAlreadyExistsException e) {
          throw e;
        } catch (IOException e) {
          if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.toString());
          }
          Files.move(temporary, target); // file systems without hard links; never replaces
        }
      } catch (FileAlreadyExistsException e) {
        // written by another assessment in the meantime
        if (checked) {
          verifyExisting(target, hex, bytes.length);
        }
        return true;
      }
      return false;
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static void verifyExisting(Path target, String hex, long size) throws IOException {
    if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || !matches(target, hex, size)) {
      throw new AssessmentFailedException(
          OfeCode.EVIDENCE_STORE_CORRUPT,
          "the stored evidence file sha-256 "
              + hex
              + " does not match its name; it is neither reused nor replaced");
    }
  }

  private static void verify(Path file, Digest digest, long size) throws IOException {
    if (!matches(file, digest.value(), size)) {
      throw new AssessmentFailedException(
          OfeCode.EVIDENCE_STORE_FAILED,
          "evidence file sha-256 " + digest.value() + " differs when read back after writing");
    }
  }

  private static boolean matches(Path file, String hex, long size) throws IOException {
    try {
      if (Files.size(file) != size) {
        return false;
      }
      byte[] read;
      try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        read = in.readNBytes((int) size + 1);
      }
      return read.length == size && Digests.sha256(read).value().equals(hex);
    } catch (NoSuchFileException e) {
      return false;
    }
  }
}
