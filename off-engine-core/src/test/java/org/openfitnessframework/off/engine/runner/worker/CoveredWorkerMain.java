package org.openfitnessframework.off.engine.runner.worker;

/**
 * The worker of the tests: runs {@link WorkerMain} and ends with {@code System.exit}, so the
 * coverage agent of the test JVM, passed on to the worker, writes what the worker ran.
 */
public final class CoveredWorkerMain {

  private CoveredWorkerMain() {}

  /**
   * Runs the worker.
   *
   * @param args ignored
   */
  public static void main(String[] args) {
    int code;
    try {
      code = WorkerMain.run(System.in);
    } catch (RuntimeException | Error e) {
      code = 3;
    }
    System.exit(code);
  }
}
