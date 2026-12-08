package org.openfitnessframework.off.engine.runner.worker;

import java.lang.management.ManagementFactory;
import java.util.List;

/** Worker settings for tests: small heap, and the test JVM's coverage agent in every worker. */
public final class WorkerTesting {

  /** The heap of test workers: 256 MiB. */
  public static final long HEAP = 256L << 20;

  private WorkerTesting() {}

  /**
   * Settings of this process with the coverage agent and {@link CoveredWorkerMain}.
   *
   * @return the settings
   */
  public static WorkerSettings settings() {
    List<String> agents =
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .filter(a -> a.startsWith("-javaagent:") && a.contains("jacoco"))
            .toList();
    return WorkerSettings.ofThisProcess(HEAP)
        .withLauncher(agents, CoveredWorkerMain.class.getName());
  }
}
