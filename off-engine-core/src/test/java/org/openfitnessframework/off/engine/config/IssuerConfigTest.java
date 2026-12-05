package org.openfitnessframework.off.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

class IssuerConfigTest {

  static Checked<IssuerConfig> from(Map<ConfigKey, String> options) {
    return IssuerConfig.from(ConfigLoader.load(Map.of(), null, options).value());
  }

  @Test
  void defaultsDeriveFromTheIssuer() {
    IssuerConfig config = from(Map.of(ConfigKey.ISSUER, "https://issuer.example")).value();
    assertThat(config.issuer()).isEqualTo("https://issuer.example");
    assertThat(config.reportIdBase()).isEqualTo("https://issuer.example/reports/");
    assertThat(config.operator()).isEqualTo("https://issuer.example");
    assertThat(config.validFor()).isNull();
    assertThat(config.signingKey()).isNull();
    assertThat(config.keyHistory()).isNull();
  }

  @Test
  void trailingSlashIsNotDoubled() {
    assertThat(IssuerConfig.defaultReportIdBase("https://issuer.example/ofe/"))
        .isEqualTo("https://issuer.example/ofe/reports/");
  }

  @Test
  void explicitValuesAreKept() {
    IssuerConfig config =
        from(Map.of(
                ConfigKey.ISSUER, "https://issuer.example",
                ConfigKey.REPORT_ID_BASE, "https://reports.example/r/",
                ConfigKey.OPERATOR, "urn:example:operator",
                ConfigKey.VALID_FOR, "P90D",
                ConfigKey.SIGNING_KEY, "/keys/current.jwk",
                ConfigKey.KEY_HISTORY, "/keys/history.json"))
            .value();
    assertThat(config.reportIdBase()).isEqualTo("https://reports.example/r/");
    assertThat(config.operator()).isEqualTo("urn:example:operator");
    assertThat(java.util.Objects.requireNonNull(config.validFor()).text()).isEqualTo("P90D");
    assertThat(config.signingKey()).isEqualTo(Path.of("/keys/current.jwk"));
    assertThat(config.keyHistory()).isEqualTo(Path.of("/keys/history.json"));
  }

  @Test
  void missingIssuerIsNeverInvented() {
    Checked<IssuerConfig> config = from(Map.of(ConfigKey.OPERATOR, "urn:x:y"));
    assertThat(config.problems()).extracting(Problem::code).containsExactly(OfeCode.ISSUER_MISSING);
    assertThat(IssuerConfig.effectiveSettings(ConfigLoader.load(Map.of(), null, Map.of()).value()))
        .isEmpty();
  }

  @Test
  void issuerMustBeHttpsWithoutFragment() {
    assertThat(from(Map.of(ConfigKey.ISSUER, "http://issuer.example")).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_URI);
    assertThat(from(Map.of(ConfigKey.ISSUER, "issuer")).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_URI);
    assertThat(from(Map.of(ConfigKey.ISSUER, "https://issuer.example#x")).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.FRAGMENT_NOT_ALLOWED);
  }

  @Test
  void reportIdBaseMustBeHttpsWithoutFragment() {
    assertThat(
            from(Map.of(
                    ConfigKey.ISSUER, "https://issuer.example",
                    ConfigKey.REPORT_ID_BASE, "http://issuer.example/reports/"))
                .problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_URI);
    assertThat(
            from(Map.of(
                    ConfigKey.ISSUER, "https://issuer.example",
                    ConfigKey.REPORT_ID_BASE, "https://issuer.example/reports#"))
                .problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.FRAGMENT_NOT_ALLOWED);
  }

  @Test
  void operatorMustBeAbsolute() {
    assertThat(
            from(Map.of(ConfigKey.ISSUER, "https://issuer.example", ConfigKey.OPERATOR, "relative"))
                .problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.INVALID_URI);
  }

  @Test
  void allInvalidValuesAreReportedAtOnceWithTheirSources() {
    Checked<IssuerConfig> config =
        IssuerConfig.from(
            ConfigLoader.load(
                    Map.of("OFE_ISSUER", "http://issuer.example", "OFE_VALID_FOR", "P-1D"),
                    null,
                    Map.of(
                        ConfigKey.REPORT_ID_BASE, "ftp://x",
                        ConfigKey.OPERATOR, "no uri"))
                .value());
    assertThat(config.problems())
        .extracting(Problem::code, Problem::source)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(OfeCode.INVALID_URI, "environment OFE_ISSUER"),
            org.assertj.core.groups.Tuple.tuple(OfeCode.INVALID_URI, "option --report-id-base"),
            org.assertj.core.groups.Tuple.tuple(OfeCode.INVALID_URI, "option --operator"),
            org.assertj.core.groups.Tuple.tuple(
                OfeCode.INVALID_DURATION, "environment OFE_VALID_FOR"));
  }

  @Test
  void effectiveSettingsNameTheDefaults() {
    assertThat(
            IssuerConfig.effectiveSettings(
                ConfigLoader.load(Map.of("OFE_ISSUER", "https://i.example"), null, Map.of())
                    .value()))
        .containsExactly(
            new Setting(ConfigKey.ISSUER, "https://i.example", "environment OFE_ISSUER"),
            new Setting(
                ConfigKey.REPORT_ID_BASE,
                "https://i.example/reports/",
                IssuerConfig.DEFAULT_FROM_ISSUER),
            new Setting(ConfigKey.OPERATOR, "https://i.example", IssuerConfig.DEFAULT_FROM_ISSUER));
  }
}
