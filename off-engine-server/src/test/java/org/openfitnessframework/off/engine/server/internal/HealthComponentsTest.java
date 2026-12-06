package org.openfitnessframework.off.engine.server.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.runner.RemoteChecks;

/** {@link HealthComponents}: the signing-key (PROJ-3 AC-6) and runner (AC-7, AC-9) components. */
class HealthComponentsTest {

  private static final String JWKS =
      "{\"keys\":[{\"kty\":\"EC\",\"kid\":\"https://ofe.example/issuer#k1\"},{\"kty\":\"EC\","
          + "\"kid\":\"https://ofe.example/issuer#k0\"}]}";

  @Test
  void readsTheKidsOfThePublishedJwks() {
    assertThat(HealthComponents.kids(JWKS))
        .containsExactlyInAnyOrder(
            "https://ofe.example/issuer#k1", "https://ofe.example/issuer#k0");
    assertThat(HealthComponents.kids("not json")).isEmpty();
    assertThat(HealthComponents.kids("{\"keys\":[{\"kid\":1}]}")).isEmpty();
  }

  @Test
  void theSigningKeyIsUpOnlyWhenItLoadsAndItsKidIsPublished() {
    Set<String> published = HealthComponents.kids(JWKS);
    assertThat(HealthComponents.signingKey(() -> "https://ofe.example/issuer#k1", published))
        .isNull();
    assertThat(HealthComponents.signingKey(() -> "https://ofe.example/issuer#k9", published))
        .isEqualTo("kid not in JWKS");
    assertThat(HealthComponents.signingKey(() -> null, published)).isEqualTo("key not loadable");
    assertThat(HealthComponents.signingKey(null, published)).isNull();
    assertThat(HealthComponents.signingKey(null, Set.of())).isEqualTo("kid not in JWKS");
  }

  @Test
  void anUnansweredRunnerPingIsReportedAsTimeout() {
    assertThat(HealthComponents.runnerError(RemoteChecks.Probe.READY)).isNull();
    assertThat(HealthComponents.runnerError(RemoteChecks.Probe.NOT_CONNECTED))
        .isEqualTo("not connected");
    assertThat(HealthComponents.runnerError(RemoteChecks.Probe.HELLO_MISMATCH))
        .isEqualTo("hello mismatch");
    assertThat(HealthComponents.runnerError(RemoteChecks.Probe.PING_UNANSWERED))
        .isEqualTo(HealthChecks.TIMEOUT_ERROR)
        .isEqualTo("timeout");
  }
}
