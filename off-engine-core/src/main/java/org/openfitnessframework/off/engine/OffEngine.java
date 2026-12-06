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
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.model.FitnessProfile;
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
import org.openfitnessframework.off.engine.execution.CheckRunner;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.report.AssessmentResult;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.report.MethodDocument;
import org.openfitnessframework.off.engine.report.internal.Assessor;

/**
 * The engine API of the OFF Engine. Adapters (CLI, HTTP) only translate between their protocol and
 * these methods.
 *
 * <p>Input problems are returned as {@link EngineValidation}, never thrown; codes are off-core's
 * violation codes, {@link BindingCode} and {@link OfeCode}. Instances are immutable and
 * thread-safe.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3</a>
 */
public final class OffEngine {

  private final @Nullable Assessor assessor;

  private OffEngine(@Nullable AssessmentSetup setup, @Nullable CheckRunner runner) {
    this.assessor = setup == null ? null : new Assessor(this, setup, runner);
  }

  /**
   * Creates an engine that binds and verifies bindings, but cannot assess.
   *
   * @return the engine
   */
  public static OffEngine create() {
    return new OffEngine(null, null);
  }

  /**
   * Creates an engine that can also assess orders, with everything loaded and checked at startup.
   *
   * @param setup the registry, execution settings, issuer, signing key, check configuration,
   *     artifact directories, clock, id generator and work directory
   * @return the engine
   */
  public static OffEngine create(AssessmentSetup setup) {
    return new OffEngine(Objects.requireNonNull(setup, "setup"), null);
  }

  /**
   * Creates an engine that can also assess orders and runs every check through the given runner,
   * e.g. the check runner of the HTTP service (PROJ-14). Every raw result the runner reports is
   * judged exactly like the result of a check in this process.
   *
   * @param setup the registry, execution settings, issuer, signing key, check configuration,
   *     artifact directories, clock, id generator and work directory
   * @param runner where the checks run
   * @return the engine
   */
  public static OffEngine create(AssessmentSetup setup, CheckRunner runner) {
    return new OffEngine(
        Objects.requireNonNull(setup, "setup"), Objects.requireNonNull(runner, "runner"));
  }

  /**
   * Returns the order format v1 artifact (JSON Schema 2020-12) and its {@code ArtifactRef}.
   *
   * @return the artifact
   */
  public OrderFormat orderFormat() {
    return OrderFormat.v1();
  }

  /**
   * Returns the OFE's method artifact v1, named by every report as {@code assessment.method}.
   *
   * @return the artifact
   */
  public MethodDocument method() {
    return MethodDocument.v1();
  }

  /**
   * Pins a profile file: its {@code id} and the SHA-256 of its exact bytes. Used when a profile is
   * given only as a file.
   *
   * <p>Violation codes (input {@code profile}): the codes of off-core's strict profile reader (e.g.
   * {@code JSON_SYNTAX}, {@code MISSING_MEMBER}, {@code UNSUPPORTED_EXTENSION}).
   *
   * @param profile the profile bytes
   * @return the reference, or the violations of the profile
   * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3,
   *     §5.1</a>
   */
  public EngineValidation<ArtifactRef> profileRef(byte[] profile) {
    Objects.requireNonNull(profile, "profile");
    byte[] bytes = profile.clone();
    return EngineValidation.of(FitnessProfile.read(bytes), EngineViolation.PROFILE)
        .map(p -> new ArtifactRef(p.id(), Digests.sha256(bytes)));
  }

  /**
   * Assesses an order: see {@link #assess(Order, byte[])} without a profile file.
   *
   * @param order the order
   * @return the issued report with its stored evidence files and binding, or the violations
   * @throws IllegalStateException if this engine was created without a setup, or if the report
   *     cannot be built, validated, stored, signed or verified
   */
  public EngineValidation<AssessmentResult> assess(Order order) {
    return assess(order, null);
  }

