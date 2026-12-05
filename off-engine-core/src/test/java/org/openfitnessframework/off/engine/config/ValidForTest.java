package org.openfitnessframework.off.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

class ValidForTest {

  @ParameterizedTest
  @CsvSource({
    "P90D, 2026-01-01T00:00:00Z, 2026-04-01T00:00:00Z",
    "P1Y, 2028-02-29T10:00:00Z, 2029-02-28T10:00:00Z",
    "P1M, 2026-01-31T00:00:00Z, 2026-02-28T00:00:00Z",
    "P2W, 2026-01-01T00:00:00Z, 2026-01-15T00:00:00Z",
    "PT12H, 2026-01-01T00:00:00Z, 2026-01-01T12:00:00Z",
    "P1DT1H1M1S, 2026-01-01T00:00:00Z, 2026-01-02T01:01:01Z",
    "PT0.5S, 2026-01-01T00:00:00Z, 2026-01-01T00:00:00.500Z",
    "'PT1,25S', 2026-01-01T00:00:00Z, 2026-01-01T00:00:01.250Z"
  })
  void addsCalendarAndTimeParts(String text, String start, String end) {
    ValidFor validFor = ValidFor.parse(text, "test").value();
    assertThat(validFor.addTo(Instant.parse(start))).isEqualTo(Instant.parse(end));
    assertThat(validFor.text()).isEqualTo(text);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"P0D", "PT0S", "P0Y0M", "-P1D", "P", "PT", "P1DT", "1D", "P1.5D", "P1H", "x", ""})
  void zeroNegativeAndMalformedDurationsFail(String text) {
    Checked<ValidFor> parsed = ValidFor.parse(text, "option --valid-for");
    assertThat(parsed.problems())
        .extracting(Problem::code, Problem::source)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(OfeCode.INVALID_DURATION, "option --valid-for"));
  }

  @org.junit.jupiter.api.Test
  void components() {
    ValidFor validFor = ValidFor.parse("P1Y2M3W4DT5H6M7S", "t").value();
    assertThat(validFor.period()).isEqualTo(Period.of(1, 2, 25));
    assertThat(validFor.time()).isEqualTo(Duration.parse("PT5H6M7S"));
  }
}
