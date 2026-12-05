package org.openfitnessframework.off.engine.keys.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AtomicFilesTest {

  @TempDir Path dir;

  @Test
  void interruptedNewFileLeavesNothingBehind() {
    Path target = dir.resolve("key.jwk");
    assertThatThrownBy(() ->
            AtomicFiles.write(
                target,
                false,
                true,
                out -> {
                  out.write("{\"kty\":\"EC\",".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                  throw new IOException("interrupted");
                }))
        .hasMessage("interrupted");
    assertThat(dir.toFile().list()).isEmpty();
  }

  @Test
  void interruptedReplaceKeepsThePreviousContent() throws IOException {
    Path target = Files.writeString(dir.resolve("history.json"), "{\"keys\":[]}");
    assertThatThrownBy(() ->
            AtomicFiles.write(
                target,
                true,
                false,
                out -> {
                  out.write('{');
                  throw new IOException("disk full");
                }))
        .isInstanceOf(IOException.class);
    assertThat(Files.readString(target)).isEqualTo("{\"keys\":[]}");
    assertThat(dir.toFile().list()).containsExactly("history.json");
  }

  @Test
  void replaceAndModes() throws IOException {
    Path target = Files.writeString(dir.resolve("history.json"), "old");
    AtomicFiles.replace(target, "new".getBytes(java.nio.charset.StandardCharsets.UTF_8), false);
    assertThat(Files.readString(target)).isEqualTo("new");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
        .isEqualTo("rw-r--r--");
    Path key = dir.resolve("key.jwk");
    AtomicFiles.writeNew(key, new byte[] {1}, true);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(key)))
        .isEqualTo("rw-------");
  }

  @Test
  void writeNewNeverOverwrites() throws IOException {
    Path target = Files.writeString(dir.resolve("key.jwk"), "keep");
    assertThatThrownBy(() -> AtomicFiles.writeNew(target, new byte[] {1}, true))
        .isInstanceOf(FileAlreadyExistsException.class);
    // a target that appears while writing is not overwritten either
    Path late = dir.resolve("late.jwk");
    assertThatThrownBy(
            () -> AtomicFiles.write(late, false, true, out -> Files.writeString(late, "other")))
        .isInstanceOf(FileAlreadyExistsException.class);
    assertThat(Files.readString(late)).isEqualTo("other");
    assertThat(Files.readString(target)).isEqualTo("keep");
    assertThat(dir.toFile().list()).containsExactlyInAnyOrder("key.jwk", "late.jwk");
  }
}
