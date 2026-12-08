package org.openfitnessframework.off.engine.runner.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.LaunchSettings;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** PROJ-24 AC-6 to AC-9: read-only copies in the private directory. */
@EnabledOnOs(OS.LINUX)
@SuppressWarnings("NullAway") // entries of known kinds
class ArtifactCopiesTest {

  private static final byte[] BYTES = "{\"type\":\"object\"}".getBytes(StandardCharsets.UTF_8);
  private static final ArtifactRef A =
      new ArtifactRef("https://a.example/schema", Digests.sha256(BYTES));
  private static final ArtifactRef MISSING =
      new ArtifactRef("https://a.example/missing", Digests.sha256(new byte[] {1}));

  @TempDir Path temp;

  private static JsonObject parameters() {
    return TestDefinitions.json(
        "{\"s\":" + json(A) + ",\"m\":" + json(MISSING) + ",\"again\":[" + json(A) + "]}");
  }

  private static String json(ArtifactRef ref) {
    return "{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private static final ArtifactAccess ACCESS =
      ref -> ref.equals(A) ? Optional.of(BYTES.clone()) : Optional.empty();

  @Test
  void availableArtifactsAreReadOnlyCopiesListedOnce() throws IOException {
    Path home = Files.createDirectory(temp.resolve("private"));
    List<ArtifactCopies.Entry> entries =
        ArtifactCopies.prepare(
            home, ArtifactPointers.of(List.of("/s", "/m", "/again/*")), parameters(), ACCESS);
    // sorted by id: .../missing before .../schema
    assertThat(entries).extracting(ArtifactCopies.Entry::ref).containsExactly(MISSING, A);
    Path copy = entries.get(1).path();
    assertThat(copy).isAbsolute().startsWith(home.toAbsolutePath());
    assertThat(Files.readAllBytes(copy)).isEqualTo(BYTES);
    assertThat(Files.getPosixFilePermissions(copy))
        .isEqualTo(PosixFilePermissions.fromString("r--------"));
    assertThat(Files.getPosixFilePermissions(copy.getParent()))
        .isEqualTo(PosixFilePermissions.fromString("r-x------"));
    assertThatThrownBy(() -> Files.writeString(copy, "x"))
        .isInstanceOf(AccessDeniedException.class);
    assertThat(entries.get(0).path()).isNull();
    assertThat(entries.get(0).toJson())
        .isEqualTo(
            TestDefinitions.json("{\"artifact\":" + json(MISSING) + ",\"available\":false}"));
    assertThat(entries.get(1).toJson())
        .isEqualTo(
            TestDefinitions.json("{\"artifact\":" + json(A) + ",\"path\":\"" + copy + "\"}"));
    Launcher.deleteTree(home);
    assertThat(home).doesNotExist();
  }

  @Test
  void noMatchMeansAnEmptyListAndNoFolder() throws IOException {
    Path home = Files.createDirectory(temp.resolve("private"));
    assertThat(
            ArtifactCopies.prepare(
                home, ArtifactPointers.of(List.of("/absent")), parameters(), ACCESS))
        .isEmpty();
    assertThat(home.resolve(ArtifactCopies.FOLDER)).doesNotExist();
  }

  @Test
  void anAccessThatThrowsCountsAsNotAvailable() throws IOException {
    Path home = Files.createDirectory(temp.resolve("private"));
    ArtifactAccess failing =
        ref -> {
          throw new IllegalStateException("broken");
        };
    assertThat(
            ArtifactCopies.prepare(home, ArtifactPointers.of(List.of("/s")), parameters(), failing))
        .singleElement()
        .satisfies(e -> assertThat(e.path()).isNull());
  }

  @Test
  void aCopyThatCannotBeCreatedFailsTheStatementAndTheProcessNeverStarts() throws IOException {
    // AC-9: e.g. a full job volume; the record becomes CHECK_FAILED (LaunchOutcome.Failed)
    Path marker = temp.resolve("started");
    Path directory = Files.createDirectories(temp.resolve("check"));
    Path program = directory.resolve("run.sh");
    Files.writeString(program, "#!/bin/sh\ntouch '" + marker + "'\n");
    Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwxr-xr-x"));
    TestDefinitions.Definition d = TestDefinitions.open("https://example.org/def/copy-fails");
    ExternalCheck check =
        new ExternalCheck(
            directory,
            "https://example.org/checks/copy-fails",
            "1",
            Map.of(d.ref(), d.bytes()),
            List.of(program.toString()),
            null,
            LaunchSettings.defaults(),
            CheckProtocol.V2_ID,
            List.of("/s"));
    CheckContext context =
        new CheckContext(
            temp,
            List.of(),
            parameters(),
            d.ref(),
            d.definition(),
            null,
            Files.createDirectories(temp.resolve("out")),
            Instant.now().plusSeconds(30),
            ACCESS);
    Path home = temp.resolve("private");
    LaunchOutcome outcome =
        Launcher.launch(
            check,
            context,
            Duration.ofSeconds(30),
            home,
            (file, bytes) -> {
              throw new IOException("No space left on device");
            });
    assertThat(outcome).isInstanceOf(LaunchOutcome.Failed.class);
    assertThat(((LaunchOutcome.Failed) outcome).cause()).contains("artifact copy");
    assertThat(marker).doesNotExist();
    assertThat(home).doesNotExist();
  }
}
