package org.openfitnessframework.off.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.engine.binding.BindingCode;

class EngineValidationTest {

  @Test
  void validAndInvalid() {
    EngineValidation<Integer> valid = EngineValidation.valid(1);
    assertThat(valid.isValid()).isTrue();
    assertThat(valid.violations()).isEmpty();
    assertThat(valid.map(i -> i + 1).value()).isEqualTo(2);

    EngineViolation v = EngineViolation.of(BindingCode.EMPTY_SNAPSHOT, "snapshot", "", "empty");
    EngineValidation<Integer> invalid = EngineValidation.invalid(v);
    assertThat(invalid.isValid()).isFalse();
    assertThat(invalid.map(i -> i + 1).violations()).containsExactly(v);
    assertThatThrownBy(invalid::value).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> EngineValidation.invalid(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void offCoreViolationsAreCarriedOverUnchanged() {
    Validation<String> core =
        Validation.invalid(new Violation(ViolationCode.INVALID_URI, "/assetId", "bad"));
    EngineValidation<String> engine = EngineValidation.of(core, "binding");
    assertThat(engine.violations())
        .containsExactly(new EngineViolation("INVALID_URI", "binding", "/assetId", "bad"));
    assertThat(EngineValidation.of(Validation.valid("x"), "binding").value()).isEqualTo("x");
  }
}
