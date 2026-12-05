package org.openfitnessframework.off.engine.binding.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.binding.ManifestFormat;

class InternalsTest {

  private static ManifestEntry entry(String path) {
    return new ManifestEntry(
        path, path.length(), Digests.sha256(path.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void utf8OrderDiffersFromUtf16Order() {
    List<String> paths = new ArrayList<>(List.of("ﬀ", "😀", "a", "B", "a/b", "a.b", ""));
    paths.sort(Utf8Order.INSTANCE);
    assertThat(paths).containsExactly("", "B", "a", "a.b", "a/b", "ﬀ", "😀");
    for (int i = 0; i < paths.size(); i++) {
      for (int j = 0; j < paths.size(); j++) {
        byte[] a = paths.get(i).getBytes(StandardCharsets.UTF_8);
        byte[] b = paths.get(j).getBytes(StandardCharsets.UTF_8);
        assertThat(Integer.signum(Utf8Order.INSTANCE.compare(paths.get(i), paths.get(j))))
            .isEqualTo(Integer.signum(java.util.Arrays.compareUnsigned(a, b)));
      }
    }
  }

  @Test
  void writerProducesTheJcsOfTheWholeDocumentInAnyInputOrder() {
    List<ManifestEntry> entries = new ArrayList<>();
    for (String p : List.of("z", "a/b", "😀", "ﬀ", "A", "tab\there", "quote\"x")) {
      entries.add(entry(p));
    }
    Collections.shuffle(entries, new Random(42));
    List<ManifestEntry> sorted = new ArrayList<>(entries);
    sorted.sort(ManifestEntry.BY_PATH);
    byte[] streamed = ManifestWriter.write(sorted);

    List<JsonValue> files = sorted.stream().map(e -> (JsonValue) ManifestWriter.toJson(e)).toList();
    java.util.Map<String, JsonValue> members = new java.util.LinkedHashMap<>();
    members.put("format", new JsonString(ManifestFormat.ID));
    members.put("files", new JsonArray(files));
    assertThat(streamed).isEqualTo(Jcs.write(new JsonObject(members)).value());

    Collections.shuffle(entries, new Random(7));
    entries.sort(ManifestEntry.BY_PATH);
    assertThat(ManifestWriter.write(entries)).isEqualTo(streamed);
  }

  @Test
  void entryRejectsNegativeSize() {
    assertThatThrownBy(() -> new ManifestEntry("a", -1, Digests.sha256(new byte[0])))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void pathRules() {
    assertThat(PathRules.problem("a/b/.c")).isNull();
    assertThat(PathRules.problem("...")).isNull();
    assertThat(PathRules.problem("")).isNotNull();
    assertThat(PathRules.problem("/a")).isNotNull();
    assertThat(PathRules.problem("a/")).isNotNull();
    assertThat(PathRules.problem("a//b")).isNotNull();
    assertThat(PathRules.problem("a/./b")).isNotNull();
    assertThat(PathRules.problem("..")).isNotNull();
  }

  @Test
  void caseCollisionsNameEveryPath() {
    List<SnapshotScanner.LocalFile> files =
        List.of(
            new SnapshotScanner.LocalFile("A.txt", java.nio.file.Path.of("x"), 0),
            new SnapshotScanner.LocalFile("a.TXT", java.nio.file.Path.of("x"), 0),
            new SnapshotScanner.LocalFile("a.txt", java.nio.file.Path.of("x"), 0),
            new SnapshotScanner.LocalFile("b.txt", java.nio.file.Path.of("x"), 0));
    List<SnapshotScanner.Problem> problems = SnapshotScanner.caseCollisions(files);
    assertThat(problems)
        .extracting(SnapshotScanner.Problem::path)
        .containsExactly("A.txt", "a.TXT", "a.txt");
    assertThat(problems.getFirst().message()).contains("a.TXT", "a.txt");
  }
}
