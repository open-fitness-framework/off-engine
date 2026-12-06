package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/** {@code metrics.enabled} and {@code metrics.port} (PROJ-15 AC-9). */
class MetricsSetupTest {

  private static Checked<MetricsSetup> from(Map<ConfigKey, String> values, int apiPort) {
    Map<ConfigKey, Setting> settings = new EnumMap<>(ConfigKey.class);
    values.forEach((k, v) -> settings.put(k, new Setting(k, v, k.environmentName())));
    return MetricsSetup.from(new EffectiveConfig(null, settings), apiPort, "1", "c", "d");
  }

  @Test
  void offByDefaultOnPort9464() {
    MetricsSetup setup = from(Map.of(), 8080).value();
    assertThat(setup.enabled()).isFalse();
    assertThat(setup.port()).isEqualTo(MetricsSetup.DEFAULT_PORT).isEqualTo(9464);
    assertThat(MetricsSetup.off().enabled()).isFalse();
  }

  @Test
  void readsBothSettings() {
    Map<ConfigKey, String> values = new EnumMap<>(ConfigKey.class);
    values.put(ConfigKey.METRICS_ENABLED, "TRUE");
    values.put(ConfigKey.METRICS_PORT, " 9100 ");
    MetricsSetup setup = from(values, 8080).value();
    assertThat(setup.enabled()).isTrue();
    assertThat(setup.port()).isEqualTo(9100);
    values.put(ConfigKey.METRICS_ENABLED, "false");
    assertThat(from(values, 9100).value().enabled()).isFalse();
  }

  @Test
  void refusesInvalidValues() {
    for (Map<ConfigKey, String> invalid :
        java.util.List.of(
            Map.of(ConfigKey.METRICS_ENABLED, "yes"),
            Map.of(ConfigKey.METRICS_PORT, "0"),
            Map.of(ConfigKey.METRICS_PORT, "65536"),
            Map.of(ConfigKey.METRICS_PORT, "nine"),
            Map.of(ConfigKey.METRICS_ENABLED, "true", ConfigKey.METRICS_PORT, "8080"),
            Map.of(ConfigKey.METRICS_ENABLED, "true"))) {
      int apiPort =
          invalid.size() == 1
                  && invalid.containsKey(ConfigKey.METRICS_ENABLED)
                  && invalid.get(ConfigKey.METRICS_ENABLED).equals("true")
              ? MetricsSetup.DEFAULT_PORT
              : 8080;
      Checked<MetricsSetup> result = from(invalid, apiPort);
      assertThat(result.isOk()).as(invalid.toString()).isFalse();
      assertThat(result.problems().get(0).code().name()).isEqualTo("INVALID_CONFIG");
    }
    assertThatThrownBy(() -> new MetricsSetup(true, 70000, "1", "c", "d"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
