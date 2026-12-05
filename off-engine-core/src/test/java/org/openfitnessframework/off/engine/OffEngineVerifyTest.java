package org.openfitnessframework.off.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openfitnessframework.off.engine.SnapshotFiles.write;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.Normalizer;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingTestData;
import org.openfitnessframework.off.engine.binding.ManifestDifferences;
import org.openfitnessframework.off.engine.binding.VerificationResult;

class OffEngineVerifyTest {

  private static final byte @Nullable [] NONE = null;

  @TempDir Path tmp;

  private final OffEngine engine = OffEngine.create();
  private Path dir;
  private Path file;
  private AssetBinding dirBinding;
  private AssetBinding fileBinding;
  private byte[] manifest;

  @BeforeEach
  void bindSnapshot() throws IOException {
    dir = Files.createDirectory(tmp.resolve("snap"));
    write(dir.resolve("a.csv"), "id\n1\n");
    write(dir.resolve("b/c.csv"), "id\n2\n");
    write(dir.resolve("b/d.csv"), "id\n3\n");
    write(dir.resolve(".hidden"), "h");
    BindResult bound = bind(dir);
    dirBinding = bound.binding();
    manifest = Objects.requireNonNull(bound.manifest());
    file = write(tmp.resolve("single.csv"), "single\n");
    fileBinding = bind(file).binding();
  }

  private BindResult bind(Path path) {
    return engine
        .bind(path, "https://x.example/a", "https://x.example/r", "https://x.example/s")
        .value();
  }

  private VerificationResult verify(Path path, AssetBinding binding, byte @Nullable [] m) {
    return engine.verifyBinding(path, binding, m).value();
  }

