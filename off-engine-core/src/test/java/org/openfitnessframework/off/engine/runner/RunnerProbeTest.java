package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The runner's ready file and {@code --probe} (PROJ-14 AC-19). */
class RunnerProbeTest {

  @TempDir Path dir;

  @Test
  void aFreshReadyFileOfALivingProcessIsAlive() {
    Path file = RunnerProbe.file(dir);
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isFalse();
    RunnerProbe probe = RunnerProbe.start(file);
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isTrue();
    probe.close();
    assertThat(file).doesNotExist();
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isFalse();
  }

  @Test
  void aStaleFileADeadProcessOrGarbageIsNotAlive() throws Exception {
    Path file = RunnerProbe.file(dir);
    Files.writeString(file, Long.toString(ProcessHandle.current().pid()));
    Files.setLastModifiedTime(file, FileTime.from(Instant.now().minusSeconds(60)));
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isFalse();
    Files.writeString(file, "not a pid");
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isFalse();
    Files.writeString(file, Long.toString(Long.MAX_VALUE - 1));
    assertThat(RunnerProbe.probe(file, Clock.systemUTC())).isFalse();
    assertThat(RunnerProbe.defaultFile().getFileName().toString()).isEqualTo("ofe-runner.ready");
  }
}
