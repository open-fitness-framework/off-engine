package org.openfitnessframework.off.engine.runner.internal;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;

/**
 * Prepares the artifacts of one protocol v2 statement (PROJ-24 AC-5 to AC-8): every {@code
 * ArtifactRef} the declared pointers match in the parameters is read through the statement's {@link
 * ArtifactAccess} (the configured artifact directories, verified, at most off-core's per-artifact
 * limit, exactly as a Java check reads it) and written as a read-only copy into the folder {@value
 * #FOLDER} of the private directory. Each reference is listed once, sorted by id and digest value,
 * with the absolute path of its copy or as not available, without a reason.
 */
public final class ArtifactCopies {

  /** The folder of the copies inside the private directory. */
  public static final String FOLDER = "artifacts";

  /** The order of the list: by id, then by digest value (AC-7). */
  static final Comparator<ArtifactRef> ORDER =
      Comparator.comparing(ArtifactRef::id)
          .thenComparing(r -> r.digest().value())
          .thenComparing(r -> r.digest().algorithm());

  /**
   * One listed artifact.
   *
   * @param ref the exact reference
   * @param path the absolute path of the read-only copy, or {@code null} if not available
   */
  public record Entry(ArtifactRef ref, @Nullable Path path) {
    /** Checks the reference. */
    public Entry {
      Objects.requireNonNull(ref, "ref");
    }

    /**
     * The entry of the request's {@code artifacts}.
     *
     * @return {@code {"artifact": …, "path": …}} or {@code {"artifact": …, "available": false}}
     */
    public JsonObject toJson() {
      Map<String, JsonValue> members = new LinkedHashMap<>();
      members.put("artifact", ref.toJson());
      if (path != null) {
        members.put("path", new JsonString(path.toString()));
      } else {
        members.put("available", JsonBoolean.FALSE);
      }
      return new JsonObject(members);
    }
  }

  /** Writes the bytes of one copy; replaceable in tests (a full volume). */
  @FunctionalInterface
  interface CopyWriter {
    /**
     * Writes a new file.
     *
     * @param file the file, which does not exist yet
     * @param bytes the verified bytes
     * @throws IOException if the file cannot be written
     */
    void write(Path file, byte[] bytes) throws IOException;
  }

  /** Writes with {@code CREATE_NEW}, so a copy never replaces anything. */
  static final CopyWriter FILES =
      (file, bytes) ->
          Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

  private ArtifactCopies() {}

  /**
   * The distinct references the pointers match, in list order (AC-7).
   *
   * @param pointers the declared pointers
   * @param parameters the statement's parameters
   * @return the references, each once, sorted by id and digest value
   */
  public static List<ArtifactRef> matched(ArtifactPointers pointers, JsonObject parameters) {
    TreeSet<ArtifactRef> refs = new TreeSet<>(ORDER);
    refs.addAll(pointers.match(parameters));
    return List.copyOf(refs);
  }

  /**
   * Resolves the matched references and writes the copies.
   *
   * @param privateDirectory the statement's private directory (exists, empty)
   * @param pointers the declared pointers
   * @param parameters the statement's parameters
   * @param access the statement's artifact access
   * @return the entries of the request's {@code artifacts}
   * @throws IOException if a copy cannot be created (AC-9)
   */
  public static List<Entry> prepare(
      Path privateDirectory,
      ArtifactPointers pointers,
      JsonObject parameters,
      ArtifactAccess access)
      throws IOException {
    return prepare(privateDirectory, pointers, parameters, access, FILES);
  }

  static List<Entry> prepare(
      Path privateDirectory,
      ArtifactPointers pointers,
      JsonObject parameters,
      ArtifactAccess access,
      CopyWriter writer)
      throws IOException {
    List<ArtifactRef> refs = matched(pointers, parameters);
    List<Entry> entries = new ArrayList<>();
    if (refs.isEmpty()) {
      return entries;
    }
    boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    Path folder = Files.createDirectory(privateDirectory.toAbsolutePath().resolve(FOLDER));
    int number = 0;
    for (ArtifactRef ref : refs) {
      Optional<byte[]> bytes = read(access, ref);
      if (bytes.isEmpty()) {
        entries.add(new Entry(ref, null));
        continue;
      }
      Path copy = folder.resolve(Integer.toString(++number));
      writer.write(copy, bytes.get());
      readOnly(copy, posix, "r--------");
      entries.add(new Entry(ref, copy));
    }
    readOnly(folder, posix, "r-x------");
    return entries;
  }

  /** Reads through the access; an access that fails counts as not available. */
  private static Optional<byte[]> read(ArtifactAccess access, ArtifactRef ref) {
    try {
      return access.read(ref);
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  private static void readOnly(Path path, boolean posix, String permissions) throws IOException {
    if (posix) {
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
    } else if (Files.isRegularFile(path) && !path.toFile().setWritable(false, false)) {
      throw new IOException("the copy cannot be made read-only");
    }
  }

  /**
   * The request's {@code artifacts}.
   *
   * @param entries the entries
   * @return the array
   */
  public static JsonArray toJson(List<Entry> entries) {
    return new JsonArray(entries.stream().map(e -> (JsonValue) e.toJson()).toList());
  }
}
