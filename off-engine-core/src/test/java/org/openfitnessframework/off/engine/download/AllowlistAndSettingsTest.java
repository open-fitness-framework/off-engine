package org.openfitnessframework.off.engine.download;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;

/**
 * The allowlist forms (AC-9) and the download settings with their defaults (AC-14, AC-16, AC-17).
 */
class AllowlistAndSettingsTest {

  @TempDir Path temp;

  private static InetAddress ip(String text) throws IOException {
    return InetAddress.getAllByName(text)[0];
  }

  @Test
  void hostEntriesMatchExactlyWithOrWithoutPort() {
    Allowlist list = Allowlist.of(List.of("Data.Internal", "api.internal:8443", " other.test. "));
    assertThat(list.entries()).containsExactly("Data.Internal", "api.internal:8443", "other.test.");
    assertThat(list.coversHost("data.internal", 443)).isTrue();
    assertThat(list.coversHost("data.internal", 9000)).isTrue();
    assertThat(list.coversHost("api.internal", 8443)).isTrue();
    assertThat(list.coversHost("api.internal", 443)).isFalse();
    assertThat(list.coversHost("other.test", 443)).isTrue();
    assertThat(list.coversHost("sub.data.internal", 443)).isFalse();
    assertThat(list.coversAnyAddressOn(443)).isFalse();
  }

