package org.openfitnessframework.off.engine.testchecks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/**
 * The misbehaving checks of AC-22 (crashing, hanging, invalid output, evidence outside the output
 * directory, wrong kind). Test scope only: no service file lists them, so they are never part of
 * the shipped registry.
 */
public final class MisbehavingChecks {

  private MisbehavingChecks() {}

  /** Throws an exception. */
  public static TestCheck crashing(TestDefinitions.Definition... d) {
    return new TestCheck(
        "urn:test:test.crashing",
        "1",
        c -> {
          throw new IllegalStateException("secret record content must not leak");
        },
        d);
  }

  /** Returns {@code null}. */
  public static TestCheck silent(TestDefinitions.Definition d) {
    return new TestCheck("urn:test:test.silent", "1", c -> null, d);
  }

  /** Throws an error that is not an exception. */
  public static TestCheck stackOverflow(TestDefinitions.Definition d) {
    return new TestCheck(
        "urn:test:test.overflow",
        "1",
        c -> {
          recurse(0);
          return null;
        },
        d);
  }

  private static int recurse(int depth) {
    return depth < 0 ? 0 : recurse(depth + 1) + 1; // never stops: depth only grows
  }

  /** Never returns and ignores interrupts. */
  public static TestCheck hanging(TestDefinitions.Definition d, CountDownLatch release) {
    return new TestCheck(
        "urn:test:test.hanging",
        "1",
        c -> {
          while (true) {
            try {
              release.await();
              return CheckResult.test(Outcome.PASSED);
            } catch (InterruptedException e) {
              // ignore the interrupt on purpose
            }
          }
        },
        d);
  }

  /** Returns a measurement value outside the definition's range and without required details. */
  public static TestCheck invalidOutput(TestDefinitions.Definition measurement) {
    return new TestCheck(
        "urn:test:test.invalid-output",
        "1",
        c -> {
          Files.writeString(c.outputDirectory().resolve("log.txt"), "output");
          return CheckResult.completed(
                  new TypedValue(ValueType.INTEGER, "1000", TestDefinitions.UNIT))
              .withEvidence(List.of(new EvidenceFile("log.txt", "text/plain", EvidenceRole.LOG)))
              .withLimitations(List.of("check-specific limitation"));
        },
        measurement);
  }

  /** References an evidence file outside its output directory. */
  public static TestCheck evidenceOutside(TestDefinitions.Definition d, Path outside) {
    return new TestCheck(
        "urn:test:test.evidence-outside",
        "1",
        c ->
            CheckResult.test(Outcome.PASSED)
                .withEvidence(
                    List.of(
                        new EvidenceFile(
                            "../" + outside.getFileName(), "text/plain", EvidenceRole.LOG))),
        d);
  }

  /** Returns a test result for a measurement definition. */
  public static TestCheck wrongKind(TestDefinitions.Definition measurement) {
    return new TestCheck(
        "urn:test:test.wrong-kind", "1", c -> CheckResult.test(Outcome.FAILED), measurement);
  }
}
