package org.openfitnessframework.off.engine.checks.completeness;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.checks.CheckLimitation;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.checks.completeness.internal.CompletenessPlugin;
import org.openfitnessframework.off.engine.checks.completeness.internal.Ratio;
import org.openfitnessframework.off.engine.checks.input.internal.DatasetReader;
import org.openfitnessframework.off.engine.checks.input.internal.Datasets;
import org.openfitnessframework.off.engine.checks.input.internal.Opened;
import org.openfitnessframework.off.engine.checks.input.internal.UnreadableDatasetException;
import org.openfitnessframework.off.engine.checks.internal.BuiltInCheck;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * Attribute completeness (PROJ-9): the share of records of a CSV or GeoPackage snapshot whose
 * attribute named by the {@code attribute} parameter is present (OFF 0.3 §7.3).
 *
 * <p>Implements {@link OfeDefinitions#ATTRIBUTE_COMPLETENESS}; its {@code interpretation} and
 * {@code indeterminateCases} state every rule. In short: a value is missing if it is SQL {@code
 * NULL}, an empty CSV field or an empty string; every record is eligible; the value is {@code
 * presentRecords / eligibleRecords} truncated to 12 decimal places, with both counts as details. No
 * evidence file is written. Supplies a {@link DefinitionPlugin} that checks value and counts.
 */
public final class AttributeCompletenessCheck extends BuiltInCheck {

  /** The check id (PROJ-9 AC-26). */
  public static final String ID =
      "https://open-fitness-framework.org/ofe/checks/attribute-completeness";

  /** The unit of the value. */
  public static final String UNITLESS = "http://qudt.org/vocab/unit/UNITLESS";

  /** The shipped check: the published definition only. */
  public AttributeCompletenessCheck() {
    this(Map.of());
  }

  /**
   * A check that additionally implements other definitions with the same parameter, e.g. off-core's
   * Appendix A fixture definition in a test configuration (PROJ-9 AC-3). The shipped registry never
   * uses this constructor.
   *
   * @param additionalDefinitions the definitions and the bytes of their documents
   */
  public AttributeCompletenessCheck(Map<ArtifactRef, byte[]> additionalDefinitions) {
    super(
        ID,
        OfeDefinitions.ATTRIBUTE_COMPLETENESS,
        OfeDefinitions.ATTRIBUTE_COMPLETENESS_RESOURCE,
        additionalDefinitions);
  }

  @Override
  public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
    return definitions().contains(definition)
        ? Optional.of(new CompletenessPlugin(definition))
        : Optional.empty();
  }

  @Override
  public CheckResult execute(CheckContext context) throws Exception {
    JsonValue parameter = context.parameters().get("attribute").orElse(null);
    if (!(parameter instanceof JsonString attribute)) {
      throw new IllegalArgumentException("the attribute parameter is not a string");
    }
    Opened opened = Datasets.open(context.snapshot());
    if (opened instanceof Opened.Refused refused) {
      return refused(refused.limitation());
    }
    long eligible = 0;
    long present = 0;
    try (DatasetReader reader = ((Opened.Ready) opened).reader()) {
      int column = reader.columns().indexOf(attribute.value());
      if (column < 0) {
        return refused(CheckLimitation.ATTRIBUTE_NOT_FOUND);
      }
      while (reader.next()) {
        if (Thread.interrupted()) {
          throw new InterruptedException("deadline");
        }
        eligible++;
        if (isPresent(reader.value(column))) {
          present++;
        }
      }
    } catch (UnreadableDatasetException e) {
      return refused(CheckLimitation.UNREADABLE_DATASET);
    }
    JsonObject details =
        new JsonObject(
            Map.of(
                "eligibleRecords", new JsonString(Long.toString(eligible)),
                "presentRecords", new JsonString(Long.toString(present))));
    if (eligible == 0) {
      return CheckResult.measurement(ExecutionStatus.INCONCLUSIVE).withDetails(details);
    }
    TypedValue value = new TypedValue(ValueType.DECIMAL, Ratio.text(present, eligible), UNITLESS);
    return CheckResult.completed(value).withDetails(details);
  }

  /** Missing: SQL {@code NULL}, an empty CSV field or an empty string. */
  private static boolean isPresent(@Nullable Object value) {
    return value != null && !"".equals(value);
  }

  private static CheckResult refused(CheckLimitation limitation) {
    ExecutionStatus status =
        switch (limitation) {
          case UNSUPPORTED_SNAPSHOT, UNSUPPORTED_FORMAT, AMBIGUOUS_DATASET ->
              ExecutionStatus.NOT_EXECUTED;
          default -> ExecutionStatus.ERROR;
        };
    return CheckResult.measurement(status).withLimitations(List.of(limitation.line()));
  }
}
