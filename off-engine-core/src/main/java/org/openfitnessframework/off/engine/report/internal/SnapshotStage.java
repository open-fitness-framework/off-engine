package org.openfitnessframework.off.engine.report.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingCode;
import org.openfitnessframework.off.engine.binding.ManifestDifferences;
import org.openfitnessframework.off.engine.binding.VerificationResult;
import org.openfitnessframework.off.engine.binding.internal.ManifestEntry;
import org.openfitnessframework.off.engine.binding.internal.ManifestReader;
import org.openfitnessframework.off.engine.binding.internal.ManifestWriter;
import org.openfitnessframework.off.engine.binding.internal.SnapshotException;
import org.openfitnessframework.off.engine.binding.internal.SnapshotScanner;
import org.openfitnessframework.off.engine.binding.internal.Utf8Order;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.Downloaded;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.FileTask;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.UrlRef;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.order.ManifestLocation;
import org.openfitnessframework.off.engine.order.OrderSnapshot;
import org.openfitnessframework.off.engine.order.SnapshotLocation;
import org.openfitnessframework.off.engine.report.BindingOrigin;

/**
 * Prepares the snapshot of an order before any check runs: local data is verified against its
 * binding or bound (PROJ-7); data at URLs is checked, downloaded into the job directory and
 * verified or bound while it is downloaded (PROJ-12). Every problem is a violation; nothing is
 * thrown for input problems.
 */
final class SnapshotStage {

  /**
   * The binding (verified or created), what the checks read, and where the binding came from.
   *
   * @param binding the binding
   * @param snapshot the snapshot the checks read
   * @param origin how the binding came about
   */
  record Bound(AssetBinding binding, CheckSnapshot snapshot, BindingOrigin origin) {}

  private final OffEngine engine;
  private final SnapshotDownloader downloader;

  SnapshotStage(OffEngine engine, SnapshotDownloader downloader) {
    this.engine = engine;
    this.downloader = downloader;
  }

  /**
   * Checks what can be checked without reading or downloading anything: the location form against
   * the binding ({@code KIND_MISMATCH}) and every URL against the network controls ({@code
   * DOWNLOAD_BLOCKED}, without a name lookup).
   *
   * @param snapshot the order's snapshot
   * @return the violations, empty if the snapshot can be prepared
   */
  List<EngineViolation> check(OrderSnapshot snapshot) {
    List<EngineViolation> kind = checkKind(snapshot);
    if (!kind.isEmpty()) {
      return kind;
    }
    List<UrlRef> urls = urls(snapshot);
    return urls.isEmpty() ? List.of() : downloader.preflight(urls);
  }

  /**
   * Prepares the snapshot.
   *
   * @param snapshot the order's snapshot
   * @param jobDirectory the existing job directory
   * @return the bound snapshot, or every violation
   */
  EngineValidation<Bound> prepare(OrderSnapshot snapshot, Path jobDirectory) {
    List<EngineViolation> kind = checkKind(snapshot);
    if (!kind.isEmpty()) {
      return EngineValidation.invalid(kind);
    }
    List<UrlRef> urls = urls(snapshot);
    SnapshotDownloader.Session session = null;
    if (!urls.isEmpty()) {
      List<EngineViolation> blocked = downloader.preflight(urls);
      if (!blocked.isEmpty()) {
        return EngineValidation.invalid(blocked);
      }
      try {
        session = downloader.open(jobDirectory);
      } catch (IOException e) {
        return EngineValidation.invalid(
            new EngineViolation(
                OfeCode.DOWNLOAD_FAILED.name(),
                EngineViolation.SNAPSHOT,
                "",
                "the job volume cannot be read (" + e.getClass().getSimpleName() + ")"));
      }
    }
    byte[] manifest = null;
    ManifestLocation manifestLocation = snapshot.manifest();
    if (manifestLocation != null) {
      EngineValidation<byte[]> read =
          switch (manifestLocation) {
            case ManifestLocation.Local local -> readManifest(local.path());
            case ManifestLocation.Url url -> Objects.requireNonNull(session).manifest(url.url());
          };
      if (!read.isValid()) {
        return EngineValidation.invalid(read.violations());
      }
      manifest = read.value();
    }
    return switch (snapshot.location()) {
      case SnapshotLocation.Local local -> local(snapshot, local.path(), manifest);
      case SnapshotLocation.Url url ->
          content(snapshot, url.url(), Objects.requireNonNull(session));
      case SnapshotLocation.FileList files ->
          files(snapshot, files.files(), manifest, Objects.requireNonNull(session), jobDirectory);
    };
  }

