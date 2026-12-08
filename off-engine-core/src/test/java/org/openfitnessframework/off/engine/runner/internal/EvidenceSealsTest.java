package org.openfitnessframework.off.engine.runner.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/** PROJ-20 AC-20: what the runner seals when a result arrives. */
class EvidenceSealsTest {

  /** SHA-256 of {@code abc}. */
  private static final String ABC =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

  @TempDir Path temp;

  private static JsonValue json(String text) {
    return OffJson.parse(text.getBytes(StandardCharsets.UTF_8)).value();
  }

  @Test
  void thePathsOfAJavaResultAndOfARawResponse() {
    CheckResult result =
        CheckResult.test(Outcome.PASSED)
            .withEvidence(
                List.of(
                    new EvidenceFile("a.txt", "text/plain", EvidenceRole.LOG),
                    new EvidenceFile("d/b.csv", "text/csv", EvidenceRole.LOG)));
    assertThat(EvidenceSeals.paths(result)).containsExactly("a.txt", "d/b.csv");
    assertThat(
            EvidenceSeals.paths(
                json(
                    "{\"evidence\":[{\"path\":\"a.txt\"},{\"path\":3},\"x\",{\"mediaType\":\"t\"},"
                        + "{\"path\":\"b\"}]}")))
        .containsExactly("a.txt", "b");
    assertThat(EvidenceSeals.paths(json("{\"evidence\":{}}"))).isEmpty();
    assertThat(EvidenceSeals.paths(json("[1]"))).isEmpty();
  }

  @Test
  void onlyRegularFilesInsideTheOutputDirectoryAreSealed() throws Exception {
    Path out = Files.createDirectories(temp.resolve("out"));
    Files.writeString(out.resolve("a.txt"), "abc", StandardCharsets.UTF_8);
    Files.createDirectories(out.resolve("d"));
    Files.writeString(out.resolve("d/b.txt"), "abc", StandardCharsets.UTF_8);
    Path outside = Files.writeString(temp.resolve("outside.txt"), "abc", StandardCharsets.UTF_8);
    Files.createSymbolicLink(out.resolve("link.txt"), outside);
    Files.createSymbolicLink(out.resolve("inner.txt"), out.resolve("a.txt"));

    assertThat(
            EvidenceSeals.seal(
                out,
                List.of(
                    "a.txt",
                    "a.txt",
                    "d/b.txt",
                    "d",
                    "missing.txt",
                    "link.txt",
                    "inner.txt",
                    "../outside.txt",
                    "/etc/passwd",
                    "d//b.txt",
                    "./a.txt",
                    "d\\b.txt",
                    "c:a.txt",
                    "a\0.txt",
                    "")))
        .containsExactly(
            java.util.Map.entry("a.txt", ABC),
            java.util.Map.entry("d/b.txt", ABC),
            java.util.Map.entry("inner.txt", ABC));
  }

  @Test
  void aMissingOutputDirectorySealsNothing() {
    assertThat(EvidenceSeals.seal(temp.resolve("none"), List.of("a.txt"))).isEmpty();
  }
}
