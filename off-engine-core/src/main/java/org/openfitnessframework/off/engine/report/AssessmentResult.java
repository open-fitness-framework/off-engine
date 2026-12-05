package org.openfitnessframework.off.engine.report;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.evidence.StoredEvidence;

/**
 * The outcome of {@code OffEngine.assess}: the issued report and its stored evidence files.
 *
 * @param report the issued report (JWS bytes, credential, {@code ArtifactRef} of the JWS)
 * @param evidence one entry per distinct evidence file of the report, in order of first use; every
 *     file was written (or reused) and verified before the report was signed; empty when evidence
 *     is off or the report has no evidence
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.4</a>
 */
public record AssessmentResult(IssuedReport report, List<StoredEvidence> evidence) {

  /** Checks the report and copies the list. */
  public AssessmentResult {
    Objects.requireNonNull(report, "report");
    evidence = List.copyOf(evidence);
  }
}
