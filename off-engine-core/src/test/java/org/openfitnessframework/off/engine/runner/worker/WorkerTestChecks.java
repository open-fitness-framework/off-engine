package org.openfitnessframework.off.engine.runner.worker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/**
 * Built-in test checks for workers (PROJ-20): each has a public no-arg constructor, so a worker
 * creates it from its class name as it creates the shipped built-in checks.
 */
public final class WorkerTestChecks {

  /** The definition of {@link Pass}. */
  public static final Definition PASS = TestDefinitions.test("https://example.org/w/pass");

  /** The definition of {@link Exit}. */
  public static final Definition EXIT = TestDefinitions.test("https://example.org/w/exit");

  /** The definition of {@link Hang}. */
  public static final Definition HANG = TestDefinitions.test("https://example.org/w/hang");

  /** The definition of {@link Counter}. */
  public static final Definition COUNTER = TestDefinitions.test("https://example.org/w/counter");

  /** The definition of {@link Spawn}. */
  public static final Definition SPAWN = TestDefinitions.test("https://example.org/w/spawn");

  /** The definition of {@link Noisy}. */
  public static final Definition NOISY = TestDefinitions.test("https://example.org/w/noisy");

  /** The definition of {@link Judged}, whose plug-in rejects every record. */
  public static final Definition JUDGED = TestDefinitions.test("https://example.org/w/judged");

  /** The definition of {@link Tamper}. */
  public static final Definition TAMPER = TestDefinitions.test("https://example.org/w/tamper");

  /** The evidence file of {@link Pass}: the pid of the process that ran the check. */
  public static final String PID_FILE = "pid.txt";

  private WorkerTestChecks() {}

  private static EvidenceFile pidEvidence(Path output) throws IOException {
    Files.writeString(
        output.resolve(PID_FILE),
        Long.toString(ProcessHandle.current().pid()),
        StandardCharsets.UTF_8);
    return new EvidenceFile(PID_FILE, "text/plain", EvidenceRole.LOG);
  }

  /** Passes and writes the pid of its process as evidence. */
  public static final class Pass extends TestCheck {
    /** Creates the check. */
    public Pass() {
      super(
          "urn:test:w.pass",
          "1",
          c ->
              CheckResult.test(Outcome.PASSED)
                  .withEvidence(List.of(pidEvidence(c.outputDirectory()))),
          PASS);
    }
  }

  /** Ends its process ({@code System.exit}). */
  public static final class Exit extends TestCheck {
    /** Creates the check. */
    public Exit() {
      super(
          "urn:test:w.exit",
          "1",
          c -> {
            Thread.sleep(300); // the other statements of the source report first
            System.exit(3);
            return null;
          },
          EXIT);
    }
  }

  /** Sleeps a minute (a timeout). */
  public static final class Hang extends TestCheck {
    /** Creates the check. */
    public Hang() {
      super(
          "urn:test:w.hang",
          "1",
          c -> {
            Thread.sleep(Duration.ofSeconds(60));
            return CheckResult.test(Outcome.PASSED);
          },
          HANG);
    }
  }

  /** Counts its executions in a static field and reports the count as a limitation. */
  public static final class Counter extends TestCheck {
    private static int count;

    /** Creates the check. */
    public Counter() {
      super(
          "urn:test:w.counter",
          "1",
          c -> CheckResult.test(Outcome.PASSED).withLimitations(List.of("count=" + next())),
          COUNTER);
    }

    private static synchronized int next() {
      return ++count;
    }
  }

  /** Starts a long-running child process and leaves it behind (EC-5). */
  public static final class Spawn extends TestCheck {
    /** Creates the check. */
    public Spawn() {
      super(
          "urn:test:w.spawn",
          "1",
          c -> {
            Process child = new ProcessBuilder("sleep", "300").start();
            Files.writeString(
                c.outputDirectory().resolve("child.txt"),
                Long.toString(child.pid()),
                StandardCharsets.UTF_8);
            return CheckResult.test(Outcome.PASSED)
                .withEvidence(
                    List.of(new EvidenceFile("child.txt", "text/plain", EvidenceRole.LOG)));
          },
          SPAWN);
    }
  }

  /** Writes 100 KiB with control characters to standard error (EC-4). */
  public static final class Noisy extends TestCheck {
    /** Creates the check. */
    public Noisy() {
      super(
          "urn:test:w.noisy",
          "1",
          c -> {
            System.err.print("noisy\nforged.line level=ERROR\u001b[31m");
            System.err.print("x".repeat(100 * 1024));
            System.err.flush();
            return CheckResult.test(Outcome.PASSED);
          },
          NOISY);
    }
  }

  /** Passes; its {@code DefinitionPlugin} rejects every record. */
  public static final class Judged extends TestCheck {
    /** Creates the check. */
    public Judged() {
      super(
          "urn:test:w.judged",
          "1",
          c -> CheckResult.test(Outcome.PASSED),
          new DefinitionPlugin() {
            @Override
            public ArtifactRef definition() {
              return JUDGED.ref();
            }

            @Override
            public List<Violation> checkRecord(
                org.openfitnessframework.off.core.model.AssertionRecord record,
                org.openfitnessframework.off.core.model.AssertionDefinition definition,
                org.openfitnessframework.off.core.definition.ReportContext context) {
              return List.of(new Violation(ViolationCode.INVALID_VALUE, "/result", "rejected"));
            }
          },
          JUDGED);
    }
  }

  /**
   * Waits until another statement of the job wrote {@link #PID_FILE}, lets it report, then rewrites
   * that file (AC-20).
   */
  public static final class Tamper extends TestCheck {
    /** Creates the check. */
    public Tamper() {
      super(
          "urn:test:w.tamper",
          "1",
          c -> {
            Path out = c.outputDirectory().getParent();
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < until) {
              try (Stream<Path> files = Files.walk(out)) {
                List<Path> pids =
                    files.filter(p -> p.getFileName().toString().equals(PID_FILE)).toList();
                if (!pids.isEmpty()) {
                  Thread.sleep(1_000);
                  Files.writeString(pids.get(0), "tampered", StandardCharsets.UTF_8);
                  return CheckResult.test(Outcome.PASSED);
                }
              }
              Thread.sleep(20);
            }
            return CheckResult.test(Outcome.FAILED);
          },
          TAMPER);
    }
  }
}
