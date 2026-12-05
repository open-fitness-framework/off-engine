package org.openfitnessframework.off.engine.checks.completeness.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.value.TypedValue;

/**
 * The consistency rules of attribute completeness (PROJ-9 AC-16), run by off-core on every record
 * of the definition: {@code eligibleRecords} and {@code presentRecords}, where given, must be
 * non-negative integer strings with {@code presentRecords ≤ eligibleRecords}; a {@code completed}
 * record needs at least one eligible record and a value equal to the counts' ratio truncated to 12
 * decimal places. Each violation has the code {@code INVALID_VALUE}; off-core then excludes the
 * record.
 */
public final class CompletenessPlugin implements DefinitionPlugin {

  private static final Pattern COUNT = Pattern.compile("0|[1-9][0-9]*");

  private final ArtifactRef definition;

  /**
   * Creates the plug-in for one definition.
   *
   * @param definition the exact definition reference
   */
  public CompletenessPlugin(ArtifactRef definition) {
    this.definition = Objects.requireNonNull(definition, "definition");
  }

  @Override
  public ArtifactRef definition() {
    return definition;
  }

  @Override
  public List<Violation> checkRecord(
      AssertionRecord record, AssertionDefinition definitionDocument, ReportContext context) {
    List<Violation> violations = new ArrayList<>();
    JsonObject details = record.details();
    BigInteger eligible = count(details, "eligibleRecords", violations);
    BigInteger present = count(details, "presentRecords", violations);
    if (eligible != null && present != null && present.compareTo(eligible) > 0) {
      violations.add(
          new Violation(
              ViolationCode.INVALID_VALUE,
              "/details/presentRecords",
              "presentRecords exceeds eligibleRecords"));
    }
    if (record.executionStatus() != ExecutionStatus.COMPLETED
        || eligible == null
        || present == null
        || !violations.isEmpty()) {
      return violations;
    }
    if (eligible.signum() == 0) {
      violations.add(
          new Violation(
              ViolationCode.INVALID_VALUE,
              "/details/eligibleRecords",
              "a completed measurement needs at least one eligible record"));
      return violations;
    }
    BigDecimal expected = Ratio.of(present, eligible);
    TypedValue value = record.value();
    if (value == null || value.decimalValue().compareTo(expected) != 0) {
      violations.add(
          new Violation(
              ViolationCode.INVALID_VALUE,
              "/value",
              "the value is not presentRecords / eligibleRecords truncated to 12 decimal places"));
    }
    return violations;
  }

  private static @Nullable BigInteger count(
      @Nullable JsonObject details, String name, List<Violation> violations) {
    if (details == null) {
      return null;
    }
    JsonValue member = details.get(name).orElse(null);
    if (member == null) {
      return null;
    }
    if (member instanceof JsonString text && COUNT.matcher(text.value()).matches()) {
      return new BigInteger(text.value());
    }
    violations.add(
        new Violation(
            ViolationCode.INVALID_VALUE,
            "/details/" + name,
            name + " is not a non-negative integer string"));
    return null;
  }
}
