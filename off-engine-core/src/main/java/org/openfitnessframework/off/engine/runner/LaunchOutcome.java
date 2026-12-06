package org.openfitnessframework.off.engine.runner;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.engine.spi.CheckResult;

/** What happened when an external check ran for one statement (PROJ-11 AC-3 to AC-5, AC-15). */
public sealed interface LaunchOutcome {

  /**
   * Exit code 0 with a response that is valid against protocol v1; the result still goes through
   * the same validation as the result of a Java check.
   *
   * @param result the result of the response
   */
  record Completed(CheckResult result) implements LaunchOutcome {
    /** Checks the result. */
    public Completed {
      Objects.requireNonNull(result, "result");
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

  /** The process was still running at its deadline and was killed ({@code CHECK_TIMEOUT}). */
  record TimedOut() implements LaunchOutcome {}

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
