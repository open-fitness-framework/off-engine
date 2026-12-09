package org.openfitnessframework.off.engine.runner;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.spi.CheckResult;

/** What happened when an external check ran for one statement (PROJ-11 AC-3 to AC-5, AC-15). */
public sealed interface LaunchOutcome {

  /**
   * Exit code 0 with a response that is valid against protocol v1; the result still goes through
   * the same validation as the result of a Java check.
   *
   * @param result the result of the response
   * @param evidenceSha256 the sealed evidence (runner protocol v4, PROJ-20 AC-20): the SHA-256
   *     (lowercase hex) of each evidence file by the path the result gives, taken by the check
   *     runner when the statement reported; a file of the result without a seal, or whose bytes no
   *     longer match it, is invalid. {@code null} when the check ran in this process (no seal)
   */
  record Completed(CheckResult result, @Nullable Map<String, String> evidenceSha256)
      implements LaunchOutcome {
    /** Checks the result and copies the seals. */
    public Completed {
      Objects.requireNonNull(result, "result");
      evidenceSha256 = evidenceSha256 == null ? null : Map.copyOf(evidenceSha256);
    }

    /**
     * A result without sealed evidence (the check ran in this process).
     *
     * @param result the result
     */
    public Completed(CheckResult result) {
      this(result, null);
    }
  }

  /**
   * The process could not be started, exited with another code than 0 or was ended by a signal
   * ({@code CHECK_FAILED}).
   *
   * @param cause a short cause for the log, without check output
   */
  record Failed(String cause) implements LaunchOutcome {
    /** Checks the cause. */
    public Failed {
      Objects.requireNonNull(cause, "cause");
    }
  }

  /**
   * The process was still running at its deadline and was killed ({@code CHECK_TIMEOUT}).
   *
   * @param timeout the global per-statement timeout that applied where the check ran (the check
   *     runner's {@code checkTimeout}, PROJ-27), or {@code null} for the executor's own
   */
  record TimedOut(@Nullable Duration timeout) implements LaunchOutcome {

    /** Timed out under the executor's own timeout. */
    public TimedOut() {
      this(null);
    }
  }

  /**
   * Exit code 0 with an empty, non-JSON or invalid response, another protocol, or more than 1 MiB
   * on stdout ({@code CHECK_OUTPUT_INVALID}).
   *
   * @param violationCodes the violation codes, sorted, for the limitation line and the log
   */
  record OutputInvalid(List<String> violationCodes) implements LaunchOutcome {
    /** Copies the codes. */
    public OutputInvalid {
      violationCodes = List.copyOf(violationCodes);
    }
  }
}
