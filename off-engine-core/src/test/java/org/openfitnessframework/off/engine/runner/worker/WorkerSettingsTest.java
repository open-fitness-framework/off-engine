package org.openfitnessframework.off.engine.runner.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;

/** PROJ-20 AC-15: {@code checkWorkerMaxHeap} and how workers are started. */
class WorkerSettingsTest {

  private static Checked<WorkerSettings> from(Map<ConfigKey, String> values) {
    Map<ConfigKey, String> copy = new EnumMap<>(ConfigKey.class);
    copy.putAll(values);
    return WorkerSettings.from(ConfigLoader.load(Map.of(), null, copy).value());
  }

  @Test
  void theDefaultHeapIsOneGibAndAValueIsBytes() {
    assertThat(from(Map.of()).value().maxHeapBytes()).isEqualTo(1L << 30);
    assertThat(from(Map.of(ConfigKey.CHECK_WORKER_MAX_HEAP, " 536870912 ")).value().maxHeapBytes())
        .isEqualTo(512L << 20);
    WorkerSettings settings = from(Map.of()).value();
    assertThat(settings.readyLimit()).isEqualTo(Duration.ofSeconds(60));
    assertThat(settings.mainClass()).isEqualTo(WorkerMain.class.getName());
    assertThat(settings.jvmOptions()).isEmpty();
  }

  @Test
  void aValueThatIsNotAPositiveNumberOfBytesIsInvalidConfig() {
    for (String value : List.of("0", "-1", "1g", "1.5")) {
      Checked<WorkerSettings> settings = from(Map.of(ConfigKey.CHECK_WORKER_MAX_HEAP, value));
      assertThat(settings.isOk()).as(value).isFalse();
      assertThat(settings.problems().get(0).code()).isEqualTo(OfeCode.INVALID_CONFIG);
      assertThat(settings.problems().get(0).message()).contains("checkWorkerMaxHeap");
    }
  }

  @Test
  void theCommandLineLimitsTheHeapAndDisablesAttach() {
    WorkerSettings settings =
        WorkerSettings.ofThisProcess(123456789)
            .withReadyLimit(Duration.ofSeconds(5))
            .withLauncher(List.of("-Dx=y"), "org.example.Main");
    assertThat(settings.readyLimit()).isEqualTo(Duration.ofSeconds(5));
    List<String> command = WorkerProcess.commandLine(settings, Path.of("/w/home"));
    assertThat(command)
        .contains(
            "-Xmx123456789",
            "-XX:+DisableAttachMechanism",
            "-XX:-UsePerfData",
            "-XX:+ExitOnOutOfMemoryError",
            "-Djava.io.tmpdir=/w/home",
            "-Duser.home=/w/home",
            "-Dx=y");
    assertThat(command.get(command.size() - 1)).isEqualTo("org.example.Main");
  }

  /** PROJ-27 AC-12, AC-13: full tiered compilation with C2, every other option unchanged. */
  @Test
  void workersRunWithTheOptimizingCompilerAndTheSerialCollector() {
    WorkerSettings settings = WorkerSettings.ofThisProcess(123456789);
    assertThat(settings.jvmOptions()).isEmpty();
    List<String> command = WorkerProcess.commandLine(settings, Path.of("/w/home"));
    assertThat(command)
        .noneMatch(o -> o.startsWith("-XX:TieredStopAtLevel"))
        .noneMatch(o -> o.equals("-XX:-TieredCompilation"))
        .noneMatch(o -> o.startsWith("-XX:CICompilerCount"))
        .noneMatch(o -> o.equals("-Xint") || o.equals("-client") || o.equals("-Xcomp"))
        .noneMatch(o -> o.contains("UseJVMCICompiler") || o.contains("EnableJVMCI"))
        .noneMatch(o -> o.startsWith("-XX:") && o.contains("C2"));
    List<String> jvm =
        command.subList(command.indexOf(settings.java().toString()) + 1, command.indexOf("-cp"));
    assertThat(jvm)
        .containsExactly(
            "-Xmx123456789",
            "-XX:+UseSerialGC",
            "-Xss1m",
            "-XX:+DisableAttachMechanism",
            "-XX:-UsePerfData",
            "-XX:+ExitOnOutOfMemoryError",
            "-Djava.io.tmpdir=/w/home",
            "-Duser.home=/w/home",
            "-Dslf4j.provider=org.slf4j.helpers.NOP_FallbackServiceProvider",
            "-Dslf4j.internal.verbosity=WARN");
  }

  @Test
  void invalidSettingsAreRejected() {
    WorkerSettings ok = WorkerSettings.ofThisProcess(1);
    assertThatThrownBy(() -> new WorkerSettings(ok.java(), "", 0, ok.readyLimit(), List.of(), "M"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ok.withReadyLimit(Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ok.withReadyLimit(Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
