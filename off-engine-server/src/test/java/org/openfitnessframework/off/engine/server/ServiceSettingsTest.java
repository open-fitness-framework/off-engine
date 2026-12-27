package org.openfitnessframework.off.engine.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.download.TestTls;

@SuppressWarnings("NullAway") // the gateway is asserted to be present
class ServiceSettingsTest {

  private static Checked<ServiceSettings> settings(Map<ConfigKey, String> options) {
    return ServiceSettings.from(ConfigLoader.load(Map.of(), null, options).value());
  }

  private static Map<ConfigKey, String> local() {
    Map<ConfigKey, String> options = new EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.CHECKS_RUNNER, "local");
    return options;
  }

  private static Map<ConfigKey, String> gateway() {
    Map<ConfigKey, String> options = local();
    options.put(ConfigKey.GATEWAY_ISSUER, "https://gw.example");
    options.put(ConfigKey.GATEWAY_AUDIENCE, "ofe");
    options.put(ConfigKey.GATEWAY_JWKS_URL, "https://gw.example/jwks");
    options.put(ConfigKey.PUBLIC_BASE_URL, "https://ofe.example/");
    return options;
  }

  private static List<String> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).map(Enum::name).toList();
  }

  @Test
  void withoutAGatewayTheServiceBindsToLoopbackWithDefaults() {
    ServiceSettings s = settings(local()).value();
    assertThat(s.bind()).isEqualTo("127.0.0.1");
    assertThat(s.gateway()).isNull();
    assertThat(s.publicBaseUrl()).isNull();
    assertThat(s.jobQueueSize()).isEqualTo(100);
    assertThat(s.jobWorkers()).isEqualTo(2);
    assertThat(s.jobsPerSubject()).isEqualTo(10);
    assertThat(s.jobRetention()).isEqualTo(Duration.ofHours(24));
    assertThat(s.shutdownGracePeriod()).isEqualTo(Duration.ofSeconds(30));
    assertThat(s).isEqualTo(ServiceSettings.localDefaults());
  }

  @Test
  void theRunnerIsRemoteByDefault() {
    Checked<ServiceSettings> defaults = settings(Map.of());
    assertThat(defaults.isOk()).isTrue();
    assertThat(defaults.value().checksRunner()).isEqualTo(ServiceSettings.RUNNER_REMOTE);
    assertThat(defaults.value().runnerWait()).isEqualTo(Duration.ofMinutes(5));
    Map<ConfigKey, String> wait = local();
    wait.put(ConfigKey.RUNNER_WAIT, "PT10S");
    assertThat(settings(wait).value().runnerWait()).isEqualTo(Duration.ofSeconds(10));
    wait.put(ConfigKey.RUNNER_WAIT, "later");
    assertThat(codes(settings(wait))).containsExactly("INVALID_DURATION");
    Map<ConfigKey, String> other = local();
    other.put(ConfigKey.CHECKS_RUNNER, "elsewhere");
    assertThat(codes(settings(other))).containsExactly("INVALID_CONFIG");
  }

  @Test
  void aNonLoopbackBindIsRefusedWithoutAGateway() {
    for (String bind : List.of("127.0.0.1", "127.1.2.3", "::1", "[::1]", "localhost")) {
      Map<ConfigKey, String> options = local();
      options.put(ConfigKey.BIND, bind);
      assertThat(settings(options).isOk()).as(bind).isTrue();
    }
    for (String bind : List.of("0.0.0.0", "10.0.0.1", "::", "ofe.example", "127.0.0.256")) {
      Map<ConfigKey, String> options = local();
      options.put(ConfigKey.BIND, bind);
      assertThat(codes(settings(options))).as(bind).containsExactly("BIND_NOT_ALLOWED");
    }
    Map<ConfigKey, String> withGateway = gateway();
    withGateway.put(ConfigKey.BIND, "0.0.0.0");
    assertThat(settings(withGateway).value().bind()).isEqualTo("0.0.0.0");
  }

  @Test
  void aGatewayNeedsAllThreeSettingsAndAnHttpsPublicBaseUrl() {
    ServiceSettings s = settings(gateway()).value();
    assertThat(s.bind()).isEqualTo("0.0.0.0");
    assertThat(s.gateway().roleClaim()).isEqualTo("roles");
    assertThat(s.gateway().roleValue()).isEqualTo("ofe:submit");
    assertThat(s.publicBaseUrl()).isEqualTo(URI.create("https://ofe.example/"));

    Map<ConfigKey, String> partial = gateway();
    partial.remove(ConfigKey.GATEWAY_AUDIENCE);
    assertThat(codes(settings(partial))).containsExactly("INVALID_CONFIG");

    Map<ConfigKey, String> noBase = gateway();
    noBase.remove(ConfigKey.PUBLIC_BASE_URL);
    assertThat(codes(settings(noBase))).containsExactly("INVALID_CONFIG");

    for (String base :
        List.of(
            "http://ofe.example/",
            "https://ofe.example",
            "https://ofe.example/?a=1",
            "https://u@ofe.example/",
            "ofe.example/",
            "https://ofe example/")) {
      Map<ConfigKey, String> options = gateway();
      options.put(ConfigKey.PUBLIC_BASE_URL, base);
      assertThat(codes(settings(options))).as(base).containsExactly("INVALID_CONFIG");
    }
    Map<ConfigKey, String> loopbackHttp = local();
    loopbackHttp.put(ConfigKey.PUBLIC_BASE_URL, "http://127.0.0.1:8080/");
    assertThat(settings(loopbackHttp).isOk()).isTrue();

    Map<ConfigKey, String> roles = gateway();
    roles.put(ConfigKey.GATEWAY_ROLE_CLAIM, "groups");
    roles.put(ConfigKey.GATEWAY_ROLE_VALUE, "assessors");
    assertThat(settings(roles).value().gateway().roleClaim()).isEqualTo("groups");
  }

  @Test
  void theJwksUrlMustBeHttpsExceptOnLoopback() {
    for (String url : List.of("http://127.0.0.1:9000/jwks", "https://gw.example/k")) {
      Map<ConfigKey, String> options = gateway();
      options.put(ConfigKey.GATEWAY_JWKS_URL, url);
      assertThat(settings(options).isOk()).as(url).isTrue();
    }
    for (String url :
        List.of("http://gw.example/jwks", "https://u:p@gw.example/k", "https://gw/k#f", "x")) {
      Map<ConfigKey, String> options = gateway();
      options.put(ConfigKey.GATEWAY_JWKS_URL, url);
      assertThat(codes(settings(options))).as(url).containsExactly("INVALID_CONFIG");
    }
  }

  @Test
  void theGatewayCaFileIsReadOnlyWithAGateway() {
    // PROJ-28 AC-2, EC-1, EC-2
    String missing = "/nonexistent/ca.pem";
    Map<ConfigKey, String> without = local();
    without.put(ConfigKey.GATEWAY_CA_FILE, missing);
    assertThat(settings(without).value()).isEqualTo(ServiceSettings.localDefaults());

    assertThat(settings(gateway()).value().gateway().caCertificates()).isEmpty();
    Map<ConfigKey, String> blank = gateway();
    blank.put(ConfigKey.GATEWAY_CA_FILE, "  ");
    assertThat(settings(blank).value().gateway().caCertificates()).isEmpty();

    Map<ConfigKey, String> valid = gateway();
    valid.put(ConfigKey.GATEWAY_CA_FILE, TestTls.get().caPem().toString());
    assertThat(settings(valid).value().gateway().caCertificates())
        .containsExactly(TestTls.get().ca());

    Map<ConfigKey, String> plainHttp = gateway();
    plainHttp.put(ConfigKey.GATEWAY_JWKS_URL, "http://127.0.0.1:9000/jwks");
    plainHttp.put(ConfigKey.GATEWAY_CA_FILE, missing);
    assertThat(codes(settings(plainHttp))).containsExactly("INVALID_CONFIG");
  }

  @Test
  void gatewayCaFileProblemsAreReportedWithTheOthers() {
    // PROJ-28 AC-9
    Map<ConfigKey, String> options = gateway();
    options.put(ConfigKey.GATEWAY_CA_FILE, "/nonexistent/ca.pem");
    options.remove(ConfigKey.GATEWAY_AUDIENCE);
    options.put(ConfigKey.JOB_WORKERS, "0");
    Checked<ServiceSettings> checked = settings(options);
    assertThat(checked.problems())
        .extracting(Problem::message)
        .anyMatch(m -> m.contains("gateway CA file"))
        .anyMatch(m -> m.contains("needed together"))
        .anyMatch(m -> m.contains("jobWorkers"));
  }

  @Test
  void anInvalidJwksUrlOrAnIncompleteGatewayStillCountsAsAGateway() {
    // PROJ-28 AC-9
    Map<ConfigKey, String> options = gateway();
    options.put(ConfigKey.GATEWAY_CA_FILE, "/nonexistent/ca.pem");
    options.put(ConfigKey.GATEWAY_JWKS_URL, "http://gateway.example/jwks");
    options.put(ConfigKey.JOB_WORKERS, "0");
    options.put(ConfigKey.BIND, "0.0.0.0");
    options.remove(ConfigKey.PUBLIC_BASE_URL);
    assertThat(settings(options).problems())
        .extracting(Problem::message)
        .satisfiesExactly(
            m -> assertThat(m).contains("gateway CA file"),
            m -> assertThat(m).contains("gatewayJwksUrl must be an https URL"),
            m -> assertThat(m).contains("publicBaseUrl (OFE_PUBLIC_BASE_URL) is required"),
            m -> assertThat(m).contains("jobWorkers"));

    for (ConfigKey only :
        List.of(ConfigKey.GATEWAY_ISSUER, ConfigKey.GATEWAY_AUDIENCE, ConfigKey.GATEWAY_JWKS_URL)) {
      Map<ConfigKey, String> incomplete = local();
      incomplete.put(only, "https://gw.example");
      incomplete.put(ConfigKey.BIND, "0.0.0.0");
      assertThat(settings(incomplete).problems())
          .as(only.name())
          .extracting(Problem::message)
          .satisfiesExactly(
              m -> assertThat(m).contains("needed together"),
              m -> assertThat(m).contains("publicBaseUrl (OFE_PUBLIC_BASE_URL) is required"));
    }
  }

  @Test
  void limitsAndDurationsAreChecked() {
    Map<ConfigKey, String> options = local();
    options.put(ConfigKey.JOB_QUEUE_SIZE, "5");
    options.put(ConfigKey.JOB_WORKERS, "3");
    options.put(ConfigKey.JOBS_PER_SUBJECT, "4");
    options.put(ConfigKey.JOB_RETENTION, "PT1H");
    options.put(ConfigKey.SHUTDOWN_GRACE_PERIOD, "PT0S");
    ServiceSettings s = settings(options).value();
    assertThat(List.of(s.jobQueueSize(), s.jobWorkers(), s.jobsPerSubject()))
        .containsExactly(5, 3, 4);
    assertThat(s.shutdownGracePeriod()).isZero();

    Map<ConfigKey, String> bad = local();
    bad.put(ConfigKey.JOB_QUEUE_SIZE, "0");
    bad.put(ConfigKey.JOB_WORKERS, "many");
    bad.put(ConfigKey.JOBS_PER_SUBJECT, "-1");
    bad.put(ConfigKey.JOB_RETENTION, "PT0S");
    bad.put(ConfigKey.SHUTDOWN_GRACE_PERIOD, "soon");
    assertThat(codes(settings(bad)))
        .containsExactly(
            "INVALID_CONFIG",
            "INVALID_CONFIG",
            "INVALID_CONFIG",
            "INVALID_DURATION",
            "INVALID_DURATION");
  }

  @Test
  void theRecordRefusesImpossibleValues() {
    assertThatThrownBy(() ->
            new ServiceSettings(
                "127.0.0.1",
                null,
                null,
                "local",
                0,
                1,
                1,
                Duration.ofHours(1),
                Duration.ZERO,
                Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ServiceSettings(
                "127.0.0.1",
                null,
                null,
                "local",
                1,
                1,
                1,
                Duration.ZERO,
                Duration.ZERO,
                Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ServiceSettings(
                "127.0.0.1",
                null,
                null,
                "local",
                1,
                1,
                1,
                Duration.ofHours(1),
                Duration.ZERO,
                Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
