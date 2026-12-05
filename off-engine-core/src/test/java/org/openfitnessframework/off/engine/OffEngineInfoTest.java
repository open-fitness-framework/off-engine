package org.openfitnessframework.off.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OffEngineInfoTest {

  @Test
  void tracksTheSpecificationDraft() {
    assertThat(OffEngineInfo.SPEC_VERSION).isEqualTo("0.3-draft");
  }
}
