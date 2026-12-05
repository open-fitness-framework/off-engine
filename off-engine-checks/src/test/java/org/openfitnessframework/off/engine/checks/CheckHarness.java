package org.openfitnessframework.off.engine.checks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/** Runs a check the way the engine does: a context, a fresh output directory, artifact access. */
final class CheckHarness {

  private final Path temp;
  private final Map<ArtifactRef, byte[]> artifacts = new HashMap<>();
  private final AtomicLong counter = new AtomicLong();
  private Path lastOutput;

  CheckHarness(Path temp) {
    this.temp = temp;
    this.lastOutput = temp;
  }

  /** Adds an artifact to the access and returns its reference. */
  ArtifactRef artifact(String id, byte[] bytes) {
    ArtifactRef ref = new ArtifactRef(id, Digests.sha256(bytes));
    artifacts.put(ref, bytes.clone());
    return ref;
  }

  ArtifactRef artifact(String id, String text) {
    return artifact(id, text.getBytes(StandardCharsets.UTF_8));
  }

  ArtifactAccess access() {
    return ref -> Optional.ofNullable(artifacts.get(ref)).map(byte[]::clone);
  }

  /** The output directory of the last run. */
  Path output() {
    return lastOutput;
  }

  CheckResult run(Check check, ArtifactRef definition, Path snapshot, String parameters)
      throws Exception {
    Path output = Files.createDirectories(temp.resolve("out-" + counter.incrementAndGet()));
    lastOutput = output;
    JsonObject params = (JsonObject) OffJson.parse(utf8(parameters)).value();
    CheckContext context =
        new CheckContext(
            snapshot,
            Files.isDirectory(snapshot) ? List.of("a.csv") : List.of(),
            params,
            definition,
            definition(check, definition),
            null,
            output,
            Instant.now().plusSeconds(600),
            access());
    return check.execute(context);
  }

  static AssertionDefinition definition(Check check, ArtifactRef ref) {
    try (InputStream in = check.openDefinition(ref)) {
      if (in == null) {
        throw new IllegalStateException("no definition " + ref.id());
      }
      return AssertionDefinition.read(in.readAllBytes()).value();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /** Writes a text file. */
  Path file(String name, String content) {
    try {
      return Files.writeString(temp.resolve(name), content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
