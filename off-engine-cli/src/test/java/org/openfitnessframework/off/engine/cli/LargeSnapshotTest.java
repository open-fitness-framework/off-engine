package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * AC-14: {@code ofe bind} with a 256 MB maximum heap, in a separate JVM, on a file larger than 4 GB
 * (sparse, so it needs no disk space) and on a directory with 100,000 files.
 */
class LargeSnapshotTest {

  /** SHA-256 of 4 GiB + 1 zero bytes, computed independently with sha256sum. */
  private static final String ZEROS_4GIB_PLUS_1 =
      "fbb82f7b353676bb562eb82157fcf0ea42c36492ca13ee56dbf82c08b6802c5c";

  @TempDir Path tmp;

  private String runOfe(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-Xmx256m");
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(Ofe.class.getName());
    command.addAll(List.of(args));
    Path log = tmp.resolve("stderr.txt");
    Process process =
        new ProcessBuilder(command)
            .redirectError(log.toFile())
            .redirectInput(ProcessBuilder.Redirect.PIPE)
            .start();
    byte[] stdout = process.getInputStream().readAllBytes();
    assertThat(process.waitFor(10, TimeUnit.MINUTES)).isTrue();
    assertThat(process.exitValue()).as(Files.readString(log)).isZero();
    return new String(stdout, StandardCharsets.UTF_8);
  }

  @Test
  void fileOver4GbIsStreamed() throws Exception {
    Path big = tmp.resolve("big.bin");
    try (RandomAccessFile file = new RandomAccessFile(big.toFile(), "rw")) {
      file.setLength(4L * 1024 * 1024 * 1024 + 1);
    }
    String out =
        runOfe(
            "bind",
            big.toString(),
            "--asset-id",
            "https://x.example/a",
            "--representation-id",
            "https://x.example/r",
            "--snapshot-id",
            "https://x.example/s",
            "--json");
    assertThat(out).contains(ZEROS_4GIB_PLUS_1).contains("\"totalSize\":4294967297");
  }

  @Test
  void hundredThousandFiles() throws Exception {
    Path dir = Files.createDirectory(tmp.resolve("many"));
    for (int d = 0; d < 100; d++) {
      Path sub = Files.createDirectory(dir.resolve(String.format("d%03d", d)));
      for (int f = 0; f < 1000; f++) {
        Files.writeString(sub.resolve("file-" + f + ".txt"), Integer.toString(f));
      }
    }
    Path manifest = tmp.resolve("manifest.json");
    Path binding = tmp.resolve("binding.json");
    String out =
        runOfe(
            "bind",
            dir.toString(),
            "--asset-id",
            "https://x.example/a",
            "--representation-id",
            "https://x.example/r",
            "--snapshot-id",
            "https://x.example/s",
            "--manifest-out",
            manifest.toString(),
            "--out",
            binding.toString(),
            "--json");
    assertThat(out).contains("\"fileCount\":100000");
    String verify =
        runOfe(
            "verify-binding",
            dir.toString(),
            "--binding",
            binding.toString(),
            "--manifest",
            manifest.toString(),
            "--json");
    assertThat(verify).contains("\"result\":\"match\"");
  }
}