  /** A location form that does not fit the binding is refused before anything is downloaded. */
  private static List<EngineViolation> checkKind(OrderSnapshot snapshot) {
    AssetBinding binding = snapshot.binding();
    DigestKind kind = binding == null ? null : binding.digestKind();
    String problem = null;
    switch (snapshot.location()) {
      case SnapshotLocation.Url url -> {
        if (kind == DigestKind.MANIFEST) {
          problem = "a manifest binding covers a file list, but the location is one URL";
        } else if (snapshot.manifest() != null) {
          problem = "a manifest can only be given for a manifest binding";
        }
      }
      case SnapshotLocation.FileList files -> {
        if (kind == DigestKind.CONTENT) {
          problem = "a content binding covers one file, but the location is a file list";
        }
      }
      case SnapshotLocation.Local local -> {
        if (kind == DigestKind.CONTENT && snapshot.manifest() instanceof ManifestLocation.Url) {
          problem = "a manifest can only be given for a manifest binding";
        }
      }
    }
    return problem == null
        ? List.of()
        : List.of(
            EngineViolation.of(BindingCode.KIND_MISMATCH, EngineViolation.BINDING, "", problem));
  }

  private static List<UrlRef> urls(OrderSnapshot snapshot) {
    List<UrlRef> urls = new ArrayList<>();
    if (snapshot.manifest() instanceof ManifestLocation.Url url) {
      urls.add(new UrlRef(EngineViolation.MANIFEST, "", url.url()));
    }
    switch (snapshot.location()) {
      case SnapshotLocation.Url url ->
          urls.add(new UrlRef(EngineViolation.SNAPSHOT, "", url.url()));
      case SnapshotLocation.FileList files ->
          files
              .files()
              .forEach(f -> urls.add(new UrlRef(EngineViolation.SNAPSHOT, f.path(), f.url())));
      case SnapshotLocation.Local local -> {
        // nothing to download
      }
    }
    return urls;
  }

  // ------------------------------------------------------------------------------ local (PROJ-7)

  private static EngineValidation<byte[]> readManifest(Path file) {
    try {
      return EngineValidation.valid(Files.readAllBytes(file));
    } catch (NoSuchFileException e) {
      return EngineValidation.invalid(
          EngineViolation.of(
              BindingCode.NOT_FOUND,
              EngineViolation.MANIFEST,
              "",
              "the manifest file does not exist"));
    } catch (IOException e) {
      return EngineValidation.invalid(
          EngineViolation.of(
              BindingCode.UNREADABLE,
              EngineViolation.MANIFEST,
              "",
              "the manifest file cannot be read (" + e.getClass().getSimpleName() + ")"));
    }
  }

  private EngineValidation<Bound> local(
      OrderSnapshot snapshot, Path location, byte @Nullable [] manifest) {
    AssetBinding binding = snapshot.binding();
    BindingOrigin origin;
    if (binding == null) {
      EngineValidation<BindResult> bound =
          engine.bind(
              location, snapshot.assetId(), snapshot.representationId(), snapshot.snapshotId());
      if (!bound.isValid()) {
        return EngineValidation.invalid(bound.violations());
      }
      binding = bound.value().binding();
      origin = BindingOrigin.COMPUTED;
    } else {
      EngineValidation<VerificationResult> verified =
          engine.verifyBinding(location, binding, manifest);
      if (!verified.isValid()) {
        return EngineValidation.invalid(verified.violations());
      }
      if (!verified.value().match()) {
        return EngineValidation.invalid(mismatch(verified.value()));
      }
      origin = BindingOrigin.VERIFIED;
    }
    if (binding.digestKind() == DigestKind.CONTENT) {
      return EngineValidation.valid(new Bound(binding, CheckSnapshot.file(location), origin));
    }
    List<String> files = new ArrayList<>();
    try {
      SnapshotScanner.scan(location).files().forEach(f -> files.add(f.path()));
    } catch (SnapshotException e) {
      return EngineValidation.invalid(
          EngineViolation.of(
              e.code(),
              EngineViolation.SNAPSHOT,
              e.path(),
              Objects.requireNonNullElse(e.getMessage(), "")));
    }
    return EngineValidation.valid(new Bound(binding, new CheckSnapshot(location, files), origin));
  }

  private static List<EngineViolation> mismatch(VerificationResult result) {
    ManifestDifferences differences = result.differences();
    if (differences == null) {
      return List.of(difference("", "the data does not match the binding digest"));
    }
    List<EngineViolation> out = new ArrayList<>();
    differences
        .changed()
        .forEach(p -> out.add(difference(p, "the file differs from the bound manifest")));
    differences
        .added()
        .forEach(p -> out.add(difference(p, "the file is not in the bound manifest")));
    differences
        .removed()
        .forEach(p -> out.add(difference(p, "the file of the bound manifest is missing")));
    return List.copyOf(out);
  }

  private static EngineViolation difference(String path, String message) {
    return EngineViolation.of(OfeCode.BINDING_MISMATCH, EngineViolation.SNAPSHOT, path, message);
  }

  // ------------------------------------------------------------------------------ downloads

