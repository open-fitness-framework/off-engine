package org.openfitnessframework.off.engine.checks.schema;

import com.networknt.schema.Error;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.engine.checks.CheckLimitation;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.checks.input.internal.DatasetReader;
import org.openfitnessframework.off.engine.checks.input.internal.Datasets;
import org.openfitnessframework.off.engine.checks.input.internal.Opened;
import org.openfitnessframework.off.engine.checks.input.internal.UnreadableDatasetException;
import org.openfitnessframework.off.engine.checks.internal.BuiltInCheck;
import org.openfitnessframework.off.engine.checks.schema.internal.CompiledSchema;
import org.openfitnessframework.off.engine.checks.schema.internal.RecordConverter;
import org.openfitnessframework.off.engine.checks.schema.internal.SchemaCompiler;
import org.openfitnessframework.off.engine.checks.schema.internal.ValidationLog;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import tools.jackson.databind.node.ObjectNode;

/**
 * Schema conformity (PROJ-9): whether every record of a CSV or GeoPackage snapshot conforms to the
 * pinned JSON Schema 2020-12 named by the {@code schema} parameter (OFF 0.3 §7.2).
 *
 * <p>Implements {@link OfeDefinitions#SCHEMA_CONFORMITY}; its {@code interpretation} and {@code
 * indeterminateCases} state every rule. In short: the schema comes only from the configured
 * artifact directories, verified by digest; schemas declared by the data are ignored. All records
 * valid → {@code earl:passed}; at least one invalid → {@code earl:failed}; no records → {@code
 * earl:inapplicable}. One value-free JSON log is the evidence of every run with records.
 */
public final class SchemaConformityCheck extends BuiltInCheck {

  /** The check id (PROJ-9 AC-26). */
  public static final String ID = "https://open-fitness-framework.org/ofe/checks/schema-conformity";

  /** The file name of the evidence log in the output directory. */
  public static final String LOG_FILE = "schema-conformity-log.json";

  private static final String LOG_DESCRIPTION =
      "Validation log without attribute values: number of records and invalid records, and for"
          + " the first 1000 errors the record position, JSON Pointer and schema keyword.";

  /** The shipped check: the published definition only. */
  public SchemaConformityCheck() {
    this(Map.of());
  }

  /**
   * A check that additionally implements other definitions with the same parameter, e.g. off-core's
   * Appendix A fixture definition in a test configuration (PROJ-9 AC-3). The shipped registry never
   * uses this constructor.
   *
   * @param additionalDefinitions the definitions and the bytes of their documents
   */
  public SchemaConformityCheck(Map<ArtifactRef, byte[]> additionalDefinitions) {
    super(
        ID,
        OfeDefinitions.SCHEMA_CONFORMITY,
        OfeDefinitions.SCHEMA_CONFORMITY_RESOURCE,
        additionalDefinitions);
  }

  @Override
  public CheckResult execute(CheckContext context) throws Exception {
    Opened opened = Datasets.open(context.snapshot());
    if (opened instanceof Opened.Refused refused) {
      return refused(refused.limitation());
    }
    try (DatasetReader reader = ((Opened.Ready) opened).reader()) {
      Optional<byte[]> bytes = schemaRef(context).flatMap(context::artifact);
      if (bytes.isEmpty()) {
        return refused(CheckLimitation.SCHEMA_NOT_AVAILABLE);
      }
      SchemaCompiler.Result compiled = SchemaCompiler.compile(bytes.get());
      if (compiled instanceof SchemaCompiler.Rejected rejected) {
        return refused(rejected.limitation());
      }
      CompiledSchema schema = ((SchemaCompiler.Compiled) compiled).schema();
      return validate(reader, schema, context);
    }
  }

  private static Optional<ArtifactRef> schemaRef(CheckContext context) {
    JsonValue value = context.parameters().get("schema").orElse(null);
    if (value == null) {
      return Optional.empty();
    }
    Validation<ArtifactRef> ref = ArtifactRef.read(value);
    return ref.isValid() ? Optional.of(ref.value()) : Optional.empty();
  }

  private static CheckResult validate(
      DatasetReader reader, CompiledSchema schema, CheckContext context) throws Exception {
    RecordConverter converter =
        new RecordConverter(reader.columns(), schema.declaredTypes(), reader.textual());
    ValidationLog log = new ValidationLog();
    List<RecordConverter.ConversionError> conversion = new ArrayList<>();
    List<String[]> found = new ArrayList<>();
    try {
      while (reader.next()) {
        if (Thread.interrupted()) {
          throw new InterruptedException("deadline");
        }
        conversion.clear();
        ObjectNode record = converter.convert(reader, conversion);
        List<Error> errors = schema.validate(record);
        found.clear();
        conversion.forEach(e -> found.add(new String[] {e.pointer(), e.keyword()}));
        for (Error error : errors) {
          found.add(new String[] {pointer(error), keyword(error)});
        }
        found.sort(Comparator.<String[], String>comparing(e -> e[0]).thenComparing(e -> e[1]));
        log.record(found.isEmpty());
        long position = reader.position();
        for (String[] e : found) {
          log.error(position, e[0], e[1]);
        }
      }
    } catch (UnreadableDatasetException e) {
      return refused(CheckLimitation.UNREADABLE_DATASET);
    } catch (CompiledSchema.SchemaFailure e) {
      return refused(e.limitation());
    }
    if (log.records() == 0) {
      return CheckResult.test(Outcome.INAPPLICABLE);
    }
    Files.write(context.outputDirectory().resolve(LOG_FILE), log.toBytes());
    Outcome outcome = log.invalidRecords() == 0 ? Outcome.PASSED : Outcome.FAILED;
    return CheckResult.test(outcome)
        .withEvidence(
            List.of(
                new EvidenceFile(LOG_FILE, "application/json", EvidenceRole.LOG, LOG_DESCRIPTION)));
  }

  /** The instance location, extended by the property for property-level keywords. */
  private static String pointer(Error error) {
    String pointer =
        error.getInstanceLocation() == null ? "" : error.getInstanceLocation().toString();
    String property = error.getProperty();
    if (property != null && pointer.isEmpty()) {
      return JsonPointer.append(pointer, property);
    }
    return pointer;
  }

  private static String keyword(Error error) {
    String keyword = error.getKeyword();
    return keyword == null ? "" : keyword;
  }

  private static CheckResult refused(CheckLimitation limitation) {
    CheckResult.Test result =
        switch (limitation) {
          case UNSUPPORTED_SNAPSHOT, UNSUPPORTED_FORMAT, AMBIGUOUS_DATASET ->
              CheckResult.test(Outcome.UNTESTED);
          case SCHEMA_REF_UNRESOLVED, SCHEMA_UNSUPPORTED ->
              CheckResult.cantTell(ResultReason.INCONCLUSIVE);
          default -> CheckResult.cantTell(ResultReason.EXECUTION_ERROR);
        };
    return result.withLimitations(List.of(limitation.line()));
  }
}
