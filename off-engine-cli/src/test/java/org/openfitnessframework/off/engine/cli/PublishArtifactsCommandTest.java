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
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.publish.StandInOfc;
import org.openfitnessframework.off.engine.publish.StandInOfc.Op;
import org.openfitnessframework.off.engine.publish.TestReports;
import org.openfitnessframework.off.engine.report.MethodDocument;
import picocli.CommandLine;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code ofe publish --artifacts} (PROJ-18 AC-10, AC-11, AC-14) against the stand-in OFC. */
@SuppressWarnings("NullAway") // members known to be present
class PublishArtifactsCommandTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CONFIG_ID = "https://example.org/ofe/check-configuration/1";

  @TempDir Path temp;

  private final Map<String, String> env = new HashMap<>();
  private ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private StringWriter err = new StringWriter();
  private StandInOfc ofc;
  private String token;
  private Path tokenFile;
  private Path configuration;

  @BeforeEach
  void setUp() throws IOException {
    ofc = new StandInOfc();
    token = "ofc-" + UUID.randomUUID();
    ofc.token(token, true);
    tokenFile = TestReports.tokenFile(temp.resolve("token"), token);
    configuration =
        Files.writeString(
            temp.resolve("check-configuration.json"),
            "{\"id\":\"" + CONFIG_ID + "\",\"checks\":{}}");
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
                "--artifacts",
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

  private static String sha(byte[] bytes) {
    return Digests.sha256(bytes).value();
  }

  @Test
  void publishesTheSetWithTheConfigurationThenARerunFindsItHeld() throws IOException {
    env.put("OFE_CHECK_CONFIGURATION_FILE", configuration.toString());
    assertThat(publish()).as(err.toString()).isZero();
    String config = sha(Files.readAllBytes(configuration));
    assertThat(out())
        .isEqualTo(
            "schema "
                + ManifestFormat.ID
                + " "
                + ManifestFormat.v1().ref().digest().value()
                + " stored\nmethod "
                + MethodDocument.ID
                + " "
                + MethodDocument.v1().ref().digest().value()
                + " stored\ndefinition "
                + OfeDefinitions.ATTRIBUTE_COMPLETENESS.id()
                + " "
                + OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest().value()
                + " stored\ndefinition "
                + OfeDefinitions.SCHEMA_CONFORMITY.id()
                + " "
                + OfeDefinitions.SCHEMA_CONFORMITY.digest().value()
                + " stored\nconfiguration "
                + CONFIG_ID
                + " "
                + config
                + " stored\n");
    assertThat(ofc.count(Op.PUBLISHER)).isEqualTo(1);
    assertThat(ofc.count(Op.DEFINITION)).isEqualTo(2);
    assertThat(ofc.count(Op.EVIDENCE)).isEqualTo(3);

    assertThat(publish("--json")).as(err.toString()).isZero();
    JsonNode doc = JSON.readTree(out());
    assertThat(doc.path("status").asString()).isEqualTo("published");
    assertThat(doc.path("artifacts")).hasSize(5);
    for (JsonNode item : doc.path("artifacts")) {
      assertThat(item.path("result").asString()).isEqualTo("held");
      assertThat(item.path("digest").path("algorithm").asString()).isEqualTo("sha-256");
    }
    assertThat(doc.path("artifacts").get(4).path("kind").asString()).isEqualTo("configuration");
    assertThat(ofc.count(Op.EVIDENCE)).isEqualTo(3);
  }

  @Test
  void withoutACheckConfigurationTheSetHasFourArtifacts() {
    assertThat(publish("--json")).as(err.toString()).isZero();
    JsonNode doc = JSON.readTree(out());
    assertThat(doc.path("artifacts")).hasSize(4);
  }

  @Test
  void aCollisionExitsOneAndSendsNothing() throws IOException {
    env.put("OFE_CHECK_CONFIGURATION_FILE", configuration.toString());
    ofc.hold(
        token,
        "configuration",
        CONFIG_ID,
        "{\"id\":\"x\",\"checks\":{\"old\":{}}}".getBytes(StandardCharsets.UTF_8),
        "application/json");
    assertThat(publish("--json")).isEqualTo(1);
    JsonNode doc = JSON.readTree(out());
    assertThat(doc.path("status").asString()).isEqualTo("failed");
    assertThat(doc.path("code").asString()).isEqualTo("ARTIFACT_ID_COLLISION");
    assertThat(doc.path("collisions").get(0).asString()).isEqualTo(CONFIG_ID);
    assertThat(doc.path("artifacts").get(4).path("result").asString()).isEqualTo("collision");
    assertThat(doc.path("artifacts").get(0).path("result").asString()).isEqualTo("not sent");
    assertThat(err.toString()).contains("needs a new id").contains(CONFIG_ID);
    assertThat(ofc.count(Op.EVIDENCE) + ofc.count(Op.DEFINITION)).isZero();
  }

  @Test
  void aTokenWithoutThePublisherRoleExitsOneBeforeAnyLookup() throws IOException {
    String other = "ofc-" + UUID.randomUUID();
    ofc.token(other, false);
    Files.writeString(tokenFile, other);
    assertThat(publish()).isEqualTo(1);
    assertThat(err.toString()).contains("OFC_NOT_PUBLISHER");
    assertThat(out()).contains(" not sent\n");
    assertThat(ofc.count(Op.LOOKUP)).isZero();
  }

  @Test
  void bothOrNeitherOfArtifactsAndReportExitTwo() throws IOException {
    Path report = Files.writeString(temp.resolve("r.jws"), "a.b.c");
    assertThat(publish("--report", report.toString())).isEqualTo(2);
    assertThat(
            run(
                "publish",
                "--ofc",
                ofc.baseUrl(),
                "--token-file",
                tokenFile.toString(),
                "--ofc-ca-file",
                StandInOfc.caPem().toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("--artifacts");
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void anInvalidCheckConfigurationExitsTwo() throws IOException {
    Files.writeString(configuration, "{\"checks\":{}}");
    env.put("OFE_CHECK_CONFIGURATION_FILE", configuration.toString());
    assertThat(publish()).isEqualTo(2);
    assertThat(ofc.requests()).isEmpty();
  }

  @Test
  void anOfcStillUnavailableExitsFour() {
    for (int i = 0; i < 20; i++) {
      ofc.script(Op.EVIDENCE, 503, "TOO_MANY_UPLOADS", 1);
    }
    assertThat(publish("--retry-for", "PT1S")).isEqualTo(4);
    assertThat(err.toString()).contains("TOO_MANY_UPLOADS").contains("still unavailable");
  }
}