  @Test
  void addressEntriesMatchRangesAndPorts() throws IOException {
    Allowlist list =
        Allowlist.of(
            List.of(
                "10.20.0.0/16",
                "192.168.1.5",
                "172.16.0.9:8443",
                "fd00::/8",
                "[fe80::1]:9000",
                "fd12::1",
                "[fd34::]/16",
                "100.64.0.0/11"));
    assertThat(list.coversAddress(ip("10.20.3.4"), 1)).isTrue();
    assertThat(list.coversAddress(ip("10.21.0.1"), 443)).isFalse();
    assertThat(list.coversAddress(ip("192.168.1.5"), 443)).isTrue();
    assertThat(list.coversAddress(ip("192.168.1.6"), 443)).isFalse();
    assertThat(list.coversAddress(ip("172.16.0.9"), 8443)).isTrue();
    assertThat(list.coversAddress(ip("172.16.0.9"), 443)).isFalse();
    assertThat(list.coversAddress(ip("fdab::1"), 443)).isTrue();
    assertThat(list.coversAddress(ip("fe80::1"), 9000)).isTrue();
    assertThat(list.coversAddress(ip("fe80::1"), 9001)).isFalse();
    assertThat(list.coversAddress(ip("100.95.0.1"), 443)).isTrue();
    assertThat(list.coversAddress(ip("100.96.0.1"), 443)).isFalse();
    assertThat(list.coversAddress(ip("fc00::1"), 443)).isFalse();
    assertThat(list.coversAnyAddressOn(1234)).isTrue();
    assertThat(Allowlist.of(List.of("10.0.0.1:8443")).coversAnyAddressOn(8443)).isTrue();
    assertThat(Allowlist.of(List.of("10.0.0.1:8443")).coversAnyAddressOn(443)).isFalse();
    assertThat(Allowlist.of(List.of("0.0.0.0/0")).coversAddress(ip("1.2.3.4"), 1)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "*.example.org",
        "host:0",
        "host:70000",
        "host:x",
        "10.0.0.0/33",
        "10.0.0.0/",
        "10.0.0.0/x",
        "fd00::/129",
        "example.org/8",
        "[fd00::1",
        "[fd00::1]x",
        "[fd00::1]:",
        "[10.0.0.1]",
        "a:b:c",
        "0x7f.1",
        "127.1",
        "bad host"
      })
  void refusesInvalidEntries(String entry) {
    assertThatThrownBy(() -> Allowlist.of(List.of(entry)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("invalid allowlist entry");
  }

  @Test
  void emptyByDefaultAndComparable() {
    assertThat(Allowlist.of(List.of())).isSameAs(Allowlist.empty());
    assertThat(Allowlist.of(List.of("a.test"))).isEqualTo(Allowlist.of(List.of("a.test")));
    assertThat(Allowlist.of(List.of("a.test")).hashCode())
        .isEqualTo(Allowlist.of(List.of("a.test")).hashCode());
    assertThat(Allowlist.of(List.of("a.test"))).isNotEqualTo(Allowlist.empty());
    assertThat(Allowlist.of(List.of("a.test")).toString()).contains("a.test");
    DownloadSettings defaults = DownloadSettings.defaults();
    assertThat(defaults.allowlist().entries()).isEmpty();
    assertThat(defaults.extraCertificates()).isEmpty();
    assertThat(defaults.maxFileBytes()).isEqualTo(10L * 1024 * 1024 * 1024);
    assertThat(defaults.maxOrderBytes()).isEqualTo(50L * 1024 * 1024 * 1024);
    assertThat(defaults.connectTimeout()).isEqualTo(Duration.ofSeconds(10));
    assertThat(defaults.idleTimeout()).isEqualTo(Duration.ofSeconds(60));
    assertThat(defaults.totalTimeout()).isEqualTo(Duration.ofHours(1));
    assertThat(defaults.parallelism()).isEqualTo(4);
    assertThat(defaults.resolver()).isSameAs(HostResolver.SYSTEM);
    HostResolver other = host -> List.of(InetAddress.getAllByName("8.8.8.8")[0]);
    assertThat(defaults.withResolver(other).resolver()).isSameAs(other);
  }

  private static Checked<DownloadSettings> fromOptions(Map<ConfigKey, String> options) {
    EffectiveConfig config = ConfigLoader.load(Map.of(), null, options).value();
    return DownloadSettings.from(config);
  }

  @Test
  void readsEverySettingFromTheConfiguration() throws IOException {
    Map<ConfigKey, String> options = new EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.DOWNLOAD_ALLOWLIST, "data.internal:8443, 10.0.0.0/8");
    options.put(ConfigKey.DOWNLOAD_CA_FILE, TestTls.get().caPem().toString());
    options.put(ConfigKey.DOWNLOAD_MAX_FILE_BYTES, "1000");
    options.put(ConfigKey.DOWNLOAD_MAX_ORDER_BYTES, "5000");
    options.put(ConfigKey.DOWNLOAD_CONNECT_TIMEOUT, "PT2S");
    options.put(ConfigKey.DOWNLOAD_IDLE_TIMEOUT, "PT3S");
    options.put(ConfigKey.DOWNLOAD_TOTAL_TIMEOUT, "PT4M");
    options.put(ConfigKey.DOWNLOAD_PARALLELISM, "2");
    DownloadSettings settings = fromOptions(options).value();
    assertThat(settings.allowlist().entries()).containsExactly("data.internal:8443", "10.0.0.0/8");
    assertThat(settings.extraCertificates()).containsExactly(TestTls.get().ca());
    assertThat(settings.maxFileBytes()).isEqualTo(1000);
    assertThat(settings.maxOrderBytes()).isEqualTo(5000);
    assertThat(settings.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
    assertThat(settings.idleTimeout()).isEqualTo(Duration.ofSeconds(3));
    assertThat(settings.totalTimeout()).isEqualTo(Duration.ofMinutes(4));
    assertThat(settings.parallelism()).isEqualTo(2);
    assertThat(fromOptions(Map.of()).value()).isEqualTo(DownloadSettings.defaults());
  }

  @Test
  void readsTheAllowlistAsAYamlListOrFromTheEnvironment() throws IOException {
    Path file =
        Files.writeString(
            temp.resolve("ofe.yaml"),
            "downloadAllowlist:\n  - data.internal\n  - 10.0.0.0/8\ndownloadCaFile: ca.pem\n");
    Files.copy(TestTls.get().caPem(), temp.resolve("ca.pem"));
    EffectiveConfig config = ConfigLoader.load(Map.of(), file.toString(), Map.of()).value();
    assertThat(java.util.Objects.requireNonNull(config.get(ConfigKey.DOWNLOAD_ALLOWLIST)).value())
        .isEqualTo("data.internal,10.0.0.0/8");
    assertThat(java.util.Objects.requireNonNull(config.get(ConfigKey.DOWNLOAD_CA_FILE)).value())
        .isEqualTo(temp.resolve("ca.pem").toString());
    assertThat(DownloadSettings.from(config).value().allowlist().entries()).hasSize(2);
    EffectiveConfig env =
        ConfigLoader.load(Map.of("OFE_DOWNLOAD_ALLOWLIST", "a.test,,b.test:8443"), null, Map.of())
            .value();
    assertThat(DownloadSettings.from(env).value().allowlist().entries())
        .containsExactly("a.test", "b.test:8443");
  }

  @Test
  void reportsEveryInvalidSetting() throws IOException {
    Map<ConfigKey, String> options = new EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.DOWNLOAD_ALLOWLIST, "*.bad");
    options.put(ConfigKey.DOWNLOAD_CA_FILE, temp.resolve("missing.pem").toString());
    options.put(ConfigKey.DOWNLOAD_MAX_FILE_BYTES, "0");
    options.put(ConfigKey.DOWNLOAD_MAX_ORDER_BYTES, "lots");
    options.put(ConfigKey.DOWNLOAD_CONNECT_TIMEOUT, "PT0S");
    options.put(ConfigKey.DOWNLOAD_IDLE_TIMEOUT, "10s");
    options.put(ConfigKey.DOWNLOAD_TOTAL_TIMEOUT, "-PT1H");
    options.put(ConfigKey.DOWNLOAD_PARALLELISM, "65");
    Checked<DownloadSettings> checked = fromOptions(options);
    assertThat(checked.isOk()).isFalse();
    assertThat(checked.problems())
        .hasSize(8)
        .extracting(Problem::code)
        .containsOnly(org.openfitnessframework.off.engine.OfeCode.INVALID_CONFIG);
    assertThat(checked.problems())
        .extracting(Problem::message)
        .anySatisfy(m -> assertThat(m).contains("invalid allowlist entry"))
        .anySatisfy(m -> assertThat(m).contains("cannot be read"))
        .anySatisfy(m -> assertThat(m).contains("downloadParallelism must be a whole number"));
    assertThat(
            fromOptions(Map.of(ConfigKey.DOWNLOAD_MAX_FILE_BYTES, "99999999999999999999")).isOk())
        .isFalse();
  }

  @Test
  void refusesCaFilesWithoutCertificates() throws IOException {
    Path empty = Files.writeString(temp.resolve("empty.pem"), "");
    Path junk =
        Files.writeString(
            temp.resolve("junk.pem"),
            "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n");
    Path big =
        Files.write(
            temp.resolve("big.pem"), new byte[(int) DownloadSettings.MAX_CA_FILE_BYTES + 1]);
    assertThat(fromOptions(Map.of(ConfigKey.DOWNLOAD_CA_FILE, empty.toString())).problems())
        .singleElement()
        .satisfies(p -> assertThat(p.message()).contains("no X.509 certificate"));
    assertThat(fromOptions(Map.of(ConfigKey.DOWNLOAD_CA_FILE, junk.toString())).problems())
        .singleElement()
        .satisfies(p -> assertThat(p.message()).contains("not a PEM file"));
    assertThat(fromOptions(Map.of(ConfigKey.DOWNLOAD_CA_FILE, big.toString())).problems())
        .singleElement()
        .satisfies(p -> assertThat(p.message()).contains("larger than"));
  }

  @Test
  void theRecordChecksItsValues() {
    DownloadSettings d = DownloadSettings.defaults();
    assertThatThrownBy(() ->
            new DownloadSettings(
                d.allowlist(),
                List.of(),
                0,
                1,
                d.connectTimeout(),
                d.idleTimeout(),
                d.totalTimeout(),
                1,
                d.resolver()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new DownloadSettings(
                d.allowlist(),
                List.of(),
                1,
                1,
                Duration.ZERO,
                d.idleTimeout(),
                d.totalTimeout(),
                1,
                d.resolver()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new DownloadSettings(
                d.allowlist(),
                List.of(),
                1,
                1,
                d.connectTimeout(),
                d.idleTimeout(),
                d.totalTimeout(),
                0,
                d.resolver()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