  private static ManifestDifferences diffs(VerificationResult result) {
    return Objects.requireNonNull(result.differences());
  }

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream().map(EngineViolation::code).toList();
  }

  @Test
  void contentMatchAndMismatch() throws IOException {
    VerificationResult ok = verify(file, fileBinding, null);
    assertThat(ok.match()).isTrue();
    assertThat(ok.digestKind()).isEqualTo(DigestKind.CONTENT);
    assertThat(ok.actual()).isEqualTo(fileBinding.digest());
    write(file, "single!\n");
    VerificationResult bad = verify(file, fileBinding, null);
    assertThat(bad.match()).isFalse();
    assertThat(bad.expected()).isEqualTo(fileBinding.digest());
    assertThat(bad.actual()).isNotEqualTo(fileBinding.digest());
  }

  @Test
  void unchangedDirectoryMatchesWithAndWithoutManifest() {
    VerificationResult rebuilt = verify(dir, dirBinding, null);
    assertThat(rebuilt.match()).isTrue();
    assertThat(rebuilt.actual()).isEqualTo(dirBinding.digest());
    assertThat(rebuilt.differences()).isNull();
    VerificationResult listed = verify(dir, dirBinding, manifest);
    assertThat(listed.match()).isTrue();
    assertThat(listed.differences()).isNotNull();
    assertThat(diffs(listed).isEmpty()).isTrue();
  }

  @Test
  void oneChangedByteIsReportedAsChanged() throws IOException {
    write(dir.resolve("b/c.csv"), "id\n9\n"); // same size, other byte
    assertDifference(List.of("b/c.csv"), List.of(), List.of());
  }

  @Test
  void oneAddedFileIsReportedAsAdded() throws IOException {
    write(dir.resolve("b/new.csv"), "x");
    assertDifference(List.of(), List.of("b/new.csv"), List.of());
  }

  @Test
  void oneRemovedFileIsReportedAsRemoved() throws IOException {
    Files.delete(dir.resolve(".hidden"));
    assertDifference(List.of(), List.of(), List.of(".hidden"));
  }

  @Test
  void allDifferencesAreListedSortedByPath() throws IOException {
    write(dir.resolve("z.csv"), "z");
    write(dir.resolve("A.csv"), "A");
    Files.delete(dir.resolve("b/d.csv"));
    write(dir.resolve("a.csv"), "longer content");
    write(dir.resolve("b/c.csv"), "id\n0\n");
    assertDifference(List.of("a.csv", "b/c.csv"), List.of("A.csv", "z.csv"), List.of("b/d.csv"));
  }

  private void assertDifference(List<String> changed, List<String> added, List<String> removed) {
    VerificationResult listed = verify(dir, dirBinding, manifest);
    assertThat(listed.match()).isFalse();
    assertThat(listed.actual()).isNull();
    assertThat(listed.differences()).isEqualTo(new ManifestDifferences(changed, added, removed));
    VerificationResult rebuilt = verify(dir, dirBinding, null);
    assertThat(rebuilt.match()).isFalse();
    assertThat(rebuilt.actual()).isNotNull().isNotEqualTo(dirBinding.digest());
  }

  @Test
  void sizeChangeIsReportedWithoutHashing() throws IOException {
    assumeTrue(!SnapshotFiles.windows() && !SnapshotFiles.root());
    Path changed = write(dir.resolve("a.csv"), "a much longer content");
    Files.setPosixFilePermissions(changed, PosixFilePermissions.fromString("---------"));
    try {
      // unreadable, but the size already shows the change; the other files are still hashed
      write(dir.resolve("b/c.csv"), "id\n7\n");
      VerificationResult result = verify(dir, dirBinding, manifest);
      assertThat(diffs(result).changed()).containsExactly("a.csv", "b/c.csv");
    } finally {
      Files.setPosixFilePermissions(changed, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void unreadableFileWithSameSizeStopsVerification() throws IOException {
    assumeTrue(!SnapshotFiles.windows() && !SnapshotFiles.root());
    Path f = dir.resolve("a.csv");
    Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("---------"));
    try {
      assertThat(codes(engine.verifyBinding(dir, dirBinding, manifest)))
          .containsExactly("UNREADABLE");
      assertThat(codes(engine.verifyBinding(dir, dirBinding, NONE))).containsExactly("UNREADABLE");
    } finally {
      Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void otherNormalisationIsRemovedPlusAdded() throws IOException {
    Path nfc = write(dir.resolve(Normalizer.normalize("ä.csv", Normalizer.Form.NFC)), "u");
    BindResult bound = bind(dir);
    Files.delete(nfc);
    String nfd = Normalizer.normalize("ä.csv", Normalizer.Form.NFD);
    write(dir.resolve(nfd), "u");
    VerificationResult result =
        verify(dir, bound.binding(), Objects.requireNonNull(bound.manifest()));
    assertThat(diffs(result).added()).containsExactly(nfd);
    assertThat(diffs(result).removed()).containsExactly(nfc.getFileName().toString());
  }

  @Test
  void foreignEntriesAreAddedOrChanged() throws IOException {
    assumeTrue(!SnapshotFiles.windows());
    Files.createSymbolicLink(dir.resolve("link"), dir.resolve("a.csv"));
    Files.delete(dir.resolve(".hidden"));
    Files.createSymbolicLink(dir.resolve(".hidden"), dir.resolve("a.csv"));
    VerificationResult listed = verify(dir, dirBinding, manifest);
    assertThat(listed.differences())
        .isEqualTo(new ManifestDifferences(List.of(".hidden"), List.of("link"), List.of()));
    VerificationResult rebuilt = verify(dir, dirBinding, null);
    assertThat(rebuilt.match()).isFalse();
    assertThat(rebuilt.actual()).isNull();
  }

  @Test
  void manifestThatIsNotBoundStopsBeforeTheData() {
    byte[] other = manifest.clone();
    other[other.length - 2] = 'X';
    EngineValidation<VerificationResult> result =
        engine.verifyBinding(tmp.resolve("does-not-matter"), dirBinding, other);
    // the path does not exist: NOT_FOUND comes first, so use the real directory
    assertThat(codes(result)).containsExactly("NOT_FOUND");
    EngineValidation<VerificationResult> notBound = engine.verifyBinding(dir, dirBinding, other);
    assertThat(codes(notBound)).containsExactly("MANIFEST_NOT_BOUND");
    assertThat(notBound.violations().getFirst().input()).isEqualTo("manifest");
  }

  @Test
  void manifestNotBoundEvenIfTheDirectoryCannotBeRead() throws IOException {
    assumeTrue(!SnapshotFiles.windows() && !SnapshotFiles.root());
    Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("---------"));
    try {
      byte[] other = "{}".getBytes(StandardCharsets.UTF_8);
      assertThat(codes(engine.verifyBinding(dir, dirBinding, other)))
          .containsExactly("MANIFEST_NOT_BOUND");
    } finally {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
    }
  }

  @Test
  void boundButMalformedManifestIsInvalidInput() {
    byte[] bad = "{\"files\":[]}".getBytes(StandardCharsets.UTF_8);
    AssetBinding binding = BindingTestData.binding(DigestKind.MANIFEST, Digests.sha256(bad));
    EngineValidation<VerificationResult> result = engine.verifyBinding(dir, binding, bad);
    assertThat(codes(result)).containsExactly("MISSING_MEMBER", "EMPTY_ARRAY");
  }

  @Test
  void kindMustFitThePath() {
    assertThat(codes(engine.verifyBinding(dir, fileBinding, NONE)))
        .containsExactly("KIND_MISMATCH");
    assertThat(codes(engine.verifyBinding(file, dirBinding, NONE)))
        .containsExactly("KIND_MISMATCH");
    assertThat(codes(engine.verifyBinding(file, fileBinding, manifest)))
        .containsExactly("KIND_MISMATCH");
  }

  @Test
  void symlinkPathIsNotFollowed() throws IOException {
    Path link = Files.createSymbolicLink(tmp.resolve("link"), file);
    assertThat(codes(engine.verifyBinding(link, fileBinding, NONE)))
        .containsExactly("SYMLINK_NOT_FOLLOWED");
  }

  @Test
  void emptyDirectoryIsAMismatchNotAnError() throws IOException {
    Path empty = Files.createDirectory(tmp.resolve("empty"));
    assertThat(verify(empty, dirBinding, null).match()).isFalse();
    VerificationResult listed = verify(empty, dirBinding, manifest);
    assertThat(diffs(listed).removed()).hasSize(4);
  }
}
