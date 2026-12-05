package org.openfitnessframework.off.engine.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.registry.CheckRegistry;

/** Method artifact (AC-11), check configuration (AC-13), artifact directories and the setup. */
@SuppressWarnings("NullAway") // paths known to have a parent
class ReportSetupTest {

  @TempDir Path temp;

  private CheckRegistry registry;

  @BeforeEach
  void setUp() {
    registry =
        CheckRegistry.load(
                List.of(AssessFixture.schemaCheck(), AssessFixture.completenessCheck()), null)
            .value();
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  // ------------------------------------------------------------------------------ AC-11

  @Test
  void methodDocumentIsPinnedAndNamesTheManifestFormat() {
    MethodDocument method = MethodDocument.v1();
    assertThat(method.ref().id()).isEqualTo(MethodDocument.ID);
    assertThat(method.ref().digest()).isEqualTo(Digests.sha256(method.bytes()));
    // v1 bytes never change
    assertThat(method.ref().digest().value())
        .isEqualTo("01002571028c3785ee89e1989a2cb69496150e1d27643712f4ccd73fdac6422b");
    JsonObject json = (JsonObject) OffJson.parse(method.bytes()).value();
    assertThat(ArtifactRef.read(json.get("manifestFormat").orElseThrow()).value())
        .isEqualTo(ManifestFormat.v1().ref());
    String text = new String(method.bytes(), StandardCharsets.UTF_8);
    assertThat(text)
        .contains("Before any check runs, a given asset binding is verified against the data")
        .contains("CHECK_FAILED")
        .contains("CHECK_TIMEOUT")
        .contains("CHECK_OUTPUT_INVALID")
        .contains("NO_CHECK");
    assertThat(json.members()).containsKeys("execution", "snapshot", "failureSemantics");
  }

  // ------------------------------------------------------------------------------ AC-13

  private Checked<CheckConfiguration> configuration(String text) throws IOException {
    Path file = Files.writeString(temp.resolve("checks.json"), text);
    return CheckConfiguration.load(file, "test", registry);
  }

  @Test
  void checkConfigurationIsPinnedById() throws IOException {
    String text =
        "{\"id\":\"urn:example:config:1\",\"checks\":{\""
            + AssessFixture.SCHEMA_CHECK
            + "\":{\"a\":1}}}";
    CheckConfiguration config = configuration(text).value();
    assertThat(config.ref())
        .isEqualTo(
            new ArtifactRef(
                "urn:example:config:1", Digests.sha256(text.getBytes(StandardCharsets.UTF_8))));
    assertThat(config.entry(AssessFixture.SCHEMA_CHECK)).isNotNull();
    assertThat(config.entry(AssessFixture.COMPLETENESS_CHECK)).isNull();
    assertThat(config.toString()).contains("urn:example:config:1").doesNotContain("\"a\"");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"checks\":{}}",
        "{\"id\":\"relative\",\"checks\":{}}",
        "{\"id\":1,\"checks\":{}}",
        "{\"id\":\"urn:x\"}",
        "{\"id\":\"urn:x\",\"checks\":[]}",
        "{\"id\":\"urn:x\",\"checks\":{\"https://example.org/checks/schema-conformity\":1}}",
        "{\"id\":\"urn:x\",\"checks\":{},\"other\":{}}",
        "[]",
        "{",
      })
  void invalidCheckConfigurationFailsStartup(String text) throws IOException {
    Checked<CheckConfiguration> checked = configuration(text);
    assertThat(codes(checked)).isNotEmpty().containsOnly(OfeCode.INVALID_CONFIG);
  }

  @Test
  void unknownCheckIdFailsStartup() throws IOException {
    Checked<CheckConfiguration> checked =
        configuration("{\"id\":\"urn:x\",\"checks\":{\"https://example.org/checks/nope\":{}}}");
    assertThat(codes(checked)).containsExactly(OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION);
    assertThat(checked.problems().get(0).message()).contains("https://example.org/checks/nope");
  }

  @Test
  void missingOrUnreadableFileFailsStartup() throws IOException {
    assertThat(codes(CheckConfiguration.load(temp.resolve("nope"), "test", registry)))
        .containsExactly(OfeCode.INVALID_CONFIG);
    Path dir = Files.createDirectories(temp.resolve("dir"));
    assertThat(codes(CheckConfiguration.load(dir, "test", registry)))
        .containsExactly(OfeCode.INVALID_CONFIG);
  }

  @Test
  void fromConfigurationIsEmptyWithoutTheSetting() throws IOException {
    EffectiveConfig none = ConfigLoader.load(Map.of(), null, Map.of()).value();
    assertThat(CheckConfiguration.from(none, registry).value()).isEqualTo(Optional.empty());
    Path file = Files.writeString(temp.resolve("c.json"), "{\"id\":\"urn:x\",\"checks\":{}}");
    EffectiveConfig set =
        ConfigLoader.load(Map.of("OFE_CHECK_CONFIGURATION_FILE", file.toString()), null, Map.of())
            .value();
    assertThat(CheckConfiguration.from(set, registry).value()).isPresent();
  }

