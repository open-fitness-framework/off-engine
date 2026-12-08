package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.FitnessReportCredential;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.keys.GeneratedKey;
import org.openfitnessframework.off.engine.keys.KeyHistory;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.report.MethodDocument;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck;
import picocli.CommandLine;

/** {@code ofe assess}, {@code ofe order-format}, {@code ofe method} (AC-1, AC-5, AC-11, AC-18). */
@SuppressWarnings("NullAway") // members known to be present
class AssessCommandTest {

  private static final String ISSUER = "https://ofe.example.org";
  private static final Definition D = TestDefinitions.test("https://example.org/def/topology");
  private static final String IDS =
      "\"assetId\":\"https://d.example/a\",\"representationId\":\"https://d.example/a/csv\","
          + "\"snapshotId\":\"https://d.example/a/s1\"";

  @TempDir Path temp;

  private final Map<String, String> env = new HashMap<>();
  private ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private StringWriter out = new StringWriter();
  private StringWriter err = new StringWriter();
  private GeneratedKey key;
  private Path data;

  @BeforeEach
  void setUp() throws IOException {
    Path keyFile = temp.resolve("key.jwk");
    key = KeyStore.create().generate(ISSUER, keyFile, KeyHistory.empty()).value();
    Path plugins = Files.createDirectories(temp.resolve("plugins"));
    TestJars.pluginJar(
        plugins,
        "topology.jar",
        List.of("org.example.topo.TopologyCheck"),
        new PluginCheck(
            "org.example.topo.TopologyCheck", "https://example.org/checks/topology", D));
    env.put("OFE_ISSUER", ISSUER);
    env.put("OFE_SIGNING_KEY_FILE", keyFile.toString());
    env.put("OFE_PLUGIN_DIR", plugins.toString());
    data = Files.createDirectories(temp.resolve("data"));
    Files.writeString(data.resolve("roads.csv"), "id\n1\n");
  }

