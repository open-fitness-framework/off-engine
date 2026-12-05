package org.openfitnessframework.off.engine.checks.schema.internal;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openfitnessframework.off.engine.checks.CheckLimitation;
import tools.jackson.databind.JsonNode;

/**
 * A pinned schema ready to validate records.
 *
 * @param schema the networknt schema, validators initialised
 * @param declaredTypes for each top-level property of the root schema, the names in its {@code
 *     type} keyword (used for the CSV conversion, PROJ-9 AC-21)
 * @param externalLoad set when the validator tried to load another document
 */
public record CompiledSchema(
    Schema schema, Map<String, Set<String>> declaredTypes, AtomicBoolean externalLoad) {

  /** Copies the declared types. */
  public CompiledSchema {
    declaredTypes = Map.copyOf(declaredTypes);
  }

  /**
   * Validates one record.
   *
   * @param record the record as a JSON object
   * @return the errors, possibly empty
   * @throws SchemaFailure if the schema turns out to need another document or to be unusable
   */
  public List<Error> validate(JsonNode record) throws SchemaFailure {
    try {
      return schema.validate(record);
    } catch (SchemaException e) {
      throw new SchemaFailure(SchemaCompiler.classify(e, externalLoad));
    }
  }

  /** The schema cannot be used after all; the run stops with the limitation. */
  public static final class SchemaFailure extends Exception {

    private static final long serialVersionUID = 1L;

    /** The limitation. */
    private final CheckLimitation limitation;

    /**
     * Creates the failure.
     *
     * @param limitation the limitation
     */
    public SchemaFailure(CheckLimitation limitation) {
      super(limitation.name(), null, false, false);
      this.limitation = limitation;
    }

    /**
     * The limitation.
     *
     * @return the limitation
     */
    public CheckLimitation limitation() {
      return limitation;
    }
  }
}