  /**
   * Assesses an order and returns the signed report (OFF 0.3 §6).
   *
   * <p>Everything that can reject the order happens before any check runs, in this order: {@code
   * corrects} ({@code INVALID_CORRECTS}); the profile, resolved only from {@code profileFile} and
   * the artifact directories and checked by digest ({@code ARTIFACT_NOT_FOUND}, {@code
   * DIGEST_MISMATCH}, {@code RESOURCE_LIMIT}, {@code PROFILE_ID_MISMATCH}, off-core's profile codes
   * such as {@code UNSUPPORTED_EXTENSION}); the snapshot, verified against its binding ({@code
   * BINDING_MISMATCH} per changed, added or removed path, or the codes of {@link #verifyBinding})
   * or bound ({@link #bind}); the statements (codes of the execution API such as {@code
   * SCHEMA_VIOLATION}, {@code INVALID_LOCAL_ID}, {@code DUPLICATE_LOCAL_ID}, with pointers into the
   * order or the profile). Then every statement runs (one record per statement, in order; record id
   * = requirement id, definition and parameters copied verbatim; the {@code condition} is never
   * read; a definition without a registered check gives an {@code earl:untested} test record with
   * {@code NO_CHECK}). The report body is built (method, tools, configuration, issuer, ids and
   * validity), each check's definition plug-in runs once on the final report context (a rejected
   * record is replaced with {@code CHECK_OUTPUT_INVALID}), the body is validated completely, signed
   * and the JWS verified with the public key of the signing key.
   *
   * <p>Evidence and size limits (PROJ-8): a record whose {@code details} exceed {@code
   * maxDetailsBytes} is replaced ({@code CHECK_OUTPUT_INVALID} with {@code DETAILS_TOO_LARGE}).
   * With evidence off, evidence files are discarded and the report has {@code "evidence": []}. With
   * evidence on, a record with a file above {@code maxEvidenceFileBytes}, or whose new distinct
   * files would take the report above {@code maxEvidenceBytesPerReport}, is replaced ({@code
   * EVIDENCE_TOO_LARGE}) and its files dropped; every other file becomes an evidence item ({@code
   * e1}, {@code e2}, … in order of first use; {@code resource.id} = {@code href} = {@code
   * evidenceBaseUrl} + SHA-256 hex), one per distinct combination of bytes, media type, role and
   * description. Before signing, the exact size of the JWS is checked against {@code
   * maxReportBytes}, and every evidence file is stored write-once in the evidence store and
   * verified. The OFE never adds evidence of its own and never deletes evidence.
   *
   * <p>Downloads (PROJ-12): data at URLs ({@code snapshot.location} {@code {"url"}} or {@code
   * {"files"}}, {@code snapshot.manifest} {@code {"url"}}) is downloaded into the job directory
   * under the network controls of the setup's {@link
   * org.openfitnessframework.off.engine.download.DownloadSettings} before any check runs: every URL
   * is checked first ({@code DOWNLOAD_BLOCKED}: not {@code https}, user info, a port other than 443
   * or a blocked address that the allowlist does not cover, also after a redirect), then downloaded
   * with retries, size and time limits ({@code DOWNLOAD_FAILED}, {@code DOWNLOAD_TOO_LARGE}, {@code
   * DOWNLOAD_TIMEOUT}) and verified against the binding ({@code BINDING_MISMATCH} per affected
   * path, or for the whole snapshot). A location form that does not fit the binding is refused with
   * {@code KIND_MISMATCH}. The job directory with all downloads is deleted at the end of every
   * assessment.
   *
   * @param order the order
   * @param profileFile the bytes of a profile file, asked before the artifact directories, or
   *     {@code null}
   * @return the issued report (JWS bytes, credential, {@code ArtifactRef}) with the list of its
   *     stored evidence files, the binding it names and how that binding came about (given and
   *     verified, computed from local data, or computed from the downloaded bytes; PROJ-12 AC-4),
   *     or the violations of the order; then no check ran and nothing was signed
   * @throws IllegalStateException if this engine was created without a setup, or if the report
   *     cannot be built, validated, signed or verified (nothing is returned then)
   * @throws org.openfitnessframework.off.engine.AssessmentFailedException (an {@code
   *     IllegalStateException}) with {@code REPORT_TOO_LARGE}, {@code EVIDENCE_STORE_CORRUPT} or
   *     {@code EVIDENCE_STORE_FAILED}: no report is issued
   * @throws java.io.UncheckedIOException if the work directory cannot be created
   * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §4.4,
   *     §5.2, §6, §8.1, §10.2, §13</a>
   */
  public EngineValidation<AssessmentResult> assess(Order order, byte @Nullable [] profileFile) {
    Objects.requireNonNull(order, "order");
    if (assessor == null) {
      throw new IllegalStateException(
          "this engine cannot assess; create it with OffEngine.create(AssessmentSetup)");
    }
    return assessor.assess(order, profileFile);
  }

  /**
   * Assesses an order in a job directory the caller owns: see {@link #assess(Order, byte[])}.
   *
   * <p>Used by the HTTP service, which runs every job in its own directory and deletes it when the
   * job ends or is cancelled. The directory is emptied and deleted at the end of the assessment as
   * well; unlike {@link #assess(Order, byte[])}, no JVM shutdown cleanup is registered for it, so a
   * service can let running jobs finish while it shuts down.
   *
   * @param order the order
   * @param profileFile the bytes of a profile file, or {@code null}
   * @param jobDirectory an existing, empty directory for this assessment
   * @return the issued report, or the violations of the order
   * @throws IllegalStateException if this engine was created without a setup, or if the report
   *     cannot be built, validated, signed or verified
   */
  public EngineValidation<AssessmentResult> assess(
      Order order, byte @Nullable [] profileFile, Path jobDirectory) {
    Objects.requireNonNull(order, "order");
    Objects.requireNonNull(jobDirectory, "jobDirectory");
    return assessor().assess(order, profileFile, jobDirectory);
  }

  /**
   * Checks an order without downloading data or running a check, so that a service can reject it
   * synchronously: {@code corrects} ({@code INVALID_CORRECTS}), the profile (resolved from the
   * artifact directories and checked by digest, e.g. {@code ARTIFACT_NOT_FOUND}, {@code
   * DIGEST_MISMATCH}), the statements (e.g. {@code SCHEMA_VIOLATION}, {@code DUPLICATE_LOCAL_ID}),
   * the location form ({@code KIND_MISMATCH}) and every URL under the network controls of PROJ-12
   * ({@code DOWNLOAD_BLOCKED}; no name lookup). The same checks run again in {@link #assess}; an
   * order that passes here can still be rejected there for what needs the data ({@code
   * DOWNLOAD_FAILED}, {@code BINDING_MISMATCH}, …).
   *
   * @param order the order
   * @return every violation found (the violation lists of {@link #assess}), empty if the order can
   *     be assessed
   * @throws IllegalStateException if this engine was created without a setup
   * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §5.2</a>
   */
  public List<EngineViolation> validate(Order order) {
    Objects.requireNonNull(order, "order");
    return assessor().validate(order);
  }

  private Assessor assessor() {
    if (assessor == null) {
      throw new IllegalStateException(
          "this engine cannot assess; create it with OffEngine.create(AssessmentSetup)");
    }
    return assessor;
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
