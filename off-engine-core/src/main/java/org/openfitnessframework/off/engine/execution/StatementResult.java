package org.openfitnessframework.off.engine.execution;

import java.util.List;
import java.util.Objects;
import org.openfitnessframework.off.core.model.AssertionRecord;

/**
 * The outcome of one statement: a validated record and its accepted evidence files.
 *
 * @param record the record: built with off-core's record checks and consistent with its definition
 *     under off-core's generic record checks; without {@code assertedBy} (set when the report is
 *     built). A replaced record has no evidence.
 * @param evidence the accepted evidence files, in the order of the record's {@code evidence}
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public record StatementResult(AssertionRecord record, List<AcceptedEvidence> evidence) {

  /** Checks the record and copies the evidence list. */
  public StatementResult {
    Objects.requireNonNull(record, "record");
    evidence = List.copyOf(evidence);
  }
}
