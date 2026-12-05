package org.openfitnessframework.off.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingTestData;
import org.openfitnessframework.off.engine.binding.ManifestSchemaTest;

class OffEngineBindTest {

  static final String ASSET = "https://data.example.org/a";
  static final String REPRESENTATION = "https://data.example.org/a/csv";
  static final String SNAPSHOT = "urn:example:snapshot:1";

  /** SHA-256 of the committed fixture manifest, computed independently of the engine. */
  static final String FIXTURE_DIGEST =
      "17674087d92bfe064b842a428cbc43e283856f112f736381b4563d924ad3f8c2";

  static final Path FIXTURE = Path.of("src/test/resources/binding/fixture");

  @TempDir Path tmp;

  private final OffEngine engine = OffEngine.create();

  private EngineValidation<BindResult> bind(Path path) {
    return engine.bind(path, ASSET, REPRESENTATION, SNAPSHOT);
  }

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream().map(EngineViolation::code).toList();
  }

  @Test
  void fileGivesContentBindingOverItsBytes() throws IOException {
    Path file = write(tmp.resolve("data.csv"), "id\n1\n");
    BindResult result = bind(file).value();
    assertThat(result.binding().digestKind()).isEqualTo(DigestKind.CONTENT);
    assertThat(result.binding().digest())
        .isEqualTo(Digests.sha256("id\n1\n".getBytes(StandardCharsets.UTF_8)));
    assertThat(result.binding().assetId()).isEqualTo(ASSET);
    assertThat(result.binding().representationId()).isEqualTo(REPRESENTATION);
    assertThat(result.binding().snapshotId()).isEqualTo(SNAPSHOT);
    assertThat(result.manifest()).isNull();
    assertThat(result.fileCount()).isEqualTo(1);
    assertThat(result.totalSize()).isEqualTo(5);
  }

  @Test
  void zeroByteFileHasTheDigestOfTheEmptyInput() throws IOException {
    Path file = Files.createFile(tmp.resolve("empty"));
    assertThat(bind(file).value().binding().digest().value())
        .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  }

  @Test
  void fixtureGivesTheKnownManifestBytesAndDigest() {
    BindResult result = bind(FIXTURE).value();
    assertThat(result.manifest()).isEqualTo(BindingTestData.resource("fixture-manifest.json"));
    assertThat(result.binding().digestKind()).isEqualTo(DigestKind.MANIFEST);
    assertThat(result.binding().digest().value()).isEqualTo(FIXTURE_DIGEST);
    assertThat(result.fileCount()).isEqualTo(10);
  }

  @Test
  void manifestValidatesAgainstTheSchema() throws IOException {
    write(tmp.resolve("a/b.txt"), "b");
    write(tmp.resolve("c.txt"), "c");
    byte[] manifest = Objects.requireNonNull(bind(tmp).value().manifest());
    assertThat(ManifestSchemaTest.validateBytes(manifest)).isEmpty();
    assertThat(new String(manifest, StandardCharsets.UTF_8))
        .isEqualTo(
            "{\"files\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + Digests.sha256("b".getBytes(StandardCharsets.UTF_8)).value()
                + "\"},\"path\":\"a/b.txt\",\"size\":1},{\"digest\":{\"algorithm\":\"sha-256\","
                + "\"value\":\""
                + Digests.sha256("c".getBytes(StandardCharsets.UTF_8)).value()
                + "\"},\"path\":\"c.txt\",\"size\":1}],\"format\":"
                + "\"https://open-fitness-framework.org/ofe/manifest-format/v1\"}");
  }

  @Test
  void sameContentCreatedInAnotherOrderGivesTheSameDigest() throws IOException {
    Path one = Files.createDirectory(tmp.resolve("one"));
    Path two = Files.createDirectory(tmp.resolve("two"));
    List<String> names = List.of("b.txt", "a/z.txt", "a/y.txt", "😀", "ﬀ", "A");
    for (String name : names) {
      write(one.resolve(name), name);
    }
    for (String name : names.reversed()) {
      write(two.resolve(name), name);
    }
    assertThat(bind(one).value().binding().digest())
        .isEqualTo(bind(two).value().binding().digest());
  }

  @Test
  void hiddenFilesAreIncluded() throws IOException {
    write(tmp.resolve(".DS_Store"), "x");
    write(tmp.resolve(".git/HEAD"), "ref");
    write(tmp.resolve("data.csv"), "1");
    String manifest =
        new String(Objects.requireNonNull(bind(tmp).value().manifest()), StandardCharsets.UTF_8);
    assertThat(manifest).contains("\"path\":\".DS_Store\"", "\"path\":\".git/HEAD\"");
    assertThat(bind(tmp).value().fileCount()).isEqualTo(3);
  }

  @Test
  void pathsAreStoredWithoutUnicodeNormalisation() throws IOException {
    String nfd = Normalizer.normalize("ä.txt", Normalizer.Form.NFD);
    write(tmp.resolve(nfd), "x");
    String manifest =
        new String(Objects.requireNonNull(bind(tmp).value().manifest()), StandardCharsets.UTF_8);
    assertThat(manifest).contains("\"path\":\"" + nfd + "\"");
  }

  @Test
  void missingAndInvalidIdsAreReportedWithOffCoreCodes() throws IOException {
    Path file = write(tmp.resolve("f"), "x");
    EngineValidation<BindResult> result = engine.bind(file, null, "not a uri", "relative/path");
    assertThat(result.isValid()).isFalse();
    assertThat(result.violations())
        .extracting(EngineViolation::input, EngineViolation::code)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("assetId", "MISSING_MEMBER"),
            org.assertj.core.groups.Tuple.tuple("representationId", "INVALID_URI"),
            org.assertj.core.groups.Tuple.tuple("snapshotId", "INVALID_URI"));
  }

  @Test
  void idsAreCheckedBeforeTheData() {
    EngineValidation<BindResult> result =
        engine.bind(tmp.resolve("missing"), ASSET, REPRESENTATION, null);
    assertThat(codes(result)).containsExactly("MISSING_MEMBER");
  }

  @Test
  void emptyDirectoryIsAnEmptySnapshot() throws IOException {
    assertThat(codes(bind(tmp))).containsExactly("EMPTY_SNAPSHOT");
    Files.createDirectories(tmp.resolve("a/b"));
    Files.createDirectories(tmp.resolve("c"));
    assertThat(codes(bind(tmp))).containsExactly("EMPTY_SNAPSHOT");
  }

  @Test
  void missingPathIsNotFound() {
    assertThat(codes(bind(tmp.resolve("nope")))).containsExactly("NOT_FOUND");
  }

  @Test
  void rootSymlinkIsNotFollowed() throws IOException {
    Path target = write(tmp.resolve("t"), "x");
    Path link = Files.createSymbolicLink(tmp.resolve("link"), target);
    assertThat(codes(bind(link))).containsExactly("SYMLINK_NOT_FOLLOWED");
  }

  @Test
  void everyForbiddenEntryIsNamed() throws Exception {
    assumeTrue(!SnapshotFiles.windows());
    Path dir = Files.createDirectory(tmp.resolve("snap"));
    write(dir.resolve("ok.txt"), "ok");
    Files.createSymbolicLink(dir.resolve("link-to-file"), dir.resolve("ok.txt"));
    Files.createDirectory(dir.resolve("sub"));
    Files.createSymbolicLink(dir.resolve("sub/link-to-dir"), tmp);
    SnapshotFiles.socket(dir.resolve("sock"));
    write(dir.resolve("Case.txt"), "1");
    write(dir.resolve("case.TXT"), "2");
    assumeTrue(SnapshotFiles.nonUtf8File(dir));

    EngineValidation<BindResult> result = bind(dir);
    assertThat(result.violations())
        .extracting(EngineViolation::location, EngineViolation::code)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("Case.txt", "CASE_COLLISION"),
            org.assertj.core.groups.Tuple.tuple("bad�name", "NON_UTF8_NAME"),
            org.assertj.core.groups.Tuple.tuple("case.TXT", "CASE_COLLISION"),
            org.assertj.core.groups.Tuple.tuple("link-to-file", "SYMBOLIC_LINK"),
            org.assertj.core.groups.Tuple.tuple("sock", "SPECIAL_FILE"),
            org.assertj.core.groups.Tuple.tuple("sub/link-to-dir", "SYMBOLIC_LINK"));
    assertThat(result.violations()).allMatch(v -> v.input().equals("snapshot"));
  }

  @Test
  void nonUtf8DirectoryNameIsReportedOnce() throws Exception {
    assumeTrue(!SnapshotFiles.windows());
    Process p =
        new ProcessBuilder(
                List.of(
                    "/bin/sh",
                    "-c",
                    "d=\"$(printf 'dir\\377')\"; mkdir \"$d\" && printf x > \"$d/f\""))
            .directory(tmp.toFile())
            .start();
    assumeTrue(p.waitFor() == 0);
    assertThat(bind(tmp).violations())
        .extracting(EngineViolation::code)
        .containsExactly("NON_UTF8_NAME");
  }

  @Test
  void specialFileAsRootIsRejected() throws IOException {
    assumeTrue(!SnapshotFiles.windows());
    Path sock = tmp.resolve("s");
    SnapshotFiles.socket(sock);
    assertThat(codes(bind(sock))).containsExactly("SPECIAL_FILE");
  }

  @Test
  void unreadableFileStopsTheRun() throws IOException {
    assumeTrue(!SnapshotFiles.windows() && !SnapshotFiles.root());
    Path file = write(tmp.resolve("secret.csv"), "x");
    write(tmp.resolve("other.csv"), "y");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
    try {
      EngineValidation<BindResult> result = bind(tmp);
      assertThat(result.violations())
          .extracting(EngineViolation::code, EngineViolation::location)
          .containsExactly(org.assertj.core.groups.Tuple.tuple("UNREADABLE", "secret.csv"));
      assertThat(codes(bind(file))).containsExactly("UNREADABLE");
    } finally {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void unreadableDirectoryStopsTheRun() throws IOException {
    assumeTrue(!SnapshotFiles.windows() && !SnapshotFiles.root());
    Path sub = Files.createDirectory(tmp.resolve("sub"));
    write(sub.resolve("f"), "x");
    Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("---------"));
    try {
      assertThat(bind(tmp).violations())
          .extracting(EngineViolation::code, EngineViolation::location)
          .containsExactly(org.assertj.core.groups.Tuple.tuple("UNREADABLE", "sub"));
    } finally {
      Files.setPosixFilePermissions(sub, PosixFilePermissions.fromString("rwx------"));
    }
  }

  @Test
  void fileThatChangesWhileReadIsRejected() {
    // /proc files report size 0 but deliver content: the bytes read differ from the size
    Path proc = Path.of("/proc/self/status");
    assumeTrue(Files.isRegularFile(proc));
    EngineValidation<BindResult> result = bind(proc);
    assertThat(codes(result)).containsExactly("SNAPSHOT_CHANGED");
  }

  @Test
  void bindResultChecksItsManifest() {
    var binding = BindingTestData.binding(DigestKind.CONTENT, Digests.sha256(new byte[0]));
    assertThatThrownBy(() -> new BindResult(binding, new byte[1], 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    var manifestBinding = BindingTestData.binding(DigestKind.MANIFEST, Digests.sha256(new byte[0]));
    assertThatThrownBy(() -> new BindResult(manifestBinding, null, 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    byte[] bytes = {1, 2};
    BindResult result = new BindResult(manifestBinding, bytes, 1, 0);
    bytes[0] = 9;
    assertThat(result.manifest()).containsExactly(1, 2);
  }
}
