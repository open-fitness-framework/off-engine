package org.openfitnessframework.off.engine.server.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** {@link HealthToken} (PROJ-3 AC-3, AC-14, EC-2). */
class HealthTokenTest {

  private final HealthToken token = new HealthToken("test-health-token");

  @Test
  void acceptsOnlyTheBearerToken() {
    assertThat(token.isConfigured()).isTrue();
    assertThat(token.accepts("Bearer test-health-token")).isTrue();
    assertThat(token.accepts("bearer test-health-token")).isTrue();
    assertThat(token.accepts(null)).isFalse();
    assertThat(token.accepts("")).isFalse();
    assertThat(token.accepts("Bearer ")).isFalse();
    assertThat(token.accepts("Bearer test-health-toke")).isFalse();
    assertThat(token.accepts("Bearer test-health-token-and-more")).isFalse();
    assertThat(token.accepts("Basic test-health-token")).isFalse();
    assertThat(token.accepts("test-health-token")).isFalse();
  }

  @Test
  void withoutATokenNothingIsAccepted() {
    HealthToken none = new HealthToken(null);
    assertThat(none.isConfigured()).isFalse();
    assertThat(none.accepts("Bearer ")).isFalse();
    assertThat(none.accepts("Bearer anything")).isFalse();
    assertThat(new HealthToken("").accepts("Bearer ")).isFalse();
  }
}
