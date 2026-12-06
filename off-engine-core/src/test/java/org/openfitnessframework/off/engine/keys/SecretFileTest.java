package org.openfitnessframework.off.engine.keys;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;

/** {@link SecretFile}: the file rules of PROJ-5 for the health token (PROJ-3 AC-14, EC-5). */
class SecretFileTest {

  @TempDir Path dir;

  private Path file(String content, String mode) throws IOException {
    Path file = dir.resolve("token");
    Files.writeString(file, content, StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
    return file;
  }

  @Test
  void theTokenIsReadWithoutSurroundingWhitespace() throws IOException {
    Checked<Optional<String>> read = SecretFile.read(file("  test-token \n", "rw-------"), "t");
    assertThat(read.value()).contains("test-token");
  }

  @Test
  void aFileReadableByGroupOrOthersIsRefusedWithoutItsContent() throws IOException {
    for (String mode : new String[] {"rw-r-----", "rw----r--"}) {
      Checked<Optional<String>> read =
          SecretFile.read(file("secret-value", mode), "health token file");
      assertThat(read.isOk()).isFalse();
      assertThat(read.problems().get(0).code()).isEqualTo(OfeCode.KEY_FILE_PERMISSIONS);
      assertThat(read.problems().get(0).message())
          .contains("health token file")
          .doesNotContain("secret-value");
    }
  }

  @Test
  void aSymbolicLinkIsFollowedAndItsTargetChecked() throws IOException {
    Path target = file("linked-token\n", "rw-------");
    Path link = Files.createSymbolicLink(dir.resolve("link"), target);
    assertThat(SecretFile.read(link, "t").value()).contains("linked-token");

    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-rw-rw-"));
    assertThat(SecretFile.read(link, "t").problems().get(0).code())
        .isEqualTo(OfeCode.KEY_FILE_PERMISSIONS);
  }

  @Test
  void anEmptyFileGivesNoToken() throws IOException {
    assertThat(SecretFile.read(file(" \n\t", "rw-------"), "t").value()).isEmpty();
  }

  @Test
  void aMissingTooLargeOrNonUtf8FileIsRefused() throws IOException {
    assertThat(SecretFile.read(dir.resolve("missing"), "t").problems().get(0).code())
        .isEqualTo(OfeCode.INVALID_CONFIG);
    assertThat(SecretFile.read(file("x".repeat(20_000), "rw-------"), "t").isOk()).isFalse();
    Path binary = dir.resolve("binary");
    Files.write(binary, new byte[] {(byte) 0xff, (byte) 0xfe});
    Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rw-------"));
    assertThat(SecretFile.read(binary, "t").problems().get(0).message()).contains("not UTF-8");
  }
}
