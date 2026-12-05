package org.openfitnessframework.off.engine.evidence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

class EvidenceSettingsTest {

  private static EffectiveConfig config(Map<ConfigKey, String> options) {
    Map<ConfigKey, String> copy = new EnumMap<>(ConfigKey.class);
    copy.putAll(options);
    return ConfigLoader.load(Map.of(), null, copy).value();
  }

  @Test
  void defaultsAreOffWithTheSpecifiedLimits() {
    Checked<EvidenceSettings> settings = EvidenceSettings.from(config(Map.of()));
    assertThat(settings.value().isOn()).isFalse();
    assertThat(settings.value().baseUrl()).isNull();
    assertThat(settings.value().limits())
        .isEqualTo(new SizeLimits(1_048_576, 65_536, 16_777_216, 268_435_456))
        .isEqualTo(SizeLimits.defaults());
    assertThat(EvidenceSettings.off()).isEqualTo(settings.value());
  }

  @Test
  void configuredValuesAreRead() {
    Checked<EvidenceSettings> settings =
        EvidenceSettings.from(
            config(
                Map.of(
                    ConfigKey.EVIDENCE_BASE_URL, "https://e.example.org/x/",
                    ConfigKey.MAX_REPORT_BYTES, "10",
                    ConfigKey.MAX_DETAILS_BYTES, " 20 ",
                    ConfigKey.MAX_EVIDENCE_FILE_BYTES, "30",
                    ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT, "40")));
    assertThat(settings.value().isOn()).isTrue();
    assertThat(settings.value().baseUrl()).isEqualTo("https://e.example.org/x/");
    assertThat(settings.value().limits()).isEqualTo(new SizeLimits(10, 20, 30, 40));
  }

  @Test
  void invalidLimitsAreAllReported() {
    Checked<EvidenceSettings> settings =
        EvidenceSettings.from(
            config(
                Map.of(
                    ConfigKey.EVIDENCE_BASE_URL, "http://e.example.org/",
                    ConfigKey.MAX_REPORT_BYTES, "0",
                    ConfigKey.MAX_DETAILS_BYTES, "abc",
                    ConfigKey.MAX_EVIDENCE_FILE_BYTES, "-1",
                    ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT, "99999999999999999999")));
    assertThat(settings.problems())
        .extracting(Problem::code)
        .containsExactly(
            OfeCode.INVALID_EVIDENCE_BASE_URL,
            OfeCode.INVALID_CONFIG,
            OfeCode.INVALID_CONFIG,
            OfeCode.INVALID_CONFIG,
            OfeCode.INVALID_CONFIG);
    assertThat(settings.problems().get(1).message()).contains("maxReportBytes");
    assertThat(SizeLimits.from(config(Map.of(ConfigKey.MAX_REPORT_BYTES, "3000000000"))).problems())
        .hasSize(1);
  }

  @Test
  void baseUrlRules() {
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org/")).isNull();
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org:8443/a/b/")).isNull();
    assertThat(EvidenceSettings.checkBaseUrl("http://e.example.org/")).contains("HTTPS");
    assertThat(EvidenceSettings.checkBaseUrl("https:///")).isNotNull();
    assertThat(EvidenceSettings.checkBaseUrl("https://u:p@e.example.org/")).isNotNull();
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org/?")).isNotNull();
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org/#")).isNotNull();
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org/a")).contains("end with /");
    assertThat(EvidenceSettings.checkBaseUrl("https://e.example.org/a b/")).isNotNull();
    assertThatThrownBy(() -> new EvidenceSettings("http://x/", SizeLimits.defaults()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void effectiveSettingsShowDefaultsAndSources() {
    List<Setting> settings =
        SizeLimits.effectiveSettings(config(Map.of(ConfigKey.MAX_DETAILS_BYTES, "100")));
    assertThat(settings)
        .extracting(Setting::key)
        .containsExactly(
            ConfigKey.MAX_REPORT_BYTES,
            ConfigKey.MAX_DETAILS_BYTES,
            ConfigKey.MAX_EVIDENCE_FILE_BYTES,
            ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT);
    assertThat(settings.get(0).value()).isEqualTo("1048576");
    assertThat(settings.get(0).source()).isEqualTo(SizeLimits.DEFAULT_SOURCE);
    assertThat(settings.get(1).value()).isEqualTo("100");
    assertThat(settings.get(1).source()).isNotEqualTo(SizeLimits.DEFAULT_SOURCE);
    assertThat(settings.get(2).value()).isEqualTo("16777216");
    assertThat(settings.get(3).value()).isEqualTo("268435456");
  }

  @Test
  void limitsMustBePositiveAndFitInMemory() {
    assertThatThrownBy(() -> new SizeLimits(0, 1, 1, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SizeLimits(1, 1, 1, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new SizeLimits(1, Long.MAX_VALUE, 1, 1))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
