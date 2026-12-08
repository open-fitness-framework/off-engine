package org.openfitnessframework.off.engine.runner.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** PROJ-20 AC-14: a worker's standard error cannot forge log lines. */
class WorkerProcessTest {

  @Test
  void controlCharactersAndLineBreaksAreEscaped() {
    assertThat(WorkerProcess.escape("a\nb\rc\td\\e\u001bf g h ä"))
        .isEqualTo("a\\nb\\rc\\td\\\\e\\u001bf\\u2028g\\u2029h ä");
  }
}
