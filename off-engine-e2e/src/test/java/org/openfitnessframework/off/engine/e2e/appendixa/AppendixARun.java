package org.openfitnessframework.off.engine.e2e.appendixa;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;

/**
 * Runs the Appendix A steps with the runnable JAR as separate processes (PROJ-10 AC-4): {@code ofe
 * keys generate} for the test issuer, {@code ofe bind}, {@code ofe assess} with the PROJ-9 test
 * configuration (plug-in JAR) and evidence on, {@code ofe keys export-jwks} and {@code ofe method
 * --ref}. Every command line is recorded, so the demo script can print it.
 */
public final class AppendixARun {

  /** Base URL of evidence files (evidence on, AC-4). */
  public static final String EVIDENCE_BASE_URL = "https://evidence.test.example/ofe/";

  static final String ASSET_ID = "https://data.city.example/buildings";
  static final String SNAPSHOT_ID = "https://data.city.example/buildings/snapshots/2026-11-01";

  private static final long TIMEOUT_SECONDS = 120;

  /** The result of one process. */
  public record Exit(List<String> command, int code, String stdout, String stderr) {}

  private final Path ofeJar;
  private final Path work;
  private final Path artifactDir;
  private final Path pluginDir;
  private final Path keyFile;
  private final List<Exit> exits = new ArrayList<>();

  /**
   * Prepares a run: the plug-in directory with the test configuration and the issuer key.
   *
   * @param ofeJar the runnable JAR
   * @param work an empty working folder
   * @param artifactDir the folder with the schema, both profiles and {@code artifacts.json}
   * @throws IOException if the folder cannot be prepared
   */
  public AppendixARun(Path ofeJar, Path work, Path artifactDir) throws IOException {
    this.ofeJar = ofeJar.toAbsolutePath();
    this.work = work.toAbsolutePath();
    this.artifactDir = artifactDir.toAbsolutePath();
    this.pluginDir = this.work.resolve("plugins");
    this.keyFile = this.work.resolve("keys/signing-key.jwk");
    if (!Files.isRegularFile(this.ofeJar)) {
      throw new IllegalStateException(
          "the runnable JAR " + this.ofeJar + " is missing; build first (./mvnw -B install)");
    }
    AppendixAPlugin.write(pluginDir);
    Files.createDirectories(keyFile.getParent());
  }

  /**
   * Every process run so far.
   *
   * @return the exits in order
   */
  public List<Exit> exits() {
    return List.copyOf(exits);
  }

  /**
   * The working folder.
   *
   * @return the path
   */
  public Path work() {
    return work;
  }

  /**
   * {@code ofe keys generate} for the test issuer.
   *
   * @return the exit
   */
  public Exit generateKey() {
    return ofe(
        "keys", "generate", "--issuer", AppendixAEvaluation.ISSUER, "--out", keyFile.toString());
  }

  /**
   * {@code ofe bind} of a data file; the binding goes to {@code <name>.binding.json}.
   *
   * @param data the data file
   * @param representationId the representation id
   * @return the exit
   */
  public Exit bind(Path data, String representationId) {
    return ofe(
        "bind",
        data.toAbsolutePath().toString(),
        "--asset-id",
        ASSET_ID,
        "--representation-id",
        representationId,
        "--snapshot-id",
        SNAPSHOT_ID,
        "--out",
        bindingFile(data).toString());
  }

  /**
   * The binding file {@link #bind} writes.
   *
   * @param data the data file
   * @return the path
   */
  public Path bindingFile(Path data) {
    return work.resolve(data.getFileName() + ".binding.json");
  }

  /**
   * Reads the binding {@link #bind} wrote.
   *
   * @param data the data file
   * @return the binding
   * @throws IOException if it cannot be read
   */
  public AssetBinding binding(Path data) throws IOException {
    return AssetBinding.read(OffJson.parse(Files.readAllBytes(bindingFile(data))).value()).value();
  }

  /**
   * {@code ofe assess} with the profile (resolved from the artifact folder by its ArtifactRef), the
   * binding, the test configuration and evidence on; the report goes to {@code <name>.report.jws}.
   *
   * @param data the data file
   * @param profile the profile reference
   * @return the exit
   */
  public Exit assess(Path data, ArtifactRef profile) {
    return ofe(
        "assess",
        "--issuer",
        AppendixAEvaluation.ISSUER,
        "--signing-key",
        keyFile.toString(),
        "--plugin-dir",
        pluginDir.toString(),
        "--artifact-dir",
        artifactDir.toString(),
        "--evidence-base-url",
        EVIDENCE_BASE_URL,
        "--evidence-dir",
        evidenceDir().toString(),
        "--profile",
        new String(
            org.openfitnessframework.off.core.canon.Jcs.write(profile.toJson()).value(),
            StandardCharsets.UTF_8),
        "--data",
        data.toAbsolutePath().toString(),
        "--binding",
        bindingFile(data).toString(),
        "--out",
        reportFile(data).toString());
  }

  /**
   * The report file {@link #assess} writes.
   *
   * @param data the data file
   * @return the path
   */
  public Path reportFile(Path data) {
    return work.resolve(data.getFileName() + ".report.jws");
  }

  /**
   * The evidence folder.
   *
   * @return the path
   */
  public Path evidenceDir() {
    return work.resolve("evidence");
  }

  /**
   * {@code ofe keys export-jwks} to {@code jwks.json}.
   *
   * @return the exit
   */
  public Exit exportJwks() {
    return ofe(
        "keys",
        "export-jwks",
        "--issuer",
        AppendixAEvaluation.ISSUER,
        "--signing-key",
        keyFile.toString(),
        "--out",
        jwksFile().toString());
  }

  /**
   * The JWKS file.
   *
   * @return the path
   */
  public Path jwksFile() {
    return work.resolve("jwks.json");
  }

  /**
   * {@code ofe method --ref}: the OFE's method ArtifactRef.
   *
   * @return the reference
   */
  public ArtifactRef method() {
    Exit exit = ofe("method", "--ref");
    if (exit.code() != 0) {
      throw new IllegalStateException("ofe method --ref failed: " + exit.stderr());
    }
    return ArtifactRef.read(
            OffJson.parse(exit.stdout().strip().getBytes(StandardCharsets.UTF_8)).value())
        .value();
  }

  /**
   * Runs {@code java -jar ofe.jar <args>} in the working folder.
   *
   * @param args the arguments
   * @return the exit
   */
  public Exit ofe(String... args) {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-jar");
    command.add(ofeJar.toString());
    command.addAll(List.of(args));
    try {
      Path out = Files.createTempFile(work, "stdout", ".txt");
      Path err = Files.createTempFile(work, "stderr", ".txt");
      Process process =
          new ProcessBuilder(command)
              .directory(work.toFile())
              .redirectInput(ProcessBuilder.Redirect.from(nullDevice()))
              .redirectOutput(out.toFile())
              .redirectError(err.toFile())
              .start();
      if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IllegalStateException("ofe " + String.join(" ", args) + " timed out");
      }
      Exit exit =
          new Exit(
              command.subList(3, command.size()),
              process.exitValue(),
              Files.readString(out, StandardCharsets.UTF_8),
              Files.readString(err, StandardCharsets.UTF_8));
      Files.delete(out);
      Files.delete(err);
      exits.add(exit);
      return exit;
    } catch (IOException e) {
      throw new IllegalStateException("cannot run the runnable JAR", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    }
  }

  private static java.io.File nullDevice() {
    return new java.io.File(
        Objects.requireNonNullElse(System.getProperty("os.name"), "").startsWith("Windows")
            ? "NUL"
            : "/dev/null");
  }
}
