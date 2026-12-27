package org.openfitnessframework.off.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

class ConfigLoaderTest {

  @TempDir Path dir;

  private Path yaml(String content) throws IOException {
    Path file = dir.resolve("ofe.yaml");
    Files.writeString(file, content);
    return file;
  }

  private static Setting setting(EffectiveConfig config, ConfigKey key) {
    return java.util.Objects.requireNonNull(config.get(key));
  }

  @Test
  void laterSourcesWinFileThenEnvironmentThenOptions() throws IOException {
    Path file =
        yaml(
            """
            issuer: https://file.example
            operator: https://operator-file.example
            validFor: P1D
            """);
    Checked<EffectiveConfig> loaded =
        ConfigLoader.load(
            Map.of(
                "OFE_CONFIG", file.toString(),
                "OFE_ISSUER", "https://env.example",
                "OFE_VALID_FOR", "P2D"),
            null,
            Map.of(ConfigKey.VALID_FOR, "P3D"));

    EffectiveConfig config = loaded.value();
    assertThat(config.configFile()).isEqualTo(file);
    assertThat(config.get(ConfigKey.ISSUER))
        .isEqualTo(new Setting(ConfigKey.ISSUER, "https://env.example", "environment OFE_ISSUER"));
    assertThat(setting(config, ConfigKey.OPERATOR).source())
        .isEqualTo("file " + file + ": operator");
    assertThat(config.get(ConfigKey.VALID_FOR))
        .isEqualTo(new Setting(ConfigKey.VALID_FOR, "P3D", "option --valid-for"));
    assertThat(config.get(ConfigKey.SIGNING_KEY)).isNull();
  }

  @Test
  void configOptionWinsOverEnvironment() throws IOException {
    Path file = yaml("issuer: https://option-file.example\n");
    EffectiveConfig config =
        ConfigLoader.load(
                Map.of("OFE_CONFIG", dir.resolve("other.yaml").toString()),
                file.toString(),
                Map.of())
            .value();
    assertThat(setting(config, ConfigKey.ISSUER).value()).isEqualTo("https://option-file.example");
  }

  @Test
  void relativeKeyPathsInTheFileAreResolvedAgainstItsFolder() throws IOException {
    Path file = yaml("signingKey: keys/current.jwk\nkeyHistory: /abs/history.json\n");
    EffectiveConfig config = ConfigLoader.load(Map.of(), file.toString(), Map.of()).value();
    assertThat(setting(config, ConfigKey.SIGNING_KEY).value())
        .isEqualTo(dir.toAbsolutePath().resolve("keys/current.jwk").toString());
    assertThat(setting(config, ConfigKey.KEY_HISTORY).value()).isEqualTo("/abs/history.json");
  }

  @Test
  void theGatewayCaFileFollowsThePrecedenceAndPathRules() throws IOException {
    // PROJ-28 AC-1
    String file = yaml("gatewayCaFile: tls/gateway-ca.pem\n").toString();
    Map<String, String> env = Map.of("OFE_GATEWAY_CA_FILE", "/env/ca.pem");
    Map<ConfigKey, String> option = Map.of(ConfigKey.GATEWAY_CA_FILE, "/option/ca.pem");
    assertThat(
            setting(ConfigLoader.load(Map.of(), file, Map.of()).value(), ConfigKey.GATEWAY_CA_FILE)
                .value())
        .isEqualTo(dir.toAbsolutePath().resolve("tls/gateway-ca.pem").toString());
    assertThat(
            setting(ConfigLoader.load(env, file, Map.of()).value(), ConfigKey.GATEWAY_CA_FILE)
                .value())
        .isEqualTo("/env/ca.pem");
    assertThat(
            setting(ConfigLoader.load(env, file, option).value(), ConfigKey.GATEWAY_CA_FILE)
                .value())
        .isEqualTo("/option/ca.pem");
  }

