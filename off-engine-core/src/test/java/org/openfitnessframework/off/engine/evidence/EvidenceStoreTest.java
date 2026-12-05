package org.openfitnessframework.off.engine.evidence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.OfeCode;

class EvidenceStoreTest {

  @TempDir Path temp;

  private static byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static String hex(String s) {
    return Digests.sha256(bytes(s)).value();
  }

  @Test
  void storesFileAndSidecarOnceAndReusesThem() throws IOException {
    EvidenceStore store = new EvidenceStore(temp.resolve("e"));
    EvidenceStore.Stored first = store.store(bytes("hello"), "text/plain");
    assertThat(first.reused()).isFalse();
    assertThat(first.evidence().size()).isEqualTo(5);
    assertThat(first.evidence().path()).isEqualTo(store.directory().resolve(hex("hello")));
    assertThat(Files.readString(first.evidence().path())).isEqualTo("hello");
    assertThat(Files.readString(store.directory().resolve(hex("hello") + ".json")))
        .isEqualTo("{\"mediaType\":\"text/plain\",\"size\":5}");

    EvidenceStore.Stored second = store.store(bytes("hello"), "text/markdown");
    assertThat(second.reused()).isTrue();
    assertThat(second.evidence().mediaType()).isEqualTo("text/markdown");
    assertThat(Files.readString(store.directory().resolve(hex("hello") + ".json")))
        .contains("text/plain");
    try (Stream<Path> files = Files.list(store.directory())) {
      assertThat(files).hasSize(2); // no temporary files left
    }
  }

  @Test
  void missingSidecarIsWrittenForAnExistingFile() throws IOException {
    EvidenceStore store = new EvidenceStore(temp);
    Files.writeString(temp.resolve(hex("x")), "x");
    assertThat(store.store(bytes("x"), "text/plain").reused()).isTrue();
    assertThat(temp.resolve(hex("x") + ".json")).exists();
  }

  @Test
  void dataDirectoryStoreUsesTheEvidenceFolder() {
    EvidenceStore store = EvidenceStore.inDataDirectory(temp);
    assertThat(store.directory()).isEqualTo(temp.toAbsolutePath().resolve("evidence"));
    store.store(bytes("y"), "text/plain");
    assertThat(temp.resolve("evidence").resolve(hex("y"))).exists();
  }

  @Test
  void fileWithOtherBytesIsCorruptAndKept() throws IOException {
    Files.writeString(temp.resolve(hex("a")), "b");
    EvidenceStore store = new EvidenceStore(temp);
    assertThatThrownBy(() -> store.store(bytes("a"), "text/plain"))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_CORRUPT));
    assertThat(Files.readString(temp.resolve(hex("a")))).isEqualTo("b");
  }

  @Test
  void fileWithTheRightSizeButOtherBytesIsCorrupt() throws IOException {
    Files.writeString(temp.resolve(hex("a")), "c");
    assertThatThrownBy(() -> new EvidenceStore(temp).store(bytes("a"), "text/plain"))
        .isInstanceOf(AssessmentFailedException.class)
        .hasMessageStartingWith("EVIDENCE_STORE_CORRUPT");
  }

  @Test
  void directoryInPlaceOfAFileIsCorrupt() throws IOException {
    Files.createDirectories(temp.resolve(hex("a")));
    assertThatThrownBy(() -> new EvidenceStore(temp).store(bytes("a"), "text/plain"))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_CORRUPT));
  }

  @Test
  void symbolicLinkInPlaceOfAFileIsCorrupt() throws IOException {
    Path real = Files.writeString(temp.resolve("real"), "a");
    Path dir = Files.createDirectories(temp.resolve("store"));
    Files.createSymbolicLink(dir.resolve(hex("a")), real);
    assertThatThrownBy(() -> new EvidenceStore(dir).store(bytes("a"), "text/plain"))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_CORRUPT));
  }

  @Test
  void unwritableLocationFails() throws IOException {
    Path file = Files.writeString(temp.resolve("file"), "x");
    assertThatThrownBy(() -> new EvidenceStore(file.resolve("sub")).store(bytes("a"), "text/plain"))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> {
              assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_FAILED);
              assertThat(e.getMessage()).contains(hex("a"));
            });
  }

  @Test
  void storedEvidenceChecksItsComponents() {
    assertThatThrownBy(() ->
            new StoredEvidence(Digests.sha256(new byte[0]), "text/plain", -1, temp.resolve("x")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
