package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.checks.completeness.internal.Ratio;

/** The completeness plug-in (PROJ-9 AC-16) and the ratio (AC-13). */
@SuppressWarnings("NullAway") // the plug-in ignores the report context
class CompletenessPluginTest {

  private final AttributeCompletenessCheck check = new AttributeCompletenessCheck();
  private final DefinitionPlugin plugin =
      check.definitionPlugin(OfeDefinitions.ATTRIBUTE_COMPLETENESS).orElseThrow();
  private final AssertionDefinition definition =
      CheckHarness.definition(check, OfeDefinitions.ATTRIBUTE_COMPLETENESS);

  private static AssertionRecord record(
      ExecutionStatus status,
      @Nullable String value,
      @Nullable JsonValue eligible,
      @Nullable JsonValue present) {
    Map<String, JsonValue> details = new LinkedHashMap<>();
    if (eligible != null) {
      details.put("eligibleRecords", eligible);
    }
    if (present != null) {
      details.put("presentRecords", present);
    }
    AssertionRecord.Builder builder =
        AssertionRecord.builder()
            .id("c")
            .kind(RecordKind.MEASUREMENT)
            .definition(OfeDefinitions.ATTRIBUTE_COMPLETENESS)
            .parameters(new JsonObject(Map.of("attribute", new JsonString("height"))))
            .executionStatus(status)
            .details(details.isEmpty() ? null : new JsonObject(details))
            .evidence(List.of())
            .limitations(List.of());
    if (value != null) {
      builder.value(
          new TypedValue(ValueType.DECIMAL, value, "http://qudt.org/vocab/unit/UNITLESS"));
    }
    var built = builder.build();
    assertThat(built.violations()).isEmpty();
    return built.value();
  }

  private List<String> problems(AssertionRecord record) {
    return plugin.checkRecord(record, definition, null).stream()
        .peek(v -> assertThat(v.code()).isEqualTo(ViolationCode.INVALID_VALUE))
        .map(Violation::pointer)
        .toList();
  }

  private static JsonString s(String text) {
    return new JsonString(text);
  }

  @Test
  void consistentRecordsPass() {
    assertThat(plugin.definition()).isEqualTo(OfeDefinitions.ATTRIBUTE_COMPLETENESS);
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0.987", s("1000"), s("987")))).isEmpty();
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0.666666666666", s("3"), s("2"))))
        .isEmpty();
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0.9870", s("1000"), s("987"))))
        .isEmpty();
    assertThat(problems(record(ExecutionStatus.INCONCLUSIVE, null, s("0"), s("0")))).isEmpty();
    assertThat(problems(record(ExecutionStatus.ERROR, null, null, null))).isEmpty();
    assertThat(problems(record(ExecutionStatus.COMPLETED, "1", null, null))).isEmpty();
  }

  @Test
  void aValueThatDiffersFromTheTruncatedRatioIsInvalid() {
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0.98", s("1000"), s("987"))))
        .containsExactly("/value");
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0.666666666667", s("3"), s("2"))))
        .containsExactly("/value");
  }

  @Test
  void countsMustBeNonNegativeIntegerStrings() {
    assertThat(problems(record(ExecutionStatus.COMPLETED, "1", new JsonNumber("3"), s("3"))))
        .containsExactly("/details/eligibleRecords");
    assertThat(problems(record(ExecutionStatus.COMPLETED, "1", s("3"), s("-3"))))
        .containsExactly("/details/presentRecords");
    assertThat(problems(record(ExecutionStatus.COMPLETED, "1", s("03"), s("3"))))
        .containsExactly("/details/eligibleRecords");
    assertThat(problems(record(ExecutionStatus.INCONCLUSIVE, null, s("1.0"), s("0"))))
        .containsExactly("/details/eligibleRecords");
  }

  @Test
  void presentMayNotExceedEligibleAndCompletedNeedsRecords() {
    assertThat(problems(record(ExecutionStatus.COMPLETED, "1", s("2"), s("3"))))
        .containsExactly("/details/presentRecords");
    assertThat(problems(record(ExecutionStatus.INCONCLUSIVE, null, s("0"), s("1"))))
        .containsExactly("/details/presentRecords");
    assertThat(problems(record(ExecutionStatus.COMPLETED, "0", s("0"), s("0"))))
        .containsExactly("/details/eligibleRecords");
  }

  @Test
  void theRatioIsTruncatedAndWrittenWithoutTrailingZeros() {
    assertThat(Ratio.text(987, 1000)).isEqualTo("0.987");
    assertThat(Ratio.text(2, 3)).isEqualTo("0.666666666666");
    assertThat(Ratio.text(1, 3)).isEqualTo("0.333333333333");
    assertThat(Ratio.text(999_999_999_999L, 1_000_000_000_000L)).isEqualTo("0.999999999999");
    assertThat(Ratio.text(9_999_999_999_999L, 10_000_000_000_000L)).isEqualTo("0.999999999999");
    assertThat(Ratio.text(5, 5)).isEqualTo("1");
    assertThat(Ratio.text(0, 5)).isEqualTo("0");
    assertThat(Ratio.text(1, 4)).isEqualTo("0.25");
    assertThatThrownBy(() -> Ratio.of(BigInteger.ONE, BigInteger.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Ratio.of(BigInteger.TWO, BigInteger.ONE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Ratio.of(BigInteger.valueOf(-1), BigInteger.ONE))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