  @Test
  void theHealthTokenFileIsReadNestedDottedOrFromTheEnvironment() throws IOException {
    Path nested = yaml("health:\n  tokenFile: secrets/health-token\n");
    assertThat(
            setting(
                    ConfigLoader.load(Map.of(), nested.toString(), Map.of()).value(),
                    ConfigKey.HEALTH_TOKEN_FILE)
                .value())
        .isEqualTo(dir.toAbsolutePath().resolve("secrets/health-token").toString());

    Path dotted = yaml("health.tokenFile: /run/secrets/health-token\n");
    Setting setting =
        setting(
            ConfigLoader.load(Map.of(), dotted.toString(), Map.of()).value(),
            ConfigKey.HEALTH_TOKEN_FILE);
    assertThat(setting.value()).isEqualTo("/run/secrets/health-token");
    assertThat(setting.source()).endsWith(": health.tokenFile");

    EffectiveConfig env =
        ConfigLoader.load(Map.of("HEALTH_TOKEN_FILE", "/run/secrets/t"), null, Map.of()).value();
    assertThat(setting(env, ConfigKey.HEALTH_TOKEN_FILE).value()).isEqualTo("/run/secrets/t");
  }

  @Test
  void anUnknownNestedSettingIsRefused() throws IOException {
    Path file = yaml("health:\n  token: abc\n");
    Checked<EffectiveConfig> loaded = ConfigLoader.load(Map.of(), file.toString(), Map.of());
    assertThat(loaded.isOk()).isFalse();
    assertThat(loaded.problems().get(0).message()).contains("unknown setting \"health.token\"");
  }

  @Test
  void blankValuesCountAsNotSet() throws IOException {
    Path file = yaml("issuer: '  '\n");
    EffectiveConfig config =
        ConfigLoader.load(
                Map.of("OFE_OPERATOR", " ", "OFE_CONFIG", ""),
                file.toString(),
                Map.of(ConfigKey.VALID_FOR, ""))
            .value();
    assertThat(config.settings()).isEmpty();
  }

  @Test
  void emptyFileHasNoSettings() throws IOException {
    Path file = yaml("");
    assertThat(ConfigLoader.load(Map.of(), file.toString(), Map.of()).value().settings()).isEmpty();
  }

  @Test
  void noFileAtAll() {
    EffectiveConfig config = ConfigLoader.load(Map.of(), null, Map.of()).value();
    assertThat(config.configFile()).isNull();
    assertThat(config.settings()).isEmpty();
  }

  @Test
  void unknownNamesAndNonTextValuesAreAllReported() throws IOException {
    Path file = yaml("issuer: [a]\nsigningkey: x\nvalidFor: 3.5\n");
    Checked<EffectiveConfig> loaded = ConfigLoader.load(Map.of(), file.toString(), Map.of());
    assertThat(loaded.isOk()).isFalse();
    assertThat(loaded.problems())
        .extracting(Problem::code)
        .containsOnly(OfeCode.INVALID_CONFIG)
        .hasSize(3);
    assertThat(loaded.problems())
        .extracting(Problem::message)
        .anySatisfy(m -> assertThat(m).contains("unknown setting \"signingkey\""));
  }

