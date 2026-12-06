package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;

class ServicePathsTest {

  private static final URI BASE = URI.create("https://ofe.example.org/");

  @Test
  void anIssuerBelowThePublicBaseUrlIsServedAtItsPath() {
    assertThat(ServicePaths.from(BASE, "https://ofe.example.org/issuer", null).value())
        .isEqualTo(new ServicePaths("/issuer", null));
    assertThat(ServicePaths.from(BASE, "https://OFE.example.org:443/a/b/", null).value())
        .isEqualTo(new ServicePaths("/a/b", null));
    assertThat(ServicePaths.from(BASE, "https://ofe.example.org", null).value().issuerPath())
        .isEqualTo("/");
    assertThat(
            ServicePaths.from(
                    URI.create("https://gw.example.org/ofe/"),
                    "https://gw.example.org/ofe/iss",
                    null)
                .value())
        .isEqualTo(new ServicePaths("/iss", null));
    assertThat(
            ServicePaths.from(BASE, "https://ofe.example.org/.well-known/jwks.json", null)
                .value()
                .issuerPath())
        .isNull();
  }

  @Test
  void anIssuerElsewhereIsNotServedAtItsPath() {
    for (String issuer :
        List.of(
            "https://issuer.example.org/x",
            "http://ofe.example.org/x",
            "https://ofe.example.org:8443/x",
            "https://ofe.example.org/x?y=1")) {
      assertThat(ServicePaths.from(BASE, issuer, null).value().issuerPath()).as(issuer).isNull();
    }
    assertThat(ServicePaths.from(null, "https://ofe.example.org/x", "https://e/").value())
        .isEqualTo(new ServicePaths(null, null));
    assertThat(
            ServicePaths.from(
                    URI.create("https://gw.example.org/ofe/"), "https://gw.example.org/other", null)
                .value()
                .issuerPath())
        .isNull();
  }

  @Test
  void theEvidencePathFollowsTheEvidenceBaseUrl() {
    assertThat(
            ServicePaths.from(
                    BASE, "https://issuer.example.org", "https://ofe.example.org/evidence/")
                .value())
        .isEqualTo(new ServicePaths(null, "/evidence/"));
    assertThat(
            ServicePaths.from(BASE, "https://issuer.example.org", "https://cdn.example.org/e/")
                .value())
        .isEqualTo(new ServicePaths(null, null));
  }

  @Test
  void pathsCollidingWithTheApiStopTheStart() {
    for (String issuer :
        List.of(
            "https://ofe.example.org/v1",
            "https://ofe.example.org/v1/jobs",
            "https://ofe.example.org/livez",
            "https://ofe.example.org/openapi.json")) {
      Checked<ServicePaths> paths = ServicePaths.from(BASE, issuer, null);
      assertThat(paths.isOk()).as(issuer).isFalse();
      assertThat(paths.problems().get(0).code()).isEqualTo(OfeCode.PATH_COLLISION);
    }
    for (String evidence :
        List.of(
            "https://ofe.example.org/",
            "https://ofe.example.org/v1/",
            "https://ofe.example.org/issuer/",
            "https://ofe.example.org/readyz/")) {
      Checked<ServicePaths> paths =
          ServicePaths.from(BASE, "https://ofe.example.org/issuer", evidence);
      assertThat(paths.isOk()).as(evidence).isFalse();
    }
    assertThat(
            ServicePaths.from(BASE, "https://ofe.example.org/e/x", "https://ofe.example.org/e/")
                .isOk())
        .isFalse();
    assertThat(ServicePaths.from(BASE, "https://ofe.example.org/v10", null).isOk()).isTrue();
    assertThat(ServicePaths.from(BASE, "not a uri", null).value().issuerPath()).isNull();
  }
}
