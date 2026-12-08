package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.engine.binding.BindingTestData;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import picocli.CommandLine;

class BindingCommandsTest {

  private static final String A = "https://data.example.org/a";
  private static final String R = "https://data.example.org/a/csv";
  private static final String S = "https://data.example.org/a/snapshots/1";

  @TempDir Path tmp;

  private ByteArrayOutputStream out = new ByteArrayOutputStream();
  private StringWriter err = new StringWriter();

  private int run(String... args) {
    out = new ByteArrayOutputStream();
    err = new StringWriter();
    CommandLine cli = new CommandLine(new Ofe(out));
    cli.setErr(new PrintWriter(err, true));
    cli.setExitCodeExceptionMapper(e ->
        e instanceof CommandLine.ParameterException || e instanceof IllegalArgumentException
            ? Ofe.EXIT_USAGE
            : Ofe.EXIT_INTERNAL);
    cli.setExecutionExceptionHandler((e, cmd, parsed) -> {
      cmd.getErr().println("ofe: " + e.getMessage());
      return cmd.getExitCodeExceptionMapper().getExitCode(e);
    });
    return cli.execute(args);
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private Path write(String name, String text) throws IOException {
    Path file = tmp.resolve(name);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text);
  }

  private String[] bindArgs(Path path, String... more) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "bind",
                path.toString(),
                "--asset-id",
                A,
                "--representation-id",
                R,
                "--snapshot-id",
                S));
    args.addAll(List.of(more));
    return args.toArray(String[]::new);
  }

  private Path snapshot() throws IOException {
    write("snap/a.csv", "id\n1\n");
    write("snap/b/c.csv", "id\n2\n");
    write("snap/.hidden", "h");
    return tmp.resolve("snap");
  }

  // ---------------------------------------------------------------- manifest-format

  @Test
  void manifestFormatPrintsTheExactSchemaBytes() {
    assertThat(run("manifest-format")).isZero();
    assertThat(out.toByteArray()).isEqualTo(ManifestFormat.v1().bytes());
  }

  @Test
  void manifestFormatRefAndJson() throws IOException {
    String expected =
        "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + Digests.sha256(ManifestFormat.v1().bytes()).value()
            + "\"},\"id\":\"https://open-fitness-framework.org/ofe/manifest-format/v1\"}";
    assertThat(run("manifest-format", "--ref")).isZero();
    assertThat(stdout()).isEqualTo(expected);
    assertThat(run("manifest-format", "--json")).isZero();
    assertThat(stdout()).isEqualTo(expected);
    Path file = tmp.resolve("schema.json");
    assertThat(run("manifest-format", "--out", file.toString())).isZero();
    assertThat(Files.readAllBytes(file)).isEqualTo(ManifestFormat.v1().bytes());
    assertThat(stdout()).isEmpty();
  }

  // ---------------------------------------------------------------- check-protocol (PROJ-11)

  @Test
  void checkProtocolPrintsTheExactSchemaBytesAndItsRef() throws IOException {
    assertThat(run("check-protocol")).isZero();
    assertThat(out.toByteArray()).isEqualTo(CheckProtocol.v1().bytes());
    out.reset();
    String expected =
        "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + Digests.sha256(CheckProtocol.v1().bytes()).value()
            + "\"},\"id\":\"https://open-fitness-framework.org/ofe/check-protocol/v1\"}";
    assertThat(run("check-protocol", "--ref")).isZero();
    assertThat(stdout()).isEqualTo(expected);
    Path file = tmp.resolve("protocol.json");
    assertThat(run("check-protocol", "--out", file.toString())).isZero();
    assertThat(Files.readAllBytes(file)).isEqualTo(CheckProtocol.v1().bytes());
  }

  @Test
  void checkProtocolVersionChoosesTheSchemaAndV1StaysTheDefault() throws IOException {
    // PROJ-24 AC-1
    assertThat(run("check-protocol", "--version", "1")).isZero();
    assertThat(out.toByteArray()).isEqualTo(CheckProtocol.v1().bytes());
    assertThat(run("check-protocol", "--version", "2")).isZero();
    assertThat(out.toByteArray()).isEqualTo(CheckProtocol.v2().bytes());
    assertThat(stdout())
        .contains("\"$id\": \"https://open-fitness-framework.org/ofe/check-protocol/v2\"");
    for (String flag : List.of("--ref", "--json")) {
      assertThat(run("check-protocol", "--version", "2", flag)).isZero();
      assertThat(stdout())
          .isEqualTo(
              "{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                  + Digests.sha256(CheckProtocol.v2().bytes()).value()
                  + "\"},\"id\":\"https://open-fitness-framework.org/ofe/check-protocol/v2\"}");
    }
    Path file = tmp.resolve("protocol-v2.json");
    assertThat(run("check-protocol", "--version", "2", "--out", file.toString())).isZero();
    assertThat(Files.readAllBytes(file)).isEqualTo(CheckProtocol.v2().bytes());
    assertThat(run("check-protocol", "--version", "3")).isEqualTo(2);
    assertThat(err.toString()).contains("Unknown protocol version 3");
    assertThat(stdout()).isEmpty();
    assertThat(run("check-protocol", "--version", "two")).isEqualTo(2);
    assertThat(run("check-protocol", "--help")).isZero();
    CommandLine protocol =
        java.util.Objects.requireNonNull(
            new CommandLine(new Ofe(out)).getSubcommands().get("check-protocol"));
    assertThat(protocol.getUsageMessage()).contains("--version=<n>").doesNotContain("-V,");
  }

  // ---------------------------------------------------------------- bind

  @Test
  void bindFileWritesTheBindingToStdoutAndTheSummaryToStderr() throws IOException {
    Path file = write("data.csv", "id\n1\n");
    assertThat(run(bindArgs(file))).isZero();
    AssetBinding binding = AssetBinding.read(OffJson.parse(out.toByteArray()).value()).value();
    assertThat(binding.digestKind()).isEqualTo(DigestKind.CONTENT);
    assertThat(binding.digest()).isEqualTo(Digests.sha256(Files.readAllBytes(file)));
    assertThat(stdout()).doesNotEndWith("\n").startsWith("{\"assetId\":");
    assertThat(err.toString()).contains("digestKind: content", "files:      1", "5 bytes");
  }

  @Test
  void bindFileWithOutPrintsTheSummaryOnStdout() throws IOException {
    Path file = write("data.csv", "x");
    Path binding = tmp.resolve("binding.json");
    assertThat(run(bindArgs(file, "--out", binding.toString()))).isZero();
    assertThat(stdout())
        .contains("Bound file", "digestKind: content", "files:      1", "total size: 1 bytes")
        .contains(Digests.sha256("x".getBytes(StandardCharsets.UTF_8)).value());
    assertThat(Files.readString(binding)).startsWith("{\"assetId\":").doesNotEndWith("\n");
  }

  @Test
  void bindDirectoryWritesManifestAndBindingOverExactlyThoseBytes() throws IOException {
    Path dir = snapshot();
    Path manifest = tmp.resolve("manifest.json");
    Path binding = tmp.resolve("binding.json");
    assertThat(
            run(bindArgs(dir, "--manifest-out", manifest.toString(), "--out", binding.toString())))
        .isZero();
    AssetBinding b = AssetBinding.read(OffJson.parse(Files.readAllBytes(binding)).value()).value();
    assertThat(b.digestKind()).isEqualTo(DigestKind.MANIFEST);
    assertThat(b.digest()).isEqualTo(Digests.sha256(Files.readAllBytes(manifest)));
    assertThat(Files.readString(manifest)).contains("\"path\":\".hidden\"");
    assertThat(stdout()).contains("Bound directory", "files:      3", "total size: 11 bytes");
  }

  @Test
  void bindJsonPrintsOneDocument() throws IOException {
    Path dir = snapshot();
    assertThat(run(bindArgs(dir, "--manifest-out", tmp.resolve("m.json").toString(), "--json")))
        .isZero();
    JsonObject doc = (JsonObject) OffJson.parse(out.toByteArray()).value();
    assertThat(doc.members().keySet())
        .containsExactlyInAnyOrder(
            "binding", "digestKind", "digest", "fileCount", "totalSize", "manifestFile");
    assertThat(doc.get("fileCount").orElseThrow().toString()).contains("3");
  }

  @Test
  void directoryNeedsManifestOutAndNothingIsWritten() throws IOException {
    Path dir = snapshot();
    Path binding = tmp.resolve("binding.json");
    assertThat(run(bindArgs(dir, "--out", binding.toString()))).isEqualTo(2);
    assertThat(err.toString()).contains("--manifest-out <file> is required for directories");
    assertThat(binding).doesNotExist();
    assertThat(stdout()).isEmpty();
  }

  @Test
  void manifestOutOnlyForDirectories() throws IOException {
    Path file = write("f.csv", "x");
    assertThat(run(bindArgs(file, "--manifest-out", tmp.resolve("m.json").toString())))
        .isEqualTo(2);
    assertThat(tmp.resolve("m.json")).doesNotExist();
  }

  @Test
  void outAndManifestOutMustDiffer() throws IOException {
    Path dir = snapshot();
    String same = tmp.resolve("same.json").toString();
    assertThat(run(bindArgs(dir, "--manifest-out", same, "--out", same))).isEqualTo(2);
  }

  @Test
  void outputInsideTheSnapshotIsRejected() throws IOException {
    Path dir = snapshot();
    assertThat(run(bindArgs(dir, "--manifest-out", dir.resolve("manifest.json").toString())))
        .isEqualTo(2);
    assertThat(err.toString()).contains("OUTPUT_INSIDE_SNAPSHOT");
    assertThat(dir.resolve("manifest.json")).doesNotExist();
    assertThat(
            run(
                bindArgs(
                    dir,
                    "--manifest-out",
                    tmp.resolve("m.json").toString(),
                    "--out",
                    dir.resolve("b/../binding.json").toString())))
        .isEqualTo(2);
    assertThat(tmp.resolve("m.json")).doesNotExist();
  }

  @Test
  void idErrorsNameTheOptionAndOffCoreCode() throws IOException {
    Path file = write("f.csv", "x");
    assertThat(run("bind", file.toString(), "--asset-id", "nope", "--snapshot-id", S)).isEqualTo(2);
    assertThat(err.toString())
        .contains("--asset-id: INVALID_URI")
        .contains("--representation-id: MISSING_MEMBER");
    assertThat(stdout()).isEmpty();
  }

  @Test
  void forbiddenEntriesAreNamedAndNothingIsWritten() throws IOException {
    assumeTrue(!System.getProperty("os.name", "").startsWith("Windows"));
    Path dir = snapshot();
    Files.createSymbolicLink(dir.resolve("link"), dir.resolve("a.csv"));
    write("snap/A.CSV", "y");
    Path manifest = tmp.resolve("m.json");
    assertThat(run(bindArgs(dir, "--manifest-out", manifest.toString()))).isEqualTo(2);
    assertThat(err.toString())
        .contains("entry \"A.CSV\": CASE_COLLISION")
        .contains("entry \"a.csv\": CASE_COLLISION")
        .contains("entry \"link\": SYMBOLIC_LINK");
    assertThat(manifest).doesNotExist();
  }

  @Test
  void emptySnapshot() throws IOException {
    Files.createDirectories(tmp.resolve("empty/sub"));
    assertThat(run(bindArgs(tmp.resolve("empty"), "--manifest-out", tmp.resolve("m").toString())))
        .isEqualTo(2);
    assertThat(err.toString()).contains("EMPTY_SNAPSHOT");
  }

  @Test
  void unwritableOutputIsAUsageError() throws IOException {
    Path file = write("f.csv", "x");
    assertThat(run(bindArgs(file, "--out", tmp.resolve("no/such/dir/b.json").toString())))
        .isEqualTo(2);
    assertThat(err.toString()).contains("cannot write");
  }

  // ---------------------------------------------------------------- verify-binding

  private Path bound(Path dir, Path manifest) {
    Path binding = tmp.resolve("binding.json");
    assertThat(
            run(bindArgs(dir, "--manifest-out", manifest.toString(), "--out", binding.toString())))
        .isZero();
    return binding;
  }

  @Test
  void verifyContentBinding() throws IOException {
    Path file = write("f.csv", "x");
    Path binding = tmp.resolve("b.json");
    assertThat(run(bindArgs(file, "--out", binding.toString()))).isZero();
    assertThat(run("verify-binding", file.toString(), "--binding", binding.toString())).isZero();
    assertThat(stdout()).contains("Result:     match", "Source:     binding");
    Files.writeString(file, "y");
    assertThat(run("verify-binding", file.toString(), "--binding", binding.toString()))
        .isEqualTo(1);
    assertThat(stdout()).contains("Result:     mismatch");
  }

  @Test
  void verifyManifestWithAndWithoutManifestFile() throws IOException {
    Path dir = snapshot();
    Path manifest = tmp.resolve("m.json");
    Path binding = bound(dir, manifest);
    assertThat(run("verify-binding", dir.toString(), "--binding", binding.toString())).isZero();
    assertThat(
            run(
                "verify-binding",
                dir.toString(),
                "--binding",
                binding.toString(),
                "--manifest",
                manifest.toString()))
        .isZero();

    write("snap/b/c.csv", "id\n9\n");
    write("snap/new.csv", "n");
    Files.delete(dir.resolve(".hidden"));
    assertThat(run("verify-binding", dir.toString(), "--binding", binding.toString())).isEqualTo(1);
    assertThat(stdout()).contains("Result:     mismatch", "--manifest");
    assertThat(
            run(
                "verify-binding",
                dir.toString(),
                "--binding",
                binding.toString(),
                "--manifest",
                manifest.toString()))
        .isEqualTo(1);
    assertThat(stdout())
        .contains("  changed  b/c.csv\n", "  added    new.csv\n", "  removed  .hidden\n");
  }

  @Test
  void verifyJsonListsTheDifferences() throws IOException {
    Path dir = snapshot();
    Path manifest = tmp.resolve("m.json");
    Path binding = bound(dir, manifest);
    write("snap/new.csv", "n");
    assertThat(
            run(
                "verify-binding",
                dir.toString(),
                "--binding",
                binding.toString(),
                "--manifest",
                manifest.toString(),
                "--json"))
        .isEqualTo(1);
    assertThat(stdout())
        .startsWith("{\"added\":[\"new.csv\"],\"changed\":[],\"digestKind\":\"manifest\"")
        .contains(
            "\"removed\":[]",
            "\"result\":\"mismatch\"",
            "\"signatureVerified\":false",
            "\"source\":\"binding\"");
  }

  @Test
  void manifestNotBound() throws IOException {
    Path dir = snapshot();
    Path manifest = tmp.resolve("m.json");
    Path binding = bound(dir, manifest);
    Path other = write("other.json", "{}");
    assertThat(
            run(
                "verify-binding",
                dir.toString(),
                "--binding",
                binding.toString(),
                "--manifest",
                other.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--manifest: MANIFEST_NOT_BOUND");
  }

  @Test
  void kindMismatch() throws IOException {
    Path dir = snapshot();
    Path binding = bound(dir, tmp.resolve("m.json"));
    assertThat(
            run("verify-binding", dir.resolve("a.csv").toString(), "--binding", binding.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("KIND_MISMATCH");
  }

  @Test
  void fromReportJwsAndJsonSayTheSignatureWasNotVerified() throws IOException {
    Path file = write("data.csv", "content");
    AssetBinding subject =
        BindingTestData.binding(DigestKind.CONTENT, Digests.sha256(Files.readAllBytes(file)));
    Path jws = Files.write(tmp.resolve("report.jwt"), BindingTestData.reportJws(subject));
    assertThat(run("verify-binding", file.toString(), "--from-report", jws.toString())).isZero();
    assertThat(stdout()).contains("Source:     report", "signature was NOT verified");
    Path json = Files.write(tmp.resolve("report.json"), BindingTestData.reportJson(subject));
    assertThat(run("verify-binding", file.toString(), "--from-report", json.toString(), "--json"))
        .isZero();
    assertThat(stdout())
        .contains("\"result\":\"match\"", "\"source\":\"report\"", "\"signatureVerified\":false");
  }

  @Test
  void fromRequestAndDecision() throws IOException {
    Path file = write("data.csv", "content");
    AssetBinding subject =
        BindingTestData.binding(DigestKind.CONTENT, Digests.sha256(Files.readAllBytes(file)));
    byte[] requestBytes = BindingTestData.requestJson(subject);
    Path request = Files.write(tmp.resolve("request.json"), requestBytes);
    assertThat(run("verify-binding", file.toString(), "--from-request", request.toString()))
        .isZero();
    assertThat(stdout()).contains("Source:     request");

    Path decision =
        Files.write(tmp.resolve("decision.json"), BindingTestData.decisionJson(requestBytes));
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--from-request",
                request.toString(),
                "--decision",
                decision.toString()))
        .isZero();
    assertThat(stdout()).contains("Decision:   " + BindingTestData.decisionId());
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--from-request",
                request.toString(),
                "--decision",
                decision.toString(),
                "--json"))
        .isZero();
    assertThat(stdout()).contains("\"decision\":\"" + BindingTestData.decisionId() + "\"");

    Path other =
        Files.write(
            tmp.resolve("other-decision.json"),
            BindingTestData.decisionJson("x".getBytes(StandardCharsets.UTF_8)));
    Files.writeString(file, "changed"); // must not matter: the request check comes first
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--from-request",
                request.toString(),
                "--decision",
                other.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("REQUEST_NOT_PINNED");
    assertThat(stdout()).isEmpty();
  }

  @Test
  void exactlyOneSource() throws IOException {
    Path file = write("data.csv", "x");
    Path any = write("any.json", "{}");
    assertThat(run("verify-binding", file.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("exactly one of");
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--binding",
                any.toString(),
                "--from-report",
                any.toString()))
        .isEqualTo(2);
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--binding",
                any.toString(),
                "--decision",
                any.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--decision can only be used together with --from-request");
  }

  @Test
  void malformedInputsHaveOffCoreCodesAndPointers() throws IOException {
    Path file = write("data.csv", "x");
    Path bad =
        write(
            "bad.json",
            "{\"assetId\":\"x\",\"representationId\":\"https://a\",\"snapshotId\":\"https://b\","
                + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"0\"}}");
    assertThat(run("verify-binding", file.toString(), "--binding", bad.toString())).isEqualTo(2);
    assertThat(err.toString())
        .contains("--binding at /assetId: INVALID_URI")
        .contains("--binding at /digest/value: INVALID_DIGEST");
    Path notJws = write("r.jwt", "not-a-jws");
    assertThat(run("verify-binding", file.toString(), "--from-report", notJws.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--from-report: MALFORMED_JWS");
    Path emptyObject = write("e.json", "{}");
    assertThat(run("verify-binding", file.toString(), "--from-request", emptyObject.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--from-request: MISSING_MEMBER");
    Path request =
        Files.write(
            tmp.resolve("q.json"),
            BindingTestData.requestJson(
                BindingTestData.binding(DigestKind.CONTENT, Digests.sha256(new byte[0]))));
    assertThat(
            run(
                "verify-binding",
                file.toString(),
                "--from-request",
                request.toString(),
                "--decision",
                emptyObject.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--decision: MISSING_MEMBER");
  }

  @Test
  void missingInputFileIsAUsageError() throws IOException {
    Path file = write("data.csv", "x");
    assertThat(run("verify-binding", file.toString(), "--binding", tmp.resolve("nope").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--binding: cannot read");
  }

  @Test
  void everyBindingCommandHasHelp() {
    for (String command : List.of("bind", "verify-binding", "manifest-format")) {
      assertThat(run(command, "--help")).as(command).isZero();
      assertThat(stdout()).isEmpty(); // picocli prints help through its own writer
    }
  }
}
