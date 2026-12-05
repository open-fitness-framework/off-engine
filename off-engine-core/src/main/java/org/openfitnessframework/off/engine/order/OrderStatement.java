package org.openfitnessframework.off.engine.order;

import java.util.Objects;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * One explicit statement of an order: the record id and what the record is about.
 *
 * @param id the record id, a local identifier
 * @param definition the exact definition reference
 * @param parameters the parameters, copied verbatim into the record
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §5.2, §6.3</a>
 */
public record OrderStatement(String id, ArtifactRef definition, JsonObject parameters) {

  /** Checks that no component is {@code null}. */
  public OrderStatement {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(definition, "definition");
    Objects.requireNonNull(parameters, "parameters");
  }
}