  private int run(String... args) {
    stdout = new ByteArrayOutputStream();
    out = new StringWriter();
    err = new StringWriter();
    CommandLine cli = Ofe.commandLine(new Ofe(stdout, env, Clock.systemUTC(), new SecureRandom()));
    cli.setOut(new PrintWriter(out, true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  private String stdoutText() {
    return stdout.toString(StandardCharsets.UTF_8);
  }

  private static String json(org.openfitnessframework.off.core.json.JsonValue value) {
    return new String(Jcs.write(value).value(), StandardCharsets.UTF_8);
  }

  private static String statement(String id) {
    return "{\"id\":\""
        + id
        + "\",\"definition\":"
        + json(D.ref().toJson())
        + ",\"parameters\":{\"layer\":\"roads\"}}";
  }

  private Path statementsOrder() throws IOException {
    return Files.writeString(
        temp.resolve("order.json"),
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{"
            + IDS
            + ",\"location\":{\"path\":\"data\"}},\"statements\":["
            + statement("topology")
            + "]}");
  }

  private byte[] profile() {
    return ("{\"specVersion\":\"0.3-draft\",\"type\":\"FitnessProfile\","
            + "\"id\":\"https://profiles.example.org/roads\",\"version\":\"1\",\"name\":\"Roads\","
            + "\"purpose\":{\"id\":\"https://purposes.example.org/routing\","
            + "\"description\":\"Routing\"},\"requirements\":[{\"id\":\"topology\","
            + "\"description\":\"Topology\",\"statement\":{\"definition\":"
            + json(D.ref().toJson())
            + ",\"parameters\":{\"layer\":\"roads\"}},\"condition\":{\"operator\":\"eq\","
            + "\"expected\":{\"type\":\"boolean\",\"value\":true}}},{\"id\":\"other\","
            + "\"description\":\"No check\",\"statement\":{\"definition\":{\"id\":"
            + "\"https://example.org/def/none\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + "9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d\"}},"
            + "\"parameters\":{}},\"condition\":{\"operator\":\"eq\",\"expected\":"
            + "{\"type\":\"boolean\",\"value\":true}}}]}")
        .getBytes(StandardCharsets.UTF_8);
  }

  private String profileRef() {
    return "{\"id\":\"https://profiles.example.org/roads\",\"digest\":{\"algorithm\":"
        + "\"sha-256\",\"value\":\""
        + Digests.sha256(profile()).value()
        + "\"}}";
  }

  private FitnessReportCredential verify(byte[] jws) {
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(jws, InMemoryKeyLookup.of(ISSUER, key.kid(), key.publicKey()));
    assertThat(verified.violations()).isEmpty();
    return verified.value().credential();
  }

  // ------------------------------------------------------------------------------ AC-18

  @Test
  void assessWritesAVerifiableJwsAndASummary() throws IOException {
    assertThat(run("assess", "--order", statementsOrder().toString())).isZero();
    byte[] jws = stdout.toByteArray();
    assertThat(stdoutText()).matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    FitnessReport report = verify(jws).offReport();
    assertThat(report.assertions().get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(report.assessment().tools())
        .extracting(org.openfitnessframework.off.core.model.Tool::id)
        .contains("https://example.org/checks/topology");
    assertThat(err.toString())
        .contains("Issued report " + ISSUER + "/reports/")
        .contains("earl:passed: 1");
    assertNoVerdict(stdoutText() + err);
  }

  @Test
  void decodedPrintsTheCredentialAndJsonTheSummary() throws IOException {
    Path order = statementsOrder();
    assertThat(run("assess", "--order", order.toString(), "--decoded", "--json")).isZero();
    String credential = stdoutText();
    assertThat(FitnessReportCredential.read(stdout.toByteArray()).isValid()).isTrue();
    assertThat(credential).startsWith("{\"@context\"");
    String summary =
        err.toString().lines().filter(l -> l.startsWith("{\"")).reduce("", (a, b) -> b);
    assertThat(summary)
        .contains("\"reportId\":\"" + ISSUER + "/reports/")
        .contains("\"recordsByResult\":{\"earl:passed\":1}")
        .contains("\"records\":1")
        .contains("\"report\":{\"digest\":");
    assertNoVerdict(credential + summary);
  }

  @Test
  void outWritesTheReportToAFile() throws IOException {
    Path file = temp.resolve("report.jws");
    assertThat(run("assess", "--order", statementsOrder().toString(), "--out", file.toString()))
        .isZero();
    assertThat(stdout.size()).isZero();
    verify(Files.readAllBytes(file));
  }

  // ------------------------------------------------------------------------------ PROJ-24

  @Test
  @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
  void assessRunsAV2CheckWithReadOnlyCopiesOfTheConfiguredArtifacts() throws IOException {
    // AC-12 in the CLI: the real launcher, the configured artifact directory, the signed record
    ArtifactReaderChecks.Artifacts artifacts =
        ArtifactReaderChecks.artifacts(temp.resolve("artifacts"));
    Path ext = Files.createDirectories(temp.resolve("ext"));
    ArtifactReaderChecks.v2Check(ext);
    Path order =
        Files.writeString(
            temp.resolve("order-v2.json"),
            "{\"format\":\""
                + OrderFormat.ID
                + "\",\"snapshot\":{"
                + IDS
                + ",\"location\":{\"path\":\"data\"}},\"statements\":[{\"id\":\"v2\","
                + "\"definition\":"
                + json(ArtifactReaderChecks.V2.ref().toJson())
                + ",\"parameters\":"
                + json(artifacts.parameters())
                + "}]}");
    assertThat(
            run(
                "assess",
                "--order",
                order.toString(),
                "--external-checks-dir",
                ext.toString(),
                "--artifact-dir",
                artifacts.directory().toString()))
        .as("%s", err)
        .isZero();
    FitnessReport report = verify(stdout.toByteArray()).offReport();
    var record = report.assertions().get(0);
    assertThat(record.limitations()).isEmpty();
    assertThat(record.result().outcome()).isEqualTo(Outcome.PASSED);
    var reported = ArtifactReaderChecks.reported(record.details());
    assertThat(reported).hasSize(7);
    assertThat(reported)
        .filteredOn(m -> Boolean.TRUE.equals(m.get("available")))
        .extracting(m -> (String) m.get("id"))
        .containsExactlyInAnyOrderElementsOf(
            artifacts.available().stream().map(r -> r.id()).toList());
    assertThat(reported)
        .filteredOn(m -> Boolean.TRUE.equals(m.get("available")))
        .allSatisfy(m -> assertThat(m.get("sha256")).isEqualTo(m.get("digest")));
  }

  private static void assertNoVerdict(String text) {
    String lower = text.toLowerCase(java.util.Locale.ROOT);
    assertThat(lower).doesNotContain("\"fit\"").doesNotContain("unfit").doesNotContain(" fit ");
    assertThat(lower.replace("earl:passed", "")).doesNotContain("pass");
  }

  // ------------------------------------------------------------------------------ AC-5, AC-6

  @Test
  void shortcutsGiveTheSameReportAsTheOrderFile() throws IOException {
    Path cas = Files.createDirectories(temp.resolve("cas/sha-256"));
    Files.write(cas.resolve(Digests.sha256(profile()).value()), profile());
    Path order =
        Files.writeString(
            temp.resolve("profile-order.json"),
            "{\"format\":\""
                + OrderFormat.ID
                + "\",\"snapshot\":{"
                + IDS
                + ",\"location\":{\"path\":\"data\"}},\"profile\":"
                + profileRef()
                + "}");
    assertThat(
            run(
                "assess",
                "--order",
                order.toString(),
                "--artifact-dir",
                cas.getParent().toString()))
        .isZero();
    FitnessReport fromOrder = verify(stdout.toByteArray()).offReport();

    Path profileFile = Files.write(temp.resolve("profile.json"), profile());
    assertThat(
            run(
                "assess",
                "--profile-file",
                profileFile.toString(),
                "--data",
                data.toString(),
                "--asset-id",
                "https://d.example/a",
                "--representation-id",
                "https://d.example/a/csv",
                "--snapshot-id",
                "https://d.example/a/s1"))
        .isZero();
    FitnessReport fromShortcuts = verify(stdout.toByteArray()).offReport();

    env.put("OFE_ARTIFACT_DIRS", cas.getParent().toString());
    assertThat(
            run(
                "assess",
                "--profile",
                profileRef(),
                "--data",
                data.toString(),
                "--asset-id",
                "https://d.example/a",
                "--representation-id",
                "https://d.example/a/csv",
                "--snapshot-id",
                "https://d.example/a/s1"))
        .isZero();
    FitnessReport fromRef = verify(stdout.toByteArray()).offReport();

    for (FitnessReport other : List.of(fromShortcuts, fromRef)) {
      assertThat(other.assertions()).isEqualTo(fromOrder.assertions());
      assertThat(other.subject()).isEqualTo(fromOrder.subject());
      assertThat(other.assessment().tools()).isEqualTo(fromOrder.assessment().tools());
      assertThat(other.assessment().method()).isEqualTo(MethodDocument.v1().ref());
    }
    assertThat(fromOrder.assertions()).extracting(r -> r.id()).containsExactly("topology", "other");
  }

  @Test
  void bindingShortcutIsVerified() throws IOException {
    Path binding = temp.resolve("binding.json");
    Path manifest = temp.resolve("manifest.json");
    assertThat(
            run(
                "bind",
                data.toString(),
                "--asset-id",
                "https://d.example/a",
                "--representation-id",
                "https://d.example/a/csv",
                "--snapshot-id",
                "https://d.example/a/s1",
                "--manifest-out",
                manifest.toString(),
                "--out",
                binding.toString()))
        .isZero();
    Path profileFile = Files.write(temp.resolve("profile.json"), profile());
    List<String> args =
        new ArrayList<>(
            List.of(
                "assess",
                "--profile-file",
                profileFile.toString(),
                "--data",
                data.toString(),
                "--binding",
                binding.toString(),
                "--manifest",
                manifest.toString()));
    assertThat(run(args.toArray(String[]::new))).isZero();
    Files.writeString(data.resolve("roads.csv"), "changed");
    assertThat(run(args.toArray(String[]::new))).isEqualTo(2);
    assertThat(err.toString()).contains("entry \"roads.csv\": BINDING_MISMATCH");
    assertThat(stdout.size()).isZero();
  }

  @Test
  void profileFileAndRefWithDifferentDigestsAreRejected() throws IOException {
    Path profileFile =
        Files.write(
            temp.resolve("profile.json"),
            (new String(profile(), StandardCharsets.UTF_8) + "\n")
                .getBytes(StandardCharsets.UTF_8));
    assertThat(
            run(
                "assess",
                "--profile",
                profileRef(),
                "--profile-file",
                profileFile.toString(),
                "--data",
                data.toString(),
                "--asset-id",
                "https://d.example/a",
                "--representation-id",
                "https://d.example/a/csv",
                "--snapshot-id",
                "https://d.example/a/s1"))
        .isEqualTo(2);
    assertThat(err.toString()).contains("order at /profile/digest: DIGEST_MISMATCH");
  }

  // ------------------------------------------------------------------------------ AC-19

  @Test
  void invalidInputExitsWith2BeforeAnythingRuns() throws IOException {
    Path bad =
        Files.writeString(
            temp.resolve("bad.json"),
            "{\"format\":\"" + OrderFormat.ID + "\",\"snapshot\":{},\"statements\":[]}");
    assertThat(run("assess", "--order", bad.toString())).isEqualTo(2);
    assertThat(err.toString())
        .contains("order at /snapshot: MISSING_MEMBER")
        .contains("order at /statements: EMPTY_ARRAY");
    assertThat(stdout.size()).isZero();

    assertThat(run("assess", "--order", bad.toString(), "--data", "x")).isEqualTo(2);
    assertThat(err.toString()).contains("--order cannot be combined");
    assertThat(run("assess")).isEqualTo(2);
    assertThat(run("assess", "--data", data.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("--profile <ref> or --profile-file <file> is required");
    assertThat(run("assess", "--data", data.toString(), "--profile", "{")).isEqualTo(2);
    assertThat(err.toString()).contains("--profile");
    Path brokenProfile = Files.writeString(temp.resolve("broken.json"), "{}");
    assertThat(run("assess", "--data", data.toString(), "--profile-file", brokenProfile.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("profile: MISSING_MEMBER");
    Path brokenBinding = Files.writeString(temp.resolve("binding.json"), "{");
    assertThat(
            run(
                "assess",
                "--data",
                data.toString(),
                "--profile",
                profileRef(),
                "--binding",
                brokenBinding.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--binding");
    assertThat(run("assess", "--order", temp.resolve("missing.json").toString())).isEqualTo(2);
  }

  @Test
  void missingSigningKeyExitsWith2() throws IOException {
    env.remove("OFE_SIGNING_KEY_FILE");
    assertThat(run("assess", "--order", statementsOrder().toString())).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_KEY");
    assertThat(stdout.size()).isZero();
  }

  @Test
  void invalidCheckConfigurationExitsWith2() throws IOException {
    Path config =
        Files.writeString(
            temp.resolve("checks.json"),
            "{\"id\":\"urn:x\",\"checks\":{\"https://example.org/checks/unknown\":{}}}");
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--check-configuration",
                config.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("UNKNOWN_CHECK_IN_CONFIGURATION");
  }

  @Test
  void rejectedOrderExitsWith2() throws IOException {
    Path order =
        Files.writeString(
            temp.resolve("order.json"),
            "{\"format\":\""
                + OrderFormat.ID
                + "\",\"snapshot\":{"
                + IDS
                + ",\"location\":{\"path\":\"data\"}},\"statements\":["
                + statement("topology")
                + "],\"corrects\":\"https://other.example/reports/1\"}");
    assertThat(run("assess", "--order", order.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("order at /corrects: INVALID_CORRECTS");
  }

  // ------------------------------------------------------------------------------ AC-1, AC-11

  @Test
  void orderFormatAndMethodArePrintedExactlyOrAsRef() throws IOException {
    assertThat(run("order-format")).isZero();
    assertThat(stdout.toByteArray()).isEqualTo(OrderFormat.v1().bytes());
    assertThat(run("order-format", "--ref")).isZero();
    assertThat(stdoutText()).isEqualTo(json(OrderFormat.v1().ref().toJson()));
    assertThat(run("method")).isZero();
    assertThat(stdout.toByteArray()).isEqualTo(MethodDocument.v1().bytes());
    Path file = temp.resolve("method-ref.json");
    assertThat(run("method", "--json", "--out", file.toString())).isZero();
    assertThat(Files.readString(file)).isEqualTo(json(MethodDocument.v1().ref().toJson()));
    Path format = temp.resolve("format.json");
    assertThat(run("order-format", "--out", format.toString())).isZero();
    assertThat(Files.readAllBytes(format)).isEqualTo(OrderFormat.v1().bytes());
  }

  @Test
  void configShowListsTheNewSettings() throws IOException {
    Path cas = Files.createDirectories(temp.resolve("cas/sha-256")).getParent();
    assertThat(
            run(
                "config",
                "show",
                "--artifact-dir",
                cas.toString(),
                "--artifact-dir",
                temp.toString(),
                "--check-configuration",
                "checks.json"))
        .isZero();
    assertThat(out.toString())
        .contains("artifactDirectories = " + cas + java.io.File.pathSeparator + temp)
        .contains("checkConfiguration = checks.json  [option --check-configuration]");
  }

  // ------------------------------------------------------------------------------ PROJ-8

  private static final String BASE = "https://evidence.example.org/ofe/";

  private static String hex(String content) {
    return Digests.sha256(content.getBytes(StandardCharsets.UTF_8)).value();
  }

  @Test
  void evidenceDirReceivesTheFilesTheReportPins() throws IOException {
    env.put("OFE_EVIDENCE_BASE_URL", BASE);
    Path dir = temp.resolve("evidence");
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-dir",
                dir.toString(),
                "--json"))
        .isZero();
    FitnessReport report = verify(stdout.toByteArray()).offReport();
    assertThat(report.evidence()).hasSize(1);
    assertThat(report.evidence().get(0).href()).isEqualTo(BASE + hex("checked"));
    assertThat(report.evidence().get(0).description()).isEqualTo("log");
    assertThat(report.assertions().get(0).evidence()).containsExactly("e1");
    assertThat(Files.readString(dir.resolve(hex("checked")))).isEqualTo("checked");
    assertThat(Files.readString(dir.resolve(hex("checked") + ".json")))
        .isEqualTo("{\"mediaType\":\"text/plain\",\"size\":7}");
    String summary =
        err.toString().lines().filter(l -> l.startsWith("{\"")).reduce("", (a, b) -> b);
    assertThat(summary)
        .contains(
            "\"evidence\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\"" + hex("checked"))
        .contains("\"mediaType\":\"text/plain\"")
        .contains("\"size\":7");
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-dir",
                dir.toString()))
        .isZero();
    assertThat(err.toString()).contains("evidence:   1 item(s), 1 file(s) stored");
  }

  @Test
  void evidenceOnWithoutEvidenceDirExitsWith2() throws IOException {
    env.put("OFE_EVIDENCE_BASE_URL", BASE);
    assertThat(run("assess", "--order", statementsOrder().toString())).isEqualTo(2);
    assertThat(err.toString()).contains("EVIDENCE_DIR_REQUIRED");
    assertThat(stdout.size()).isZero();
  }

  @Test
  void invalidEvidenceBaseUrlExitsWith2() throws IOException {
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-base-url",
                "https://evidence.example.org/no-slash",
                "--evidence-dir",
                temp.resolve("e").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_EVIDENCE_BASE_URL");
  }

  @Test
  void evidenceDirWhileEvidenceIsOffWarnsAndWritesNothing() throws IOException {
    Path dir = temp.resolve("evidence");
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-dir",
                dir.toString()))
        .isZero();
    assertThat(err.toString())
        .contains("warning: --evidence-dir is ignored because evidence is off");
    assertThat(dir).doesNotExist();
    FitnessReport report = verify(stdout.toByteArray()).offReport();
    assertThat(report.evidence()).isEmpty();
    assertThat(report.assertions().get(0).evidence()).isEmpty();
  }

  @Test
  void oversizedReportExitsWith3AndNothingIsWritten() throws IOException {
    Path dir = temp.resolve("evidence");
    Path file = temp.resolve("report.jws");
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-base-url",
                BASE,
                "--evidence-dir",
                dir.toString(),
                "--max-report-bytes",
                "200",
                "--out",
                file.toString()))
        .isEqualTo(3);
    assertThat(err.toString()).contains("REPORT_TOO_LARGE");
    assertThat(file).doesNotExist();
    assertThat(dir).doesNotExist();
  }

  @Test
  void corruptEvidenceStoreExitsWith3() throws IOException {
    Path dir = Files.createDirectories(temp.resolve("evidence"));
    Files.writeString(dir.resolve(hex("checked")), "other");
    env.put("OFE_EVIDENCE_BASE_URL", BASE);
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--evidence-dir",
                dir.toString()))
        .isEqualTo(3);
    assertThat(err.toString()).contains("EVIDENCE_STORE_CORRUPT");
    assertThat(stdout.size()).isZero();
    assertThat(Files.readString(dir.resolve(hex("checked")))).isEqualTo("other");
  }

  @Test
  void configShowShowsEvidenceAndTheLimits() {
    assertThat(run("config", "show")).isZero();
    assertThat(out.toString())
        .contains("evidence: off")
        .contains("evidenceBaseUrl = (not set)")
        .contains("maxReportBytes = 1048576  [default]")
        .contains("maxDetailsBytes = 65536  [default]")
        .contains("maxEvidenceFileBytes = 16777216  [default]")
        .contains("maxEvidenceBytesPerReport = 268435456  [default]");
    assertThat(run("config", "show", "--evidence-base-url", BASE, "--max-details-bytes", "100"))
        .isZero();
    assertThat(out.toString())
        .contains("evidence: on (" + BASE + ")")
        .contains("maxDetailsBytes = 100  [option --max-details-bytes]");
    assertThat(run("config", "show", "--json", "--evidence-base-url", BASE)).isZero();
    assertThat(out.toString())
        .contains("\"evidence\":\"on\"")
        .contains("\"maxReportBytes\":{\"source\":\"default\",\"value\":\"1048576\"}");
    assertThat(run("config", "show", "--evidence-base-url", "http://x/", "--max-report-bytes", "0"))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_EVIDENCE_BASE_URL").contains("INVALID_CONFIG");
  }

  // ------------------------------------------------------------------------------ PROJ-12

  private Path urlOrder(String url) throws IOException {
    return Files.writeString(
        temp.resolve("url-order.json"),
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{"
            + IDS
            + ",\"location\":{\"url\":\""
            + url
            + "\"}},\"statements\":["
            + statement("topology")
            + "]}");
  }

  @Test
  void urlOrdersAreDownloadedAndTheComputedBindingIsReported() throws IOException {
    byte[] roads = "id\n1\n".getBytes(StandardCharsets.UTF_8);
    try (TestHttpsServer server = new TestHttpsServer()) {
      server.ok("/roads.csv", roads);
      Path order = urlOrder(server.url("/roads.csv?sig=1"));
      String ca = TestTls.get().caPem().toString();
      assertThat(
              run(
                  "assess",
                  "--order",
                  order.toString(),
                  "--download-allow",
                  "localhost",
                  "--download-ca",
                  ca,
                  "--download-parallelism",
                  "2",
                  "--download-total-timeout",
                  "PT5M"))
          .as(err.toString())
          .isZero();
      FitnessReportCredential credential = verify(stdout.toByteArray());
      assertThat(credential.offReport().subject().digest()).isEqualTo(Digests.sha256(roads));
      assertThat(err.toString())
          .contains("binding:    computed from the downloaded data (the order has no binding)");

      assertThat(
              run(
                  "assess",
                  "--order",
                  order.toString(),
                  "--json",
                  "--download-allow",
                  "localhost:" + server.port(),
                  "--download-ca",
                  ca))
          .isZero();
      assertThat(err.toString())
          .contains("\"bindingOrigin\":\"computed-from-download\"")
          .contains("\"binding\":{\"assetId\":\"https://d.example/a\"");

      // the same order with an empty allowlist: blocked, exit 2, no report
      assertThat(run("assess", "--order", order.toString(), "--download-ca", ca)).isEqualTo(2);
      assertThat(err.toString())
          .contains("ofe: the snapshot: DOWNLOAD_BLOCKED: https://localhost/roads.csv:")
          .doesNotContain("sig=1");
      assertThat(stdout.toByteArray()).isEmpty();
      assertThat(server.count("/roads.csv")).isEqualTo(2);
    }
  }

  @Test
  void localOrdersReportTheirBindingOrigin() throws IOException {
    assertThat(run("assess", "--order", statementsOrder().toString())).isZero();
    assertThat(err.toString())
        .contains("binding:    computed from the data (the order has no binding)");
    assertThat(
            run("config", "show", "--download-allow", "a.test", "--download-allow", "b.test:8443"))
        .isZero();
    assertThat(out.toString())
        .contains("downloadAllowlist = a.test,b.test:8443  [option --download-allow]");
  }

  @Test
  void invalidDownloadSettingsExitWith2() throws IOException {
    assertThat(
            run(
                "assess",
                "--order",
                statementsOrder().toString(),
                "--download-allow",
                "*.example",
                "--download-idle-timeout",
                "soon"))
        .isEqualTo(2);
    assertThat(err.toString())
        .contains("INVALID_CONFIG")
        .contains("invalid allowlist entry")
        .contains("downloadIdleTimeout");
  }

  private String topologyEntry() throws IOException {
    try {
      return "sha-256:"
          + java.util.HexFormat.of()
              .formatHex(
                  java.security.MessageDigest.getInstance("SHA-256")
                      .digest(Files.readAllBytes(temp.resolve("plugins").resolve("topology.jar"))));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void anAllowlistThatListsTheJarGivesTheSameRecords() throws IOException {
    // PROJ-21 AC-6: same outcome and tools with the allowlist
    env.put("OFE_PLUGIN_ALLOWLIST", topologyEntry());
    assertThat(run("assess", "--order", statementsOrder().toString())).isZero();
    FitnessReport report = verify(stdout.toByteArray()).offReport();
    assertThat(report.assertions().get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(report.assessment().tools())
        .extracting(org.openfitnessframework.off.core.model.Tool::id)
        .contains("https://example.org/checks/topology");
  }

  @Test
  void anUnlistedJarStopsAssessAndConformanceInfo() throws IOException {
    // PROJ-21 AC-5
    String entry = topologyEntry();
    env.put("OFE_PLUGIN_ALLOWLIST", "sha-256:" + "9".repeat(64));
    assertThat(run("assess", "--order", statementsOrder().toString())).isEqualTo(2);
    assertThat(err.toString())
        .contains("PLUGIN_NOT_ALLOWED")
        .contains("topology.jar")
        .contains(entry);
    assertThat(stdout.size()).isZero();
    assertThat(run("conformance", "info", "--out", temp.resolve("info.json").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("PLUGIN_NOT_ALLOWED");
  }
}
