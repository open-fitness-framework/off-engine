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
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import org.openfitnessframework.off.engine.publish.TestReports.EvidenceFile;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code ofe publish} (PROJ-17 AC-15 to AC-18, AC-22) against the stand-in OFC. */
@SuppressWarnings("NullAway") // members known to be present
class PublishCommandTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir Path temp;

  private final Map<String, String> env = new HashMap<>();
  private ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private StringWriter err = new StringWriter();
  private StandInOfc ofc;
  private String token;
  private Path tokenFile;
  private Path evidenceDir;
  private EvidenceFile log;
  private EvidenceFile table;
  private Path report;

  @BeforeEach
  void setUp() throws IOException {
    ofc = new StandInOfc();
    token = "ofc-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(temp.resolve("token"), token);
    evidenceDir = temp.resolve("evidence");
    log = TestReports.evidence("{\"log\":true}", "application/json");
    table = TestReports.evidence("a,b\n1,2\n", "text/csv");
    TestReports.writeEvidence(evidenceDir, List.of(log, table));
    report =
        Files.write(
            temp.resolve("report.jws"),
            TestReports.jws(ofc.baseUrl() + "artifacts/sha256/", List.of(log, table)));
  }

  @AfterEach
  void tearDown() {
    assertThat(ofc.violations()).isEmpty();
    ofc.close();
  }

  private int run(String... args) {
    stdout = new ByteArrayOutputStream();
    err = new StringWriter();
    CommandLine cli = Ofe.commandLine(new Ofe(stdout, env, Clock.systemUTC(), new SecureRandom()));
    cli.setOut(new PrintWriter(new StringWriter(), true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  private int publish(String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "publish",
                "--report",
                report.toString(),
                "--evidence-dir",
                evidenceDir.toString(),
                "--ofc",
                ofc.baseUrl(),
                "--token-file",
                tokenFile.toString(),
                "--ofc-ca-file",
                StandInOfc.caPem().toString()));
    args.addAll(List.of(extra));
    return run(args.toArray(String[]::new));
  }

  private String out() {
    return stdout.toString(StandardCharsets.UTF_8);
  }

  private String reportDigest() throws IOException {
    return TestReports.evidence(Files.readString(report), "x").sha256();
  }

  @Test
  void publishesThenARerunIsUnchanged() throws IOException {
    assertThat(publish()).as(err.toString()).isZero();
    String digest = reportDigest();
    String url = "https://localhost:" + ofc.port() + "/ofc/v1/artifacts/sha256/" + digest;
    assertThat(out())
        .isEqualTo(
            "evidence "
                + log.sha256()
                + " stored\nevidence "
                + table.sha256()
                + " stored\nreport "
                + digest
                + " stored\nurl "
                + url
                + "\n");
    assertThat(ofc.requests())
        .extracting(StandInOfc.Request::op)
        .containsExactly(Op.PUBLISHER, Op.EVIDENCE, Op.EVIDENCE, Op.REPORT);
    assertThat(err.toString()).doesNotContain(token);

    assertThat(publish("--json")).isZero();
    JsonNode result = JSON.readTree(out());
    assertThat(result.path("status").asString()).isEqualTo("published");
    assertThat(result.path("url").asString()).isEqualTo(url);
    assertThat(result.has("code")).isFalse();
    assertThat(result.path("parts")).hasSize(3);
    for (JsonNode part : result.path("parts")) {
      assertThat(part.path("result").asString()).isEqualTo("unchanged");
      assertThat(part.path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    }
    assertThat(result.path("parts").get(2).path("type").asString()).isEqualTo("report");
    assertThat(result.path("parts").get(2).path("digest").path("value").asString())
        .isEqualTo(digest);
  }

  @Test
  void aRefusedEvidenceFileExitsOneAndTheReportIsNotSent() throws IOException {
    EvidenceFile svg = TestReports.evidence("<svg/>", "image/svg+xml");
    TestReports.writeEvidence(evidenceDir, List.of(svg));
    Files.write(report, TestReports.jws(ofc.baseUrl() + "artifacts/sha256/", List.of(svg)));
    assertThat(publish("--json")).isEqualTo(1);
    JsonNode result = JSON.readTree(out());
    assertThat(result.path("status").asString()).isEqualTo("failed");
    assertThat(result.path("code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(result.path("parts").get(0).path("result").asString()).isEqualTo("refused");
    assertThat(result.path("parts").get(0).path("code").asString())
        .isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(ofc.count(Op.REPORT)).isZero();
    assertThat(err.toString()).contains("UNSUPPORTED_MEDIA_TYPE");
  }

  @Test
  void aRefusedReportExitsOneWithItsCode() {
    ofc.script(Op.REPORT, 422, "REPORT_REJECTED", null);
    assertThat(publish()).isEqualTo(1);
    assertThat(out()).contains(" refused REPORT_REJECTED\n").doesNotContain("url ");
  }

  @Test
  void aTransientFailureIsRetried() {
    ofc.script(Op.EVIDENCE, 503, "TEMPORARY_STORAGE_UNAVAILABLE", 1);
    assertThat(publish()).as(err.toString()).isZero();
    assertThat(ofc.count(Op.EVIDENCE)).isEqualTo(3);
  }

  @Test
  void aTokenWithoutThePublisherRoleExitsOneBeforeAnyUpload() {
    ofc.token(token, false);
    assertThat(publish()).isEqualTo(1);
    assertThat(out()).isEmpty();
    assertThat(err.toString()).contains("OFC_NOT_PUBLISHER");
    assertThat(ofc.requests()).extracting(StandInOfc.Request::op).containsExactly(Op.PUBLISHER);

    assertThat(publish("--json")).isEqualTo(1);
    assertThat(JSON.readTree(out()).path("code").asString()).isEqualTo("OFC_NOT_PUBLISHER");
  }

  @Test
  void anUnreachableOfcExitsFourAfterRetryFor() {
    String base = ofc.baseUrl();
    ofc.close();
    long start = System.nanoTime();
    int code =
        run(
            "publish",
            "--report",
            report.toString(),
            "--evidence-dir",
            evidenceDir.toString(),
            "--ofc",
            base,
            "--token-file",
            tokenFile.toString(),
            "--ofc-ca-file",
            StandInOfc.caPem().toString(),
            "--retry-for",
            "PT2S",
            "--json");
    assertThat(code).isEqualTo(4);
    assertThat(System.nanoTime() - start).isGreaterThan(1_900_000_000L);
    JsonNode result = JSON.readTree(out());
    assertThat(result.path("status").asString()).isEqualTo("unavailable");
    assertThat(result.path("code").asString()).isEqualTo("OFC_UNREACHABLE");
    assertThat(err.toString()).contains("OFC_UNREACHABLE");
  }

  @Test
  void anUnreachableOfcDuringThePublicationExitsFour() {
    for (int i = 0; i < 10; i++) {
      ofc.script(Op.EVIDENCE, 503, "TEMPORARY_STORAGE_UNAVAILABLE", 5);
    }
    assertThat(publish("--retry-for", "PT1S", "--json")).isEqualTo(4);
    JsonNode result = JSON.readTree(out());
    assertThat(result.path("status").asString()).isEqualTo("unavailable");
    assertThat(result.path("code").asString()).isEqualTo("TEMPORARY_STORAGE_UNAVAILABLE");
    assertThat(result.has("url")).isFalse();
    assertThat(ofc.count(Op.REPORT)).isZero();
  }

  @Test
  void missingOrMismatchingEvidenceExitsTwoAndNothingIsSent() throws IOException {
    Files.delete(evidenceDir.resolve(table.sha256()));
    Files.writeString(evidenceDir.resolve(log.sha256()), "changed");
    assertThat(publish()).isEqualTo(2);
    assertThat(err.toString())
        .contains("EVIDENCE_MISSING")
        .contains(table.sha256())
        .contains("EVIDENCE_DIGEST_MISMATCH")
        .contains(log.sha256());
    assertThat(ofc.requests()).isEmpty();

    assertThat(
            run(
                "publish",
                "--report",
                report.toString(),
                "--ofc",
                ofc.baseUrl(),
                "--token-file",
                tokenFile.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--evidence-dir");
  }

  @Test
  void invalidInputOrConfigurationExitsTwo() throws IOException {
    Files.writeString(report, "not a report");
    assertThat(publish()).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_REPORT");

    assertThat(run("publish", "--report", report.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_OFC_BASE_URL");

    assertThat(run("publish", "--report", report.toString(), "--ofc", "http://ofc.example/"))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_OFC_BASE_URL");

    assertThat(
            run(
                "publish",
                "--report",
                temp.resolve("missing.jws").toString(),
                "--ofc",
                ofc.baseUrl(),
                "--token-file",
                tokenFile.toString()))
        .isEqualTo(2);
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void theTokenVariableIsRefused() {
    env.put("OFE_OFC_PUBLISH_TOKEN", token);
    assertThat(publish()).isEqualTo(2);
    assertThat(err.toString()).contains("OFC_TOKEN_IN_ENVIRONMENT").doesNotContain(token);
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void settingsComeFromTheEnvironmentAndTheConfigurationFile() throws IOException {
    env.put("OFE_OFC_BASE_URL", ofc.baseUrl());
    env.put("OFE_OFC_CA_FILE", StandInOfc.caPem().toString());
    Path config =
        Files.writeString(
            temp.resolve("ofe.yaml"), "ofc:\n  tokenFile: " + tokenFile + "\n  retryFor: PT5S\n");
    assertThat(
            run(
                "publish",
                "--report",
                report.toString(),
                "--evidence-dir",
                evidenceDir.toString(),
                "--config",
                config.toString()))
        .as(err.toString())
        .isZero();
  }
}
