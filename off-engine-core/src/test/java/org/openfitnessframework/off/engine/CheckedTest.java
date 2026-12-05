package org.openfitnessframework.off.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class CheckedTest {

  @Test
  void okAndFailed() {
    Checked<String> ok = Checked.ok("a");
    assertThat(ok.isOk()).isTrue();
    assertThat(ok.map(String::length).value()).isEqualTo(1);
    assertThat(ok.toString()).isEqualTo("Checked[a]");

    Checked<String> failed = Checked.failed(OfeCode.INVALID_KEY, "file k", "bad");
    assertThat(failed.isOk()).isFalse();
    assertThat(failed.map(String::length).problems()).isEqualTo(failed.problems());
    assertThat(failed.toString()).contains("INVALID_KEY [file k]: bad");
    assertThatThrownBy(failed::value).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> Checked.failed(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