  private static EngineValidation<Bound> content(
      OrderSnapshot snapshot, String url, SnapshotDownloader.Session session) {
    EngineValidation<Downloaded> downloaded = session.content(url);
    if (!downloaded.isValid()) {
      return EngineValidation.invalid(downloaded.violations());
    }
    Downloaded file = downloaded.value();
    CheckSnapshot checks = CheckSnapshot.file(file.file());
    AssetBinding binding = snapshot.binding();
    if (binding != null) {
      if (!file.digest().equals(binding.digest())) {
        return EngineValidation.invalid(
            difference(
                "",
                "the SHA-256 of the downloaded data ("
                    + file.digest().value()
                    + ") differs from the binding digest"));
      }
      return EngineValidation.valid(new Bound(binding, checks, BindingOrigin.VERIFIED));
    }
    return bind(snapshot, DigestKind.CONTENT, file.digest())
        .map(b -> new Bound(b, checks, BindingOrigin.COMPUTED_FROM_DOWNLOAD));
  }

  private static EngineValidation<Bound> files(
      OrderSnapshot snapshot,
      List<SnapshotLocation.RemoteFile> files,
      byte @Nullable [] manifest,
      SnapshotDownloader.Session session,
      Path jobDirectory) {
    AssetBinding binding = snapshot.binding();
    Map<String, ManifestEntry> expected = null;
    if (manifest != null) {
      // a manifest is only allowed with a (manifest) binding
      AssetBinding bound = Objects.requireNonNull(binding);
      Digest manifestDigest = Digests.sha256(manifest);
      if (!manifestDigest.equals(bound.digest())) {
        return EngineValidation.invalid(
            EngineViolation.of(
                OfeCode.BINDING_MISMATCH,
                EngineViolation.MANIFEST,
                "",
                "the SHA-256 of the manifest ("
                    + manifestDigest.value()
                    + ") differs from the binding digest"));
      }
      EngineValidation<List<ManifestEntry>> entries = ManifestReader.read(manifest);
      if (!entries.isValid()) {
        return EngineValidation.invalid(entries.violations());
      }
      expected = new HashMap<>();
      for (ManifestEntry entry : entries.value()) {
        expected.put(entry.path(), entry);
      }
      List<EngineViolation> listDifferences = compareLists(files, entries.value());
      if (!listDifferences.isEmpty()) {
        return EngineValidation.invalid(listDifferences);
      }
    }
    List<FileTask> tasks = new ArrayList<>();
    for (SnapshotLocation.RemoteFile file : files) {
      tasks.add(
          new FileTask(
              file.path(), file.url(), expected == null ? null : expected.get(file.path())));
    }
    EngineValidation<List<Downloaded>> downloaded = session.files(tasks);
    if (!downloaded.isValid()) {
      return EngineValidation.invalid(downloaded.violations());
    }
    List<ManifestEntry> entries = new ArrayList<>();
    for (Downloaded file : downloaded.value()) {
      entries.add(new ManifestEntry(file.path(), file.size(), file.digest()));
    }
    entries.sort(ManifestEntry.BY_PATH);
    List<String> paths = entries.stream().map(ManifestEntry::path).toList();
    CheckSnapshot checks =
        new CheckSnapshot(jobDirectory.resolve(SnapshotDownloader.SNAPSHOT_FOLDER), paths);
    if (manifest != null) {
      return EngineValidation.valid(
          new Bound(Objects.requireNonNull(binding), checks, BindingOrigin.VERIFIED));
    }
    Digest rebuilt = Digests.sha256(ManifestWriter.write(entries));
    if (binding != null) {
      if (!rebuilt.equals(binding.digest())) {
        return EngineValidation.invalid(
            difference(
                "",
                "the manifest built from the downloaded files differs from the binding digest"));
      }
      return EngineValidation.valid(new Bound(binding, checks, BindingOrigin.VERIFIED));
    }
    return bind(snapshot, DigestKind.MANIFEST, rebuilt)
        .map(b -> new Bound(b, checks, BindingOrigin.COMPUTED_FROM_DOWNLOAD));
  }

  /** The order's file list must equal the manifest's exactly; every difference is named. */
  private static List<EngineViolation> compareLists(
      List<SnapshotLocation.RemoteFile> files, List<ManifestEntry> entries) {
    Set<String> ordered = new HashSet<>();
    files.forEach(f -> ordered.add(f.path()));
    Set<String> listed = new HashSet<>();
    entries.forEach(e -> listed.add(e.path()));
    List<String> added = new ArrayList<>();
    for (String path : ordered) {
      if (!listed.contains(path)) {
        added.add(path);
      }
    }
    List<String> removed = new ArrayList<>();
    for (String path : listed) {
      if (!ordered.contains(path)) {
        removed.add(path);
      }
    }
    added.sort(Utf8Order.INSTANCE);
    removed.sort(Utf8Order.INSTANCE);
    List<EngineViolation> out = new ArrayList<>();
    added.forEach(p -> out.add(difference(p, "the file is not in the bound manifest")));
    removed.forEach(
        p -> out.add(difference(p, "the file of the bound manifest is missing from the order")));
    return out;
  }

  private static EngineValidation<AssetBinding> bind(
      OrderSnapshot snapshot, DigestKind kind, Digest digest) {
    return EngineValidation.of(
        AssetBinding.builder()
            .assetId(snapshot.assetId())
            .representationId(snapshot.representationId())
            .snapshotId(snapshot.snapshotId())
            .digestKind(kind)
            .digest(digest)
            .build(),
        EngineViolation.BINDING);
  }
}
