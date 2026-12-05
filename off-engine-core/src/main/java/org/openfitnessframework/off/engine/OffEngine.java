package org.openfitnessframework.off.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingCode;
import org.openfitnessframework.off.engine.binding.BindingSources;
import org.openfitnessframework.off.engine.binding.ManifestDifferences;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.binding.VerificationResult;
import org.openfitnessframework.off.engine.binding.internal.FileDigester;
import org.openfitnessframework.off.engine.binding.internal.ManifestEntry;
import org.openfitnessframework.off.engine.binding.internal.ManifestReader;
import org.openfitnessframework.off.engine.binding.internal.ManifestWriter;
import org.openfitnessframework.off.engine.binding.internal.SnapshotException;
import org.openfitnessframework.off.engine.binding.internal.SnapshotScanner;
import org.openfitnessframework.off.engine.binding.internal.SnapshotScanner.LocalFile;
import org.openfitnessframework.off.engine.binding.internal.SnapshotScanner.Problem;
import org.openfitnessframework.off.engine.binding.internal.Utf8Order;

/**
 * The engine API of the OFF Engine. Adapters (CLI, HTTP) only translate between their protocol and
 * these methods.
 *
 * <p>Input problems are returned as {@link EngineValidation}, never thrown; codes are off-core's
 * violation codes and {@link BindingCode}. Instances are immutable and thread-safe.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3</a>
 */
public final class OffEngine {

  private OffEngine() {}

  /**
   * Creates an engine.
   *
   * @return the engine
   */
  public static OffEngine create() {
    return new OffEngine();
  }

  /**
   * Returns the manifest format v1 artifact (JSON Schema 2020-12) and its {@code ArtifactRef}.
   *
   * @return the artifact
   */
  public ManifestFormat manifestFormat() {
    return ManifestFormat.v1();
  }

  /**
   * Binds a file or a directory snapshot to an asset binding (OFF 0.3 §4.4).
   *
   * <p>A file gives a {@code content} binding over its bytes; a directory gives a manifest (format
   * v1, JCS) and a {@code manifest} binding over exactly the manifest bytes. Files are streamed,
   * never read into memory as a whole. Links are never followed. The ids are used exactly as given;
   * the engine never fills in or alters one.
   *
   * <p>Violation codes: off-core's {@code AssetBinding} codes for the ids (e.g. {@code
   * MISSING_MEMBER}, {@code INVALID_URI}; inputs {@code assetId}, {@code representationId}, {@code
   * snapshotId}); for the snapshot {@code NOT_FOUND}, {@code SYMLINK_NOT_FOLLOWED}, {@code
   * SPECIAL_FILE}, {@code SYMBOLIC_LINK}, {@code NON_UTF8_NAME}, {@code CASE_COLLISION} (every
   * offending entry), {@code EMPTY_SNAPSHOT}, {@code SNAPSHOT_CHANGED}, {@code UNREADABLE}.
   *
   * @param path the file or directory
   * @param assetId the asset id, an absolute URI ({@code null} = missing)
   * @param representationId the representation id, an absolute URI ({@code null} = missing)
   * @param snapshotId the snapshot id, an absolute URI ({@code null} = missing)
   * @return the binding with the manifest for directories, or the violations
   * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3,
   *     §4.4</a>
   */
  public EngineValidation<BindResult> bind(
      Path path,
      @Nullable String assetId,
      @Nullable String representationId,
      @Nullable String snapshotId) {
    Objects.requireNonNull(path, "path");
    List<EngineViolation> idViolations = checkIds(assetId, representationId, snapshotId);
    if (!idViolations.isEmpty()) {
      return EngineValidation.invalid(idViolations);
    }
    EngineValidation<BasicFileAttributes> attrs = rootAttributes(path);
    if (!attrs.isValid()) {
      return EngineValidation.invalid(attrs.violations());
    }
    try {
      if (attrs.value().isRegularFile()) {
        FileDigester.Hashed hashed = FileDigester.hash(path, "");
        return binding(assetId, representationId, snapshotId, DigestKind.CONTENT, hashed.digest())
            .map(b -> new BindResult(b, null, 1, hashed.size()));
      }
      if (!attrs.value().isDirectory()) {
        return EngineValidation.invalid(
            snapshot(BindingCode.SPECIAL_FILE, "", "the path is neither a file nor a directory"));
      }
      return bindDirectory(path, assetId, representationId, snapshotId);
    } catch (SnapshotException e) {
      return EngineValidation.invalid(snapshot(e));
    }
  }

