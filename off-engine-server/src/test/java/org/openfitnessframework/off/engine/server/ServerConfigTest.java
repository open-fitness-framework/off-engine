package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ServerConfigTest {

  @Test
  void usesDefaultsWithoutEnvironment() {
    ServerConfig config = ServerConfig.fromEnvironment(Map.of());

    assertThat(config.host()).isEqualTo("0.0.0.0");
    assertThat(config.port()).isEqualTo(8080);
    assertThat(config.dataDirectory()).isEqualTo(Path.of("/var/lib/ofe/data"));
    assertThat(config.jobDirectory()).isEqualTo(Path.of("/var/lib/ofe/jobs"));
  }

  @Test
  void blankValuesTakeTheDefaults() {
    ServerConfig config =
        ServerConfig.fromEnvironment(Map.of("PORT", " ", "OFE_DATA_DIR", "", "OFE_JOB_DIR", " "));

    assertThat(config).isEqualTo(ServerConfig.fromEnvironment(Map.of()));
  }

  @Test
  void readsTheEnvironment() {
    ServerConfig config =
        ServerConfig.fromEnvironment(
            Map.of("PORT", " 9090 ", "OFE_DATA_DIR", "/tmp/d", "OFE_JOB_DIR", "/tmp/j"));

    assertThat(config.port()).isEqualTo(9090);
    assertThat(config.dataDirectory()).isEqualTo(Path.of("/tmp/d"));
    assertThat(config.jobDirectory()).isEqualTo(Path.of("/tmp/j"));
  }

  @Test
  void rejectsInvalidPorts() {
    assertThatThrownBy(() -> ServerConfig.fromEnvironment(Map.of("PORT", "http")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("PORT must be a number from 0 to 65535");
    assertThatThrownBy(() -> ServerConfig.fromEnvironment(Map.of("PORT", "70000")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ServerConfig.fromEnvironment(Map.of("PORT", "-1")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
