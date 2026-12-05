package org.openfitnessframework.off.engine.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** PROJ-6 AC-24 (for PROJ-9 AC-18): read-only, digest-verified artifact access for checks. */
class ArtifactAccessTest {

  private static final byte[] SCHEMA = "{\"type\":\"object\"}".getBytes(StandardCharsets.UTF_8);

  @TempDir Path temp;

  private ArtifactRef ref(String id, byte[] bytes) {
    return new ArtifactRef(id, Digests.sha256(bytes));
  }

  private Path addressed(byte[]... artifacts) throws Exception {
    Path dir = temp.resolve("addressed");
    Files.createDirectories(dir.resolve("sha-256"));
    for (byte[] bytes : artifacts) {
      Files.write(dir.resolve("sha-256").resolve(Digests.sha256(bytes).value()), bytes);
    }
    return dir;
  }

  private static ArtifactAccess open(Path... dirs) {
    return ArtifactDirectories.open(List.of(dirs), "test").value().artifactAccess();
  }

  @Test
  void verifiedBytesComeFromTheDirectoriesAsAFreshCopy() throws Exception {
    ArtifactAccess access = open(addressed(SCHEMA));
    ArtifactRef ref = ref("https://schemas.example.org/s", SCHEMA);
    byte[] first = access.read(ref).orElseThrow();
    assertThat(first).isEqualTo(SCHEMA);
    first[0] = 'X';
    assertThat(access.read(ref).orElseThrow()).isEqualTo(SCHEMA);
  }

  @Test
  void indexDirectoriesMatchTheExactId() throws Exception {
    Path dir = Files.createDirectories(temp.resolve("index"));
    Files.write(dir.resolve("schema.json"), SCHEMA);
    ArtifactRef ref = ref("https://schemas.example.org/s", SCHEMA);
    Files.writeString(
        dir.resolve("artifacts.json"),
        "{\"artifacts\":[{\"id\":\""
            + ref.id()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + ref.digest().value()
            + "\"},\"path\":\"schema.json\"}]}");
    ArtifactAccess access = open(dir);
    assertThat(access.read(ref)).isPresent();
    assertThat(access.read(new ArtifactRef("https://schemas.example.org/other", ref.digest())))
        .isEmpty();
  }

  @Test
  void missingMismatchedAndOversizedArtifactsAreNotAvailable() throws Exception {
    Path dir = addressed();
    ArtifactRef missing = ref("https://schemas.example.org/missing", new byte[] {1});
    ArtifactRef mismatch = ref("https://schemas.example.org/s", SCHEMA);
    Files.writeString(dir.resolve("sha-256").resolve(mismatch.digest().value()), "{}");
    byte[] large = new byte[VerifiedResolution.DEFAULT_MAX_BYTES + 1];
    ArtifactRef oversized = ref("https://schemas.example.org/large", large);
    Files.write(dir.resolve("sha-256").resolve(oversized.digest().value()), large);
    ArtifactAccess access = open(dir);
    assertThat(access.read(missing)).isEmpty();
    assertThat(access.read(mismatch)).isEmpty();
    assertThat(access.read(oversized)).isEmpty();
  }

  @Test
  void withoutDirectoriesNothingIsAvailable() {
    assertThat(ArtifactDirectories.none().artifactAccess().read(ref("urn:x", SCHEMA))).isEmpty();
  }

  @Test
  void theExecutorHandsTheAccessToEveryCheck() throws Exception {
    TestDefinitions.Definition d = TestDefinitions.test("https://example.org/def/schema");
    ArtifactRef ref = ref("https://schemas.example.org/s", SCHEMA);
    AtomicReference<Optional<byte[]>> seen = new AtomicReference<>();
    TestCheck check =
        new TestCheck(
            "https://example.org/checks/reader",
            "1",
            context -> {
              seen.set(context.artifact(ref));
              return CheckResult.test(Outcome.PASSED);
            },
            d);
    CheckRegistry registry = CheckRegistry.load(List.of(check), null).value();
    Clock clock = Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC);
    CheckStatement statement =
        new CheckStatement(
            "a",
            d.definition().kind(),
            d.ref(),
            TestDefinitions.json("{\"layer\":\"roads\"}"),
            null);
    CheckSnapshot snapshot = CheckSnapshot.file(temp.resolve("data.csv"));
    new CheckExecutor(
            registry,
            new ExecutionSettings(1, Duration.ofSeconds(30)),
            clock,
            open(addressed(SCHEMA)))
        .execute(snapshot, List.of(statement), Files.createDirectories(temp.resolve("w1")));
    assertThat(seen.get()).hasValueSatisfying(b -> assertThat(b).isEqualTo(SCHEMA));
    new CheckExecutor(registry, new ExecutionSettings(1, Duration.ofSeconds(30)), clock)
        .execute(snapshot, List.of(statement), Files.createDirectories(temp.resolve("w2")));
    assertThat(seen.get()).isEmpty();
  }
}
