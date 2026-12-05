package org.openfitnessframework.off.engine.execution;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.RecordKind;

/**
 * One statement to execute: what the record will be about (OFF 0.3 §5.2, §6.3).
 *
 * @param recordId the local record id, unique among the statements of one call
 * @param kind the record kind for a statement without a registered check (then there is no
 *     definition document to take the kind from; PROJ-7 uses the requirement's kind). With a
 *     registered check the definition's kind is used.
 * @param definition the exact definition reference
 * @param parameters the statement's parameters
 * @param configuration the optional check configuration, or {@code null}
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §5.2</a>
 */
public record CheckStatement(
    String recordId,
    RecordKind kind,
    ArtifactRef definition,
    JsonObject parameters,
    @Nullable JsonObject configuration) {

  /** Checks that no required component is {@code null}. */
  public CheckStatement {
    Objects.requireNonNull(recordId, "recordId");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(definition, "definition");
    Objects.requireNonNull(parameters, "parameters");
  }
}
