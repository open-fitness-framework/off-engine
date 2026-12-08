package org.openfitnessframework.off.engine.runner.worker;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * How check workers are started (PROJ-20): the Java launcher and class path of the runner itself
 * (the same image and binary), the largest heap ({@code checkWorkerMaxHeap}, AC-15) and how long a
 * worker may take to be ready (AC-12).
 *
 * @param java the {@code java} launcher
 * @param classPath the class path of the runner process
 * @param maxHeapBytes the largest heap of every worker in bytes
 * @param readyLimit how long after its start a worker must be ready
 * @param jvmOptions further JVM options before the class path; empty in production (tests: a
 *     coverage agent)
 * @param mainClass the worker's main class; {@link WorkerMain} in production
 */
public record WorkerSettings(
    Path java,
    String classPath,
    long maxHeapBytes,
    Duration readyLimit,
    List<String> jvmOptions,
    String mainClass) {

  /** The default largest heap of a worker: 1 GiB. */
  public static final long DEFAULT_MAX_HEAP_BYTES = 1L << 30;

  /** How long after its start a worker must be ready: 60 seconds (AC-12). */
  public static final Duration READY_LIMIT = Duration.ofSeconds(60);

  /**
   * Checks the values.
   *
   * @throws IllegalArgumentException if the heap or the limit is not positive
   */
  public WorkerSettings {
    Objects.requireNonNull(java, "java");
    Objects.requireNonNull(classPath, "classPath");
    Objects.requireNonNull(readyLimit, "readyLimit");
    jvmOptions = List.copyOf(jvmOptions);
    Objects.requireNonNull(mainClass, "mainClass");
    if (maxHeapBytes < 1) {
      throw new IllegalArgumentException("maxHeapBytes must be positive");
    }
    if (readyLimit.isNegative() || readyLimit.isZero()) {
      throw new IllegalArgumentException("readyLimit must be positive");
    }
  }

  /**
   * The settings of this process: its own {@code java} and class path, the given heap and the ready
   * limit of 60 seconds.
   *
   * @param maxHeapBytes the largest heap of every worker in bytes
   * @return the settings
   */
  public static WorkerSettings ofThisProcess(long maxHeapBytes) {
    return new WorkerSettings(
        Path.of(System.getProperty("java.home"), "bin", "java"),
        System.getProperty("java.class.path", ""),
        maxHeapBytes,
        READY_LIMIT,
        List.of(),
        WorkerMain.class.getName());
  }

  /**
   * The same settings with another ready limit (tests).
   *
   * @param limit the ready limit
   * @return the settings
   */
  public WorkerSettings withReadyLimit(Duration limit) {
    return new WorkerSettings(java, classPath, maxHeapBytes, limit, jvmOptions, mainClass);
  }

  /**
   * The same settings with further JVM options and another main class (tests).
   *
   * @param options the JVM options
   * @param main the main class
   * @return the settings
   */
  public WorkerSettings withLauncher(List<String> options, String main) {
    return new WorkerSettings(java, classPath, maxHeapBytes, readyLimit, options, main);
  }

  /**
   * Reads {@code checkWorkerMaxHeap} (bytes, default 1 GiB); every other value comes from this
   * process.
   *
   * @param config the merged configuration
   * @return the settings, or {@link OfeCode#INVALID_CONFIG} if the heap is not a positive whole
   *     number of bytes
   */
  public static Checked<WorkerSettings> from(EffectiveConfig config) {
    Setting setting = config.get(ConfigKey.CHECK_WORKER_MAX_HEAP);
    if (setting == null) {
      return Checked.ok(ofThisProcess(DEFAULT_MAX_HEAP_BYTES));
    }
    long heap;
    try {
      heap = Long.parseLong(setting.value().strip());
    } catch (NumberFormatException e) {
      heap = 0;
    }
    if (heap < 1) {
      return Checked.failed(
          List.of(
              new Problem(
                  OfeCode.INVALID_CONFIG,
                  setting.source(),
                  ConfigKey.CHECK_WORKER_MAX_HEAP.fileName()
                      + " must be a positive whole number of bytes, e.g. 1073741824 for 1 GiB")));
    }
    return Checked.ok(ofThisProcess(heap));
  }
}