  // ------------------------------------------------------------------------------ directories

  @Test
  void artifactDirectoriesNeedOneOfTheTwoLayouts() throws IOException {
    Path index = Files.createDirectories(temp.resolve("index"));
    Files.writeString(index.resolve("artifacts.json"), "{\"artifacts\":[]}");
    Path addressed = Files.createDirectories(temp.resolve("cas/sha-256")).getParent();
    Path both = Files.createDirectories(temp.resolve("both/sha-256")).getParent();
    Files.writeString(both.resolve("artifacts.json"), "{\"artifacts\":[]}");
    Checked<ArtifactDirectories> ok =
        ArtifactDirectories.open(List.of(index, addressed, both), "test");
    assertThat(ok.value().directories()).containsExactly(index, addressed, both);
    assertThat(ok.value().resolvers()).hasSize(4);

    Path neither = Files.createDirectories(temp.resolve("neither"));
    Path badIndex = Files.createDirectories(temp.resolve("bad"));
    Files.writeString(badIndex.resolve("artifacts.json"), "{\"x\":1}");
    Checked<ArtifactDirectories> failed =
        ArtifactDirectories.open(List.of(temp.resolve("missing"), neither, badIndex), "test");
    assertThat(codes(failed))
        .containsExactly(OfeCode.INVALID_CONFIG, OfeCode.INVALID_CONFIG, OfeCode.INVALID_CONFIG);
    assertThat(ArtifactDirectories.none().resolvers()).isEmpty();
  }

  @Test
  void unreadableIndexFailsStartup() throws IOException {
    Path dir = Files.createDirectories(temp.resolve("locked"));
    Path index = Files.writeString(dir.resolve("artifacts.json"), "{\"artifacts\":[]}");
    Files.setPosixFilePermissions(index, PosixFilePermissions.fromString("---------"));
    try {
      if (Files.isReadable(index)) {
        return; // running as root: nothing to test
      }
      assertThat(codes(ArtifactDirectories.open(List.of(dir), "test")))
          .containsExactly(OfeCode.INVALID_CONFIG);
    } finally {
      Files.setPosixFilePermissions(index, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void artifactDirectoriesFromTheConfiguration() throws IOException {
    Path a = Files.createDirectories(temp.resolve("a/sha-256")).getParent();
    Path b = Files.createDirectories(temp.resolve("b/sha-256")).getParent();
    EffectiveConfig config =
        ConfigLoader.load(
                Map.of(
                    "OFE_ARTIFACT_DIRS",
                    a + ConfigKey.PATH_LIST_SEPARATOR + ConfigKey.PATH_LIST_SEPARATOR + b),
                null,
                Map.of())
            .value();
    assertThat(ArtifactDirectories.from(config).value().directories()).containsExactly(a, b);
    EffectiveConfig none = ConfigLoader.load(Map.of(), null, Map.of()).value();
    assertThat(ArtifactDirectories.from(none).value()).isSameAs(ArtifactDirectories.none());
  }

  // ------------------------------------------------------------------------------ setup

  @Test
  void setupReportsEveryProblem() throws IOException {
    AssessFixture fixture = new AssessFixture(Files.createDirectories(temp.resolve("f")));
    Checked<AssessmentSetup> noKey =
        AssessmentSetup.load(
            ConfigLoader.load(Map.of(), null, Map.of(ConfigKey.ISSUER, AssessFixture.ISSUER))
                .value(),
            registry,
            org.openfitnessframework.off.engine.keys.KeyStore.create(),
            AssessFixture.CLOCK,
            fixture.ids(),
            temp);
    assertThat(codes(noKey)).containsExactly(OfeCode.INVALID_KEY);

    Checked<AssessmentSetup> noIssuer =
        AssessmentSetup.load(
            ConfigLoader.load(
                    Map.of(),
                    null,
                    Map.of(
                        ConfigKey.CHECK_TIMEOUT,
                        "0",
                        ConfigKey.ARTIFACT_DIRECTORIES,
                        temp.resolve("missing").toString()))
                .value(),
            registry,
            org.openfitnessframework.off.engine.keys.KeyStore.create(),
            AssessFixture.CLOCK,
            fixture.ids(),
            temp);
    assertThat(codes(noIssuer))
        .containsExactly(OfeCode.ISSUER_MISSING, OfeCode.INVALID_CONFIG, OfeCode.INVALID_CONFIG);

    Checked<AssessmentSetup> unknownCheck =
        fixture.trySetup(
            List.of(),
            Map.of(
                ConfigKey.CHECK_CONFIGURATION,
                Files.writeString(
                        temp.resolve("c.json"),
                        "{\"id\":\"urn:x\",\"checks\":{\"https://example.org/checks/x\":{}}}")
                    .toString()));
    assertThat(codes(unknownCheck)).containsExactly(OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION);
  }
}