  /**
   * Verifies a file or directory against an asset binding. Compares bytes only, never ids or
   * signatures.
   *
   * <p>For a {@code content} binding the path must be a file; the SHA-256 of its bytes is compared.
   * For a {@code manifest} binding the path must be a directory. Without a manifest, the manifest
   * is rebuilt from the directory and its digest compared; entries no manifest can list (links,
   * special files, names that are not UTF-8) make it a mismatch. With a manifest, its SHA-256 must
   * equal the binding digest ({@code MANIFEST_NOT_BOUND}, checked before the directory is read);
   * then every difference is listed per path.
   *
   * <p>Violation codes: {@code KIND_MISMATCH}, {@code MANIFEST_NOT_BOUND}, {@code NOT_FOUND},
   * {@code SYMLINK_NOT_FOLLOWED}, {@code SNAPSHOT_CHANGED}, {@code UNREADABLE}; for a malformed
   * manifest off-core's reader codes, {@code INVALID_PATH}, {@code DUPLICATE_ENTRY} and {@code
   * INVALID_MANIFEST} (input {@code manifest}).
   *
   * @param path the file or directory
   * @param binding the binding, e.g. from {@link BindingSources}
   * @param manifest the bound manifest bytes, or {@code null}
   * @return the result, or the violations when nothing can be said about the data
   * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4</a>
   */
  public EngineValidation<VerificationResult> verifyBinding(
      Path path, AssetBinding binding, byte @Nullable [] manifest) {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(binding, "binding");
    EngineValidation<BasicFileAttributes> attrs = rootAttributes(path);
    if (!attrs.isValid()) {
      return EngineValidation.invalid(attrs.violations());
    }
    boolean file = attrs.value().isRegularFile();
    boolean directory = attrs.value().isDirectory();
    DigestKind kind = binding.digestKind();
    if (kind == DigestKind.CONTENT && !file) {
      return kindMismatch("a content binding covers one file, but the path is not a file");
    }
    if (kind == DigestKind.MANIFEST && !directory) {
      return kindMismatch("a manifest binding covers a directory, but the path is not a directory");
    }
    if (kind == DigestKind.CONTENT && manifest != null) {
      return kindMismatch("a manifest can only be given for a manifest binding");
    }
    try {
      if (kind == DigestKind.CONTENT) {
        Digest actual = FileDigester.hash(path, "").digest();
        return EngineValidation.valid(
            new VerificationResult(
                actual.equals(binding.digest()), kind, binding.digest(), actual, null));
      }
      return manifest == null
          ? verifyRebuilt(path, binding)
          : verifyWithManifest(path, binding, manifest);
    } catch (SnapshotException e) {
      return EngineValidation.invalid(snapshot(e));
    }
  }

  // ---------------------------------------------------------------- bind

  private EngineValidation<BindResult> bindDirectory(
      Path dir,
      @Nullable String assetId,
      @Nullable String representationId,
      @Nullable String snapshotId)
      throws SnapshotException {
    SnapshotScanner.Scan scan = SnapshotScanner.scan(dir);
    List<Problem> problems = new ArrayList<>(scan.problems());
    problems.addAll(SnapshotScanner.caseCollisions(scan.files()));
    if (!problems.isEmpty()) {
      problems.sort((a, b) -> Utf8Order.INSTANCE.compare(a.path(), b.path()));
      return EngineValidation.invalid(
          problems.stream().map(p -> snapshot(p.code(), p.path(), p.message())).toList());
    }
    if (scan.files().isEmpty()) {
      return EngineValidation.invalid(
          snapshot(BindingCode.EMPTY_SNAPSHOT, "", "the directory contains no file"));
    }
    List<ManifestEntry> entries = hashAll(scan.files());
    byte[] bytes = ManifestWriter.write(entries);
    long total = entries.stream().mapToLong(ManifestEntry::size).sum();
    return binding(
            assetId, representationId, snapshotId, DigestKind.MANIFEST, Digests.sha256(bytes))
        .map(b -> new BindResult(b, bytes, entries.size(), total));
  }

  private static List<ManifestEntry> hashAll(List<LocalFile> files) throws SnapshotException {
    List<ManifestEntry> entries = new ArrayList<>(files.size());
    for (LocalFile f : files) {
      FileDigester.Hashed hashed = FileDigester.hash(f.file(), f.path());
      entries.add(new ManifestEntry(f.path(), hashed.size(), hashed.digest()));
    }
    return entries;
  }

  private static List<EngineViolation> checkIds(
      @Nullable String assetId, @Nullable String representationId, @Nullable String snapshotId) {
    List<EngineViolation> out = new ArrayList<>();
    checkId(EngineViolation.ASSET_ID, assetId, out);
    checkId(EngineViolation.REPRESENTATION_ID, representationId, out);
    checkId(EngineViolation.SNAPSHOT_ID, snapshotId, out);
    return out;
  }

  /** The id rules of off-core's {@code AssetBinding} (§4.4), reported per id. */
  private static void checkId(String input, @Nullable String value, List<EngineViolation> out) {
    if (value == null) {
      out.add(
          new EngineViolation(
              ViolationCode.MISSING_MEMBER.name(), input, "", "missing member " + input));
      return;
    }
    Uris.checkAbsolute(value, "").violations().forEach(v -> out.add(EngineViolation.of(v, input)));
  }

