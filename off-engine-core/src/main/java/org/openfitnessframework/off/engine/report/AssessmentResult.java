package org.openfitnessframework.off.engine.report;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.evidence.StoredEvidence;

/**
 * The outcome of {@code OffEngine.assess}: the issued report, its stored evidence files, and the
 * binding the report names with how it came about.
 *
 * @param report the issued report (JWS bytes, credential, {@code ArtifactRef} of the JWS)
 * @param evidence one entry per distinct evidence file of the report, in order of first use; every
 *     file was written (or reused) and verified before the report was signed; empty when evidence
 *     is off or the report has no evidence (PROJ-8)
 * @param binding the binding the report names as its subject
 * @param bindingOrigin whether the binding was given and verified, or computed from local or
 *     downloaded data (PROJ-12)
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4, §6.4</a>
 */
public record AssessmentResult(
    IssuedReport report,
    List<StoredEvidence> evidence,
    AssetBinding binding,
    BindingOrigin bindingOrigin) {

  /** Checks that no component is {@code null} and copies the list. */
  public AssessmentResult {
    Objects.requireNonNull(report, "report");
    evidence = List.copyOf(evidence);
    Objects.requireNonNull(binding, "binding");
    Objects.requireNonNull(bindingOrigin, "bindingOrigin");
  }
}
