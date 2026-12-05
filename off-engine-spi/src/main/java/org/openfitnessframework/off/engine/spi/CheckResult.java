package org.openfitnessframework.off.engine.spi;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;

/**
 * The result of a check: the only thing a check returns (OFF 0.3 §6.3).
 *
 * <p>A {@link Test} answers a {@code test} definition, a {@link Measurement} a {@code measurement}
 * definition. Neither carries the record {@code id}, {@code definition}, {@code parameters} or
 * {@code assertedBy}: the OFE takes them from the statement. The constructors only copy; whether
 * the result is valid (kind, reason only with {@code earl:cantTell}, value only with {@code
 * completed}, value type, unit, range, required details, evidence files) is checked by the OFE,
 * which replaces an invalid result ({@code CHECK_OUTPUT_INVALID}).
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public sealed interface CheckResult {

  /**
   * Definition-specific details.
   *
   * @return the details, or {@code null} for none
   */
  @Nullable JsonObject details();

  /**
   * The evidence files written into the output directory.
   *
   * @return the files, possibly empty
   */
  List<EvidenceFile> evidence();

  /**
   * Free-text limitations of the result, in English.
   *
   * @return the lines, possibly empty
   */
  List<String> limitations();

  /**
   * A test result with an EARL outcome.
   *
   * @param outcome the outcome
   * @return the result without reason, details, evidence or limitations
   */
  static Test test(Outcome outcome) {
    return new Test(outcome, null, null, List.of(), List.of());
  }

  /**
   * A test result {@code earl:cantTell} with a reason.
   *
   * @param reason {@code EXECUTION_ERROR} or {@code INCONCLUSIVE}
   * @return the result
   */
  static Test cantTell(ResultReason reason) {
    return new Test(Outcome.CANT_TELL, reason, null, List.of(), List.of());
  }

  /**
   * A measurement result with status {@code completed} and a typed value.
   *
   * @param value the measured value
   * @return the result
   */
  static Measurement completed(TypedValue value) {
    return new Measurement(ExecutionStatus.COMPLETED, value, null, List.of(), List.of());
  }

  /**
   * A measurement result without value, e.g. {@code inconclusive} or {@code inapplicable}.
   *
   * @param status the status (not {@code completed})
   * @return the result
   */
  static Measurement measurement(ExecutionStatus status) {
    return new Measurement(status, null, null, List.of(), List.of());
  }

  /**
   * The result of a {@code test} definition.
   *
   * @param outcome the EARL outcome
   * @param reason the reason, only with {@link Outcome#CANT_TELL}, or {@code null}
   * @param details definition-specific details, or {@code null}
   * @param evidence the evidence files
   * @param limitations free-text limitations
   */
  record Test(
      Outcome outcome,
      @Nullable ResultReason reason,
      @Nullable JsonObject details,
      List<EvidenceFile> evidence,
      List<String> limitations)
      implements CheckResult {

    /** Checks the outcome and copies the lists. */
    public Test {
      Objects.requireNonNull(outcome, "outcome");
      evidence = List.copyOf(evidence);
      limitations = List.copyOf(limitations);
    }

    /**
     * The same result with details.
     *
     * @param newDetails the details, or {@code null}
     * @return the new result
     */
    public Test withDetails(@Nullable JsonObject newDetails) {
      return new Test(outcome, reason, newDetails, evidence, limitations);
    }

    /**
     * The same result with evidence files.
     *
     * @param newEvidence the files
     * @return the new result
     */
    public Test withEvidence(List<EvidenceFile> newEvidence) {
      return new Test(outcome, reason, details, newEvidence, limitations);
    }

    /**
     * The same result with limitations.
     *
     * @param newLimitations the lines
     * @return the new result
     */
    public Test withLimitations(List<String> newLimitations) {
      return new Test(outcome, reason, details, evidence, newLimitations);
    }
  }

  /**
   * The result of a {@code measurement} definition.
   *
   * @param status the execution status
   * @param value the typed value, only with {@link ExecutionStatus#COMPLETED}, or {@code null}
   * @param details definition-specific details, or {@code null}
   * @param evidence the evidence files
   * @param limitations free-text limitations
   */
  record Measurement(
      ExecutionStatus status,
      @Nullable TypedValue value,
      @Nullable JsonObject details,
      List<EvidenceFile> evidence,
      List<String> limitations)
      implements CheckResult {

    /** Checks the status and copies the lists. */
    public Measurement {
      Objects.requireNonNull(status, "status");
      evidence = List.copyOf(evidence);
      limitations = List.copyOf(limitations);
    }

    /**
     * The same result with details.
     *
     * @param newDetails the details, or {@code null}
     * @return the new result
     */
    public Measurement withDetails(@Nullable JsonObject newDetails) {
      return new Measurement(status, value, newDetails, evidence, limitations);
    }

    /**
     * The same result with evidence files.
     *
     * @param newEvidence the files
     * @return the new result
     */
    public Measurement withEvidence(List<EvidenceFile> newEvidence) {
      return new Measurement(status, value, details, newEvidence, limitations);
    }

    /**
     * The same result with limitations.
     *
     * @param newLimitations the lines
     * @return the new result
     */
    public Measurement withLimitations(List<String> newLimitations) {
      return new Measurement(status, value, details, evidence, newLimitations);
    }
  }
}