  private static EngineValidation<AssetBinding> binding(
      @Nullable String assetId,
      @Nullable String representationId,
      @Nullable String snapshotId,
      DigestKind kind,
      Digest digest) {
    return EngineValidation.of(
        AssetBinding.builder()
            .assetId(assetId)
            .representationId(representationId)
            .snapshotId(snapshotId)
            .digestKind(kind)
            .digest(digest)
            .build(),
        EngineViolation.BINDING);
  }

  // ---------------------------------------------------------------- verify

  private static EngineValidation<VerificationResult> verifyRebuilt(Path dir, AssetBinding binding)
      throws SnapshotException {
    SnapshotScanner.Scan scan = SnapshotScanner.scan(dir);
    if (!scan.problems().isEmpty()) {
      return EngineValidation.valid(
          new VerificationResult(false, DigestKind.MANIFEST, binding.digest(), null, null));
    }
    Digest actual = Digests.sha256(ManifestWriter.write(hashAll(scan.files())));
    return EngineValidation.valid(
        new VerificationResult(
            actual.equals(binding.digest()), DigestKind.MANIFEST, binding.digest(), actual, null));
  }

  private static EngineValidation<VerificationResult> verifyWithManifest(
      Path dir, AssetBinding binding, byte[] manifest) throws SnapshotException {
    Digest manifestDigest = Digests.sha256(manifest);
    if (!manifestDigest.equals(binding.digest())) {
      return EngineValidation.invalid(
          EngineViolation.of(
              BindingCode.MANIFEST_NOT_BOUND,
              EngineViolation.MANIFEST,
              "",
              "the SHA-256 of the manifest ("
                  + manifestDigest.value()
                  + ") differs from the binding digest ("
                  + binding.digest().value()
                  + ")"));
    }
    EngineValidation<List<ManifestEntry>> read = ManifestReader.read(manifest);
    if (!read.isValid()) {
      return EngineValidation.invalid(read.violations());
    }
    Map<String, ManifestEntry> expected = new HashMap<>();
    read.value().forEach(e -> expected.put(e.path(), e));
    SnapshotScanner.Scan scan = SnapshotScanner.scan(dir);

    List<String> changed = new ArrayList<>();
    List<String> added = new ArrayList<>();
    Set<String> present = new HashSet<>();
    for (Problem foreign : scan.problems()) {
      present.add(foreign.path());
      (expected.containsKey(foreign.path()) ? changed : added).add(foreign.path());
    }
    for (LocalFile local : scan.files()) {
      present.add(local.path());
      ManifestEntry entry = expected.get(local.path());
      if (entry == null) {
        added.add(local.path());
      } else if (entry.size() != local.size()) {
        changed.add(local.path()); // EC-3: no hashing needed
      } else if (!FileDigester.hash(local.file(), local.path()).digest().equals(entry.digest())) {
        changed.add(local.path());
      }
    }
    List<String> removed = new ArrayList<>();
    for (ManifestEntry entry : read.value()) {
      if (!present.contains(entry.path())) {
        removed.add(entry.path());
      }
    }
    changed.sort(Utf8Order.INSTANCE);
    added.sort(Utf8Order.INSTANCE);
    removed.sort(Utf8Order.INSTANCE);
    ManifestDifferences differences = new ManifestDifferences(changed, added, removed);
    return EngineValidation.valid(
        new VerificationResult(
            differences.isEmpty(), DigestKind.MANIFEST, binding.digest(), null, differences));
  }

  // ---------------------------------------------------------------- shared

  private static EngineValidation<BasicFileAttributes> rootAttributes(Path path) {
    BasicFileAttributes attrs;
    try {
      attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    } catch (IOException e) {
      return Files.exists(path, LinkOption.NOFOLLOW_LINKS)
          ? EngineValidation.invalid(snapshot(FileDigester.unreadable("", e)))
          : EngineValidation.invalid(
              snapshot(BindingCode.NOT_FOUND, "", "the path does not exist"));
    }
    if (attrs.isSymbolicLink()) {
      return EngineValidation.invalid(
          snapshot(
              BindingCode.SYMLINK_NOT_FOLLOWED,
              "",
              "the path is a symbolic link; links are never followed"));
    }
    return EngineValidation.valid(attrs);
  }

  private static <T> EngineValidation<T> kindMismatch(String message) {
    return EngineValidation.invalid(
        EngineViolation.of(BindingCode.KIND_MISMATCH, EngineViolation.BINDING, "", message));
  }

  private static EngineViolation snapshot(BindingCode code, String path, String message) {
    return EngineViolation.of(code, EngineViolation.SNAPSHOT, path, message);
  }

  private static EngineViolation snapshot(SnapshotException e) {
    return snapshot(e.code(), e.path(), Objects.requireNonNullElse(e.getMessage(), ""));
  }
}
