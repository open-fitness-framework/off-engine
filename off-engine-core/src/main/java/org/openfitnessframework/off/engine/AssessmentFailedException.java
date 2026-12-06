package org.openfitnessframework.off.engine;

import java.util.Objects;

/**
 * An assessment ran its checks but no report can be issued (PROJ-8): the report would be too large,
 * or its evidence files cannot be stored; or its checks could not run because the check runner was
 * not available or failed (PROJ-14). Nothing is signed. The message starts with the code and names
 * digests and sizes, never file contents.
 *
 * <p>It is an {@link IllegalStateException}, so callers that treat any {@code
 * IllegalStateException} of {@code assess} as an internal error (the CLI's exit 3) keep doing so.
 */
public final class AssessmentFailedException extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  /** The code. */
  private final OfeCode code;

  /**
   * Creates the exception.
   *
   * @param code {@link OfeCode#REPORT_TOO_LARGE}, {@link OfeCode#EVIDENCE_STORE_CORRUPT} or {@link
   *     OfeCode#EVIDENCE_STORE_FAILED}, {@link OfeCode#RUNNER_UNAVAILABLE} or {@link
   *     OfeCode#RUNNER_FAILED}
   * @param message the message without the code
   */
  public AssessmentFailedException(OfeCode code, String message) {
    super(Objects.requireNonNull(code, "code").name() + ": " + message);
    this.code = code;
  }

  /**
   * The code.
   *
   * @return the code
   */
  public OfeCode code() {
    return code;
  }
}