  @Test
  void malformedYamlDoesNotQuoteTheFile() throws IOException {
    Path file = yaml("issuer: \"secret-looking-value\n  : : [\n");
    Checked<EffectiveConfig> loaded = ConfigLoader.load(Map.of(), file.toString(), Map.of());
    assertThat(loaded.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.INVALID_CONFIG);
          assertThat(p.message()).doesNotContain("secret-looking-value");
        });
  }

  @Test
  void duplicateNamesAreRefused() throws IOException {
    Path file = yaml("issuer: https://a.example\nissuer: https://b.example\n");
    assertThat(ConfigLoader.load(Map.of(), file.toString(), Map.of()).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_CONFIG);
  }

  @Test
  void fileMustBeAMapping() throws IOException {
    Path file = yaml("- a\n- b\n");
    assertThat(ConfigLoader.load(Map.of(), file.toString(), Map.of()).problems())
        .extracting(Problem::message)
        .containsExactly("the configuration file must be a YAML mapping");
  }

  @Test
  void missingFileIsReportedWithItsSource() {
    Checked<EffectiveConfig> loaded =
        ConfigLoader.load(
            Map.of("OFE_CONFIG", dir.resolve("missing.yaml").toString()), null, Map.of());
    assertThat(loaded.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.INVALID_CONFIG);
          assertThat(p.source()).isEqualTo("environment OFE_CONFIG");
        });
  }

  @Test
  void unreadableFileIsReported() {
    assertThat(ConfigLoader.load(Map.of(), dir.toString(), Map.of()).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_CONFIG);
  }

  @Test
  void tooLargeFileIsRefused() throws IOException {
    Path file = dir.resolve("big.yaml");
    Files.write(file, new byte[(int) ConfigLoader.MAX_FILE_SIZE + 1]);
    assertThat(ConfigLoader.load(Map.of(), file.toString(), Map.of()).problems())
        .extracting(Problem::message)
        .singleElement()
        .asString()
        .contains("larger than");
  }

  @Test
  void configKeyNames() {
    assertThat(ConfigKey.SIGNING_KEY.environmentName()).isEqualTo("OFE_SIGNING_KEY_FILE");
    assertThat(ConfigKey.KEY_HISTORY.environmentName()).isEqualTo("OFE_KEY_HISTORY_FILE");
    assertThat(ConfigKey.REPORT_ID_BASE.optionName()).isEqualTo("--report-id-base");
    assertThat(ConfigKey.ISSUER.isPath()).isFalse();
  }

  @Test
  void artifactDirectoriesAreAListInTheFileAndSeparatedElsewhere() throws IOException {
    Path file = yaml("artifactDirectories:\n  - profiles\n  - /abs/cas\n  - ''\n");
    EffectiveConfig config =
        ConfigLoader.load(java.util.Map.of(), file.toString(), java.util.Map.of()).value();
    Setting setting = setting(config, ConfigKey.ARTIFACT_DIRECTORIES);
    assertThat(ConfigLoader.split(setting.value()))
        .containsExactly(dir.resolve("profiles").toString(), "/abs/cas");
    assertThat(setting.source()).contains("artifactDirectories");

    Path single = yaml("artifactDirectories: profiles\ncheckConfiguration: checks.json\n");
    EffectiveConfig one =
        ConfigLoader.load(java.util.Map.of(), single.toString(), java.util.Map.of()).value();
    assertThat(setting(one, ConfigKey.ARTIFACT_DIRECTORIES).value())
        .isEqualTo(dir.resolve("profiles").toString());
    assertThat(setting(one, ConfigKey.CHECK_CONFIGURATION).value())
        .isEqualTo(dir.resolve("checks.json").toString());

    Path empty = yaml("artifactDirectories: []\n");
    assertThat(
            ConfigLoader.load(java.util.Map.of(), empty.toString(), java.util.Map.of())
                .value()
                .get(ConfigKey.ARTIFACT_DIRECTORIES))
        .isNull();
  }

  @Test
  void listsOfOtherValuesAreRefused() throws IOException {
    for (String content :
        java.util.List.of(
            "artifactDirectories:\n  - [a]\n",
            "artifactDirectories:\n  a: b\n",
            "issuer:\n  - https://a.example\n")) {
      Path file = yaml(content);
      assertThat(
              ConfigLoader.load(java.util.Map.of(), file.toString(), java.util.Map.of()).problems())
          .as(content)
          .singleElement()
          .satisfies(p -> assertThat(p.code()).isEqualTo(OfeCode.INVALID_CONFIG));
    }
  }

  @Test
  void booleansAndWholeNumbersAreReadAsTextAndNestedMappingsAsDottedNames() throws IOException {
    Path file = yaml("metrics:\n  enabled: true\n  port: 9500\nlog:\n  level: DEBUG\n");
    EffectiveConfig config =
        ConfigLoader.load(java.util.Map.of(), file.toString(), java.util.Map.of()).value();
    assertThat(setting(config, ConfigKey.METRICS_ENABLED).value()).isEqualTo("true");
    assertThat(setting(config, ConfigKey.METRICS_PORT).value()).isEqualTo("9500");
    assertThat(setting(config, ConfigKey.LOG_LEVEL).value()).isEqualTo("DEBUG");
    Path fraction = yaml("metrics:\n  port: 1.5\n");
    assertThat(
            ConfigLoader.load(java.util.Map.of(), fraction.toString(), java.util.Map.of())
                .problems())
        .singleElement()
        .satisfies(p -> assertThat(p.code()).isEqualTo(OfeCode.INVALID_CONFIG));
  }

  @Test
  void newKeyNames() {
    assertThat(ConfigKey.ARTIFACT_DIRECTORIES.environmentName()).isEqualTo("OFE_ARTIFACT_DIRS");
    assertThat(ConfigKey.ARTIFACT_DIRECTORIES.optionName()).isEqualTo("--artifact-dir");
    assertThat(ConfigKey.ARTIFACT_DIRECTORIES.isList()).isTrue();
    assertThat(ConfigKey.CHECK_CONFIGURATION.environmentName())
        .isEqualTo("OFE_CHECK_CONFIGURATION_FILE");
    assertThat(ConfigKey.CHECK_CONFIGURATION.optionName()).isEqualTo("--check-configuration");
    assertThat(ConfigKey.CHECK_CONFIGURATION.isList()).isFalse();
    assertThat(ConfigKey.CHECK_CONFIGURATION.isPath()).isTrue();
  }

  private static final String E1 = "sha-256:" + "a".repeat(64);
  private static final String E2 = "sha-256:" + "b".repeat(64);

  private static java.util.List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  @Test
  void thePluginAllowlistIsAListSettingInEverySource() throws IOException {
    // PROJ-21 AC-1
    Path list = yaml("pluginAllowlist:\n  - " + E1 + "\n  - " + E2 + "\n");
    assertThat(
            setting(
                    ConfigLoader.load(Map.of(), list.toString(), Map.of()).value(),
                    ConfigKey.PLUGIN_ALLOWLIST)
                .value())
        .isEqualTo(E1 + "," + E2);
    Path one = yaml("pluginAllowlist: \"" + E1 + ", " + E2 + "\"\n");
    assertThat(
            setting(
                    ConfigLoader.load(Map.of(), one.toString(), Map.of()).value(),
                    ConfigKey.PLUGIN_ALLOWLIST)
                .value())
        .isEqualTo(E1 + "," + E2);
    assertThat(
            setting(
                    ConfigLoader.load(
                            Map.of("OFE_PLUGIN_ALLOWLIST", E1 + ",," + E2), null, Map.of())
                        .value(),
                    ConfigKey.PLUGIN_ALLOWLIST)
                .source())
        .isEqualTo("environment OFE_PLUGIN_ALLOWLIST");
    assertThat(
            setting(
                    ConfigLoader.load(Map.of(), null, Map.of(ConfigKey.PLUGIN_ALLOWLIST, E1))
                        .value(),
                    ConfigKey.PLUGIN_ALLOWLIST)
                .source())
        .isEqualTo("option --plugin-allow");
  }

  @Test
  void theSourcesOfThePluginAllowlistAreNotMerged() throws IOException {
    // PROJ-21 EC-6: the usual precedence; lists from different sources are not merged
    Path file = yaml("pluginAllowlist: [" + E1 + "]\n");
    EffectiveConfig config =
        ConfigLoader.load(Map.of("OFE_PLUGIN_ALLOWLIST", E2), file.toString(), Map.of()).value();
    assertThat(setting(config, ConfigKey.PLUGIN_ALLOWLIST).value()).isEqualTo(E2);
  }

  @Test
  void everyEmptyFormOfThePluginAllowlistIsInvalid() throws IOException {
    // PROJ-21 AC-2: never read as "no allowlist"
    for (String content :
        java.util.List.of(
            "pluginAllowlist:\n",
            "pluginAllowlist: ''\n",
            "pluginAllowlist: '   '\n",
            "pluginAllowlist: []\n",
            "pluginAllowlist: ' , '\n",
            "pluginAllowlist: ['', ' ']\n")) {
      Path file = yaml(content);
      assertThat(codes(ConfigLoader.load(Map.of(), file.toString(), Map.of())))
          .as(content)
          .containsExactly(OfeCode.INVALID_CONFIG);
    }
    for (String value : java.util.List.of("", "  ", ",", " , ,")) {
      Checked<EffectiveConfig> loaded =
          ConfigLoader.load(Map.of("OFE_PLUGIN_ALLOWLIST", value), null, Map.of());
      assertThat(codes(loaded)).as("[" + value + "]").containsExactly(OfeCode.INVALID_CONFIG);
      assertThat(loaded.problems().get(0).source()).isEqualTo("environment OFE_PLUGIN_ALLOWLIST");
    }
    for (String value : java.util.List.of("", " ", E1 + ",", "," + E1, E1 + ", ," + E2)) {
      Checked<EffectiveConfig> loaded =
          ConfigLoader.load(Map.of(), null, Map.of(ConfigKey.PLUGIN_ALLOWLIST, value));
      assertThat(codes(loaded)).as("[" + value + "]").containsExactly(OfeCode.INVALID_CONFIG);
      assertThat(loaded.problems().get(0).source()).isEqualTo("option --plugin-allow");
    }
    // other list settings still treat an empty value as not set
    assertThat(
            ConfigLoader.load(Map.of("OFE_CHECKS_DISABLE", ""), null, Map.of())
                .value()
                .get(ConfigKey.CHECKS_DISABLE))
        .isNull();
  }
}
