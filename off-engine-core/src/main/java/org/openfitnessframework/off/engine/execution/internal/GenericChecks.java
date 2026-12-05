package org.openfitnessframework.off.engine.execution.internal;

import java.time.Instant;
import java.util.List;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.definition.RecordCheck;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Assessment;
import org.openfitnessframework.off.core.model.AssessmentMode;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.model.Tool;

/**
 * Runs off-core's generic record checks (kind, {@code parameterSchema}, value type, unit, range,
 * required details) with a set of "generic only" definitions.
 *
 * <p>off-core's record check takes a report context for the definition's plug-in. A "generic only"
 * set has no plug-in, so the context is never read; a fixed placeholder fills the parameter. The
 * plug-in check runs on the final report with the real context (PROJ-7).
 */
public final class GenericChecks {

  private static final String PLACEHOLDER = "urn:x-ofe:generic-checks-only";

  /** Never read: the definitions passed to {@link #check} have no plug-in. */
  private static final ReportContext UNUSED_CONTEXT = placeholderContext();

  private GenericChecks() {}

  /**
   * Checks a record with the generic record checks.
   *
   * @param generic a set of "generic only" definitions
   * @param record the record
   * @return no problem, or the problems with pointers relative to the record; an unsupported
   *     definition is no problem here (the caller only checks registered definitions)
   * @throws IllegalArgumentException if the definition of the record has a plug-in in the set
   */
  public static List<Violation> check(SupportedDefinitions generic, AssertionRecord record) {
    generic
        .find(record.definition())
        .ifPresent(d -> {
          if (!d.isGenericOnly()) {
            throw new IllegalArgumentException("the set must contain generic-only entries");
          }
        });
    RecordCheck result = generic.checkRecord(record, UNUSED_CONTEXT);
    return result.problems();
  }

  private static ReportContext placeholderContext() {
    var digest = Digests.sha256(new byte[0]);
    AssetBinding subject =
        required(
            AssetBinding.builder()
                .assetId(PLACEHOLDER)
                .representationId(PLACEHOLDER)
                .snapshotId(PLACEHOLDER)
                .digestKind(DigestKind.CONTENT)
                .digest(digest)
                .build());
    Assessment assessment =
        required(
            Assessment.builder()
                .id(PLACEHOLDER)
                .operator(PLACEHOLDER)
                .mode(AssessmentMode.AUTOMATIC)
                .method(new ArtifactRef(PLACEHOLDER, digest))
                .endedAt(Instant.EPOCH)
                .tools(List.of(new Tool(PLACEHOLDER, "0")))
                .build());
    return new ReportContext(subject, assessment, List.of());
  }

  private static <T> T required(Validation<T> validation) {
    if (!validation.isValid()) {
      throw new IllegalStateException("placeholder context is invalid: " + validation.violations());
    }
    return validation.value();
  }
}
