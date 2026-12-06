package org.openfitnessframework.off.engine.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;

/** PROJ-17 AC-1 to AC-4: the publish settings. */
class PublishSettingsTest {

  @TempDir Path dir;

  private Path token() throws IOException {
    return TestReports.tokenFile(dir.resolve("token"), "token-" + UUID.randomUUID());
  }

  private static EffectiveConfig config(Map<ConfigKey, String> options) {
    return ConfigLoader.load(Map.of(), null, options).value();
  }

  private static Checked<Optional<PublishSettings>> settings(Map<ConfigKey, String> options) {
    return PublishSettings.from(config(options), PublishSettings.SERVE_RETRY_FOR);
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  @Test
  void withoutBaseUrlPublishingIsOff() {
    assertThat(settings(Map.of()).value()).isEmpty();
  }

  @Test
  void readsEverySettingWithDefaults() throws IOException {
    Path token = token();
    PublishSettings s =
        settings(
                Map.of(
                    ConfigKey.OFC_BASE_URL,
                    "https://ofc.example/api/",
                    ConfigKey.OFC_TOKEN_FILE,
                    token.toString()))
            .value()
            .orElseThrow();
    assertThat(s.baseUrl()).isEqualTo(URI.create("https://ofc.example/api/"));
    assertThat(s.retryFor()).isEqualTo(Duration.ofHours(24));
    assertThat(s.parallelism()).isEqualTo(2);
    assertThat(s.caCertificates()).isEmpty();
    assertThat(s.artifactBase()).isEqualTo("https://ofc.example/api/artifacts/sha256/");
    assertThat(s.readToken()).hasValueSatisfying(t -> assertThat(t).startsWith("token-"));
    assertThat(s.toString()).doesNotContain(s.readToken().orElseThrow());

    PublishSettings publish =
        PublishSettings.from(
                config(
                    Map.of(
                        ConfigKey.OFC_BASE_URL,
                        "https://ofc.example/",
                        ConfigKey.OFC_TOKEN_FILE,
                        token.toString())),
                PublishSettings.PUBLISH_RETRY_FOR)
            .value()
            .orElseThrow();
    assertThat(publish.retryFor()).isEqualTo(Duration.ofMinutes(2));
  }

  @Test
  void readsTheNestedYamlForm() throws IOException {
    Path token = token();
    Path yaml = dir.resolve("ofe.yaml");
    Files.writeString(
        yaml,
        "ofc:\n  baseUrl: https://ofc.example/\n  tokenFile: "
            + token
            + "\n  retryFor: PT5M\n  parallelism: 4\n");
    EffectiveConfig config = ConfigLoader.load(Map.of(), yaml.toString(), Map.of()).value();
    PublishSettings s =
        PublishSettings.from(config, PublishSettings.SERVE_RETRY_FOR).value().orElseThrow();
    assertThat(s.retryFor()).isEqualTo(Duration.ofMinutes(5));
    assertThat(s.parallelism()).isEqualTo(4);
  }

  @Test
  void refusesBaseUrlsThatAreNotHttpsEndingWithSlash() throws IOException {
    Path token = token();
    for (String bad :
        List.of(
            "http://ofc.example/",
            "https://ofc.example",
            "https://ofc.example/api",
            "https://user@ofc.example/",
            "https://ofc.example/?q=1",
            "https://ofc.example/#f",
            "ofc.example/",
            "https://exa mple/")) {
      Checked<Optional<PublishSettings>> s =
          settings(Map.of(ConfigKey.OFC_BASE_URL, bad, ConfigKey.OFC_TOKEN_FILE, token.toString()));
      assertThat(codes(s)).as(bad).containsExactly(OfeCode.INVALID_OFC_BASE_URL);
    }
  }

  @Test
  void theTokenFileMustExistBeNonEmptyAndPrivate() throws IOException {
    Map<ConfigKey, String> base = new EnumMap<>(ConfigKey.class);
    base.put(ConfigKey.OFC_BASE_URL, "https://ofc.example/");
    assertThat(codes(settings(base))).containsExactly(OfeCode.OFC_TOKEN_FILE_INVALID);

    base.put(ConfigKey.OFC_TOKEN_FILE, dir.resolve("missing").toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.OFC_TOKEN_FILE_INVALID);

    Path empty = TestReports.tokenFile(dir.resolve("empty"), "  ");
    base.put(ConfigKey.OFC_TOKEN_FILE, empty.toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.OFC_TOKEN_FILE_INVALID);

    Path open = token();
    if (Files.getFileStore(open).supportsFileAttributeView("posix")) {
      Files.setPosixFilePermissions(open, PosixFilePermissions.fromString("rw-r--r--"));
      base.put(ConfigKey.OFC_TOKEN_FILE, open.toString());
      assertThat(codes(settings(base))).containsExactly(OfeCode.KEY_FILE_PERMISSIONS);

      // a symbolic link to a private file is fine (secret mounts)
      Path target = TestReports.tokenFile(dir.resolve("target"), "t");
      Path link = Files.createSymbolicLink(dir.resolve("link"), target);
      base.put(ConfigKey.OFC_TOKEN_FILE, link.toString());
      assertThat(settings(base).isOk()).isTrue();
    }
  }

  @Test
  void readTokenIsEmptyWhenTheFileIsGoneLater() throws IOException {
    Path token = token();
    PublishSettings s =
        settings(
                Map.of(
                    ConfigKey.OFC_BASE_URL,
                    "https://ofc.example/",
                    ConfigKey.OFC_TOKEN_FILE,
                    token.toString()))
            .value()
            .orElseThrow();
    Files.delete(token);
    assertThat(s.readToken()).isEmpty();
    TestReports.tokenFile(token, "rotated");
    assertThat(s.readToken()).contains("rotated");
  }

  @Test
  void theCaFileMustHoldCertificatesOnly() throws IOException {
    Path token = token();
    Map<ConfigKey, String> base = new EnumMap<>(ConfigKey.class);
    base.put(ConfigKey.OFC_BASE_URL, "https://ofc.example/");
    base.put(ConfigKey.OFC_TOKEN_FILE, token.toString());

    base.put(ConfigKey.OFC_CA_FILE, StandInOfc.caPem().toString());
    assertThat(settings(base).value().orElseThrow().caCertificates()).hasSize(1);

    base.put(ConfigKey.OFC_CA_FILE, dir.resolve("missing.pem").toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.INVALID_CONFIG);

    Path garbage = Files.writeString(dir.resolve("garbage.pem"), "not a certificate");
    base.put(ConfigKey.OFC_CA_FILE, garbage.toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.INVALID_CONFIG);

    Path none = Files.writeString(dir.resolve("none.pem"), "");
    base.put(ConfigKey.OFC_CA_FILE, none.toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.INVALID_CONFIG);

    Path withKey = dir.resolve("key.pem");
    Files.writeString(
        withKey,
        Files.readString(StandInOfc.caPem())
            + "-----BEGIN PRIVATE"
            + " KEY-----\nAAAA\n-----END PRIVATE"
            + " KEY-----\n");
    base.put(ConfigKey.OFC_CA_FILE, withKey.toString());
    assertThat(codes(settings(base))).containsExactly(OfeCode.INVALID_CONFIG);
    assertThat(settings(base).problems().get(0).message()).contains("private key");
  }

  @Test
  void retryForAndParallelismAreChecked() throws IOException {
    Path token = token();
    Map<ConfigKey, String> base = new EnumMap<>(ConfigKey.class);
    base.put(ConfigKey.OFC_BASE_URL, "https://ofc.example/");
    base.put(ConfigKey.OFC_TOKEN_FILE, token.toString());
    base.put(ConfigKey.OFC_RETRY_FOR, "PT0S");
    base.put(ConfigKey.OFC_PARALLELISM, "0");
    assertThat(codes(settings(base)))
        .containsExactlyInAnyOrder(OfeCode.INVALID_DURATION, OfeCode.INVALID_CONFIG);
    base.put(ConfigKey.OFC_RETRY_FOR, "soon");
    base.put(ConfigKey.OFC_PARALLELISM, "many");
    assertThat(codes(settings(base)))
        .containsExactlyInAnyOrder(OfeCode.INVALID_DURATION, OfeCode.INVALID_CONFIG);
  }

  @Test
  void theTokenVariableIsRefused() {
    assertThat(PublishSettings.tokenVariableProblem(Map.of())).isNull();
    Problem p =
        java.util.Objects.requireNonNull(
            PublishSettings.tokenVariableProblem(Map.of("OFE_OFC_PUBLISH_TOKEN", "x")));
    assertThat(p.code()).isEqualTo(OfeCode.OFC_TOKEN_IN_ENVIRONMENT);
    assertThat(p.message()).contains("OFE_OFC_TOKEN_FILE").doesNotContain("\"x\"");
  }

  @Test
  void theRecordChecksItsComponents() {
    Path t = dir.resolve("t");
    assertThatThrownBy(() ->
            new PublishSettings(URI.create("http://x/"), t, List.of(), Duration.ofSeconds(1), 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new PublishSettings(URI.create("https://x/"), t, List.of(), Duration.ZERO, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new PublishSettings(URI.create("https://x/"), t, List.of(), Duration.ofSeconds(1), 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
