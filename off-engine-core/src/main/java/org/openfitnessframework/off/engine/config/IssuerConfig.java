package org.openfitnessframework.off.engine.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

/**
 * The validated issuer configuration.
 *
 * @param issuer the issuer identity, an HTTPS URI without fragment
 * @param reportIdBase the base of report ids, an HTTPS URI without fragment
 * @param operator the operator, an absolute URI
 * @param validFor the validity of reports, or {@code null} for reports without {@code validUntil}
 * @param signingKey the private signing key file, or {@code null} if not configured
 * @param keyHistory the key history file, or {@code null} if not configured
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.1</a>
 */
public record IssuerConfig(
    String issuer,
    String reportIdBase,
    String operator,
    @Nullable ValidFor validFor,
    @Nullable Path signingKey,
    @Nullable Path keyHistory) {

  /** Source named for values derived from the issuer. */
  public static final String DEFAULT_FROM_ISSUER = "default (from issuer)";

  /** Checks that the required components are not {@code null}. */
  public IssuerConfig {
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(reportIdBase, "reportIdBase");
    Objects.requireNonNull(operator, "operator");
  }

  /**
   * The default report id base for an issuer: {@code <issuer>/reports/}, without doubling a
   * trailing slash.
   *
   * @param issuer the issuer
   * @return the default report id base
   */
  public static String defaultReportIdBase(String issuer) {
    return issuer + (issuer.endsWith("/") ? "" : "/") + "reports/";
  }

  /**
   * The effective settings including the defaults derived from the issuer ({@code reportIdBase},
   * {@code operator}).
   *
   * @param config the merged configuration
   * @return every effective value with its source, in the order of {@link ConfigKey}
   */
  public static List<Setting> effectiveSettings(EffectiveConfig config) {
    Map<ConfigKey, Setting> all = new EnumMap<>(ConfigKey.class);
    all.putAll(config.settings());
    Setting issuer = config.get(ConfigKey.ISSUER);
    if (issuer != null) {
      all.putIfAbsent(
          ConfigKey.REPORT_ID_BASE,
          new Setting(
              ConfigKey.REPORT_ID_BASE, defaultReportIdBase(issuer.value()), DEFAULT_FROM_ISSUER));
      all.putIfAbsent(
          ConfigKey.OPERATOR, new Setting(ConfigKey.OPERATOR, issuer.value(), DEFAULT_FROM_ISSUER));
    }
    return List.copyOf(all.values());
  }

  /**
   * Validates the configuration and reports every invalid value at once.
   *
   * @param config the merged configuration
   * @return the issuer configuration, or all problems, each with its code and source
   */
  public static Checked<IssuerConfig> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    Map<ConfigKey, Setting> settings = new EnumMap<>(ConfigKey.class);
    for (Setting setting : effectiveSettings(config)) {
      settings.put(setting.key(), setting);
    }
    Setting issuer = settings.get(ConfigKey.ISSUER);
    if (issuer == null) {
      problems.add(
          new Problem(
              OfeCode.ISSUER_MISSING,
              "configuration",
              "issuer is not configured; set issuer in the configuration file, "
                  + ConfigKey.ISSUER.environmentName()
                  + " or "
                  + ConfigKey.ISSUER.optionName()
                  + " (the engine never invents an issuer)"));
    } else {
      checkHttpsWithoutFragment(issuer, problems);
    }
    Setting reportIdBase = settings.get(ConfigKey.REPORT_ID_BASE);
    if (reportIdBase != null && !reportIdBase.source().equals(DEFAULT_FROM_ISSUER)) {
      checkHttpsWithoutFragment(reportIdBase, problems);
    }
    Setting operator = settings.get(ConfigKey.OPERATOR);
    if (operator != null
        && !operator.source().equals(DEFAULT_FROM_ISSUER)
        && !Uris.checkAbsolute(operator.value(), "/operator").isValid()) {
      problems.add(
          new Problem(
              OfeCode.INVALID_URI,
              operator.source(),
              "operator must be an absolute URI, found \"" + printable(operator.value()) + "\""));
    }
    ValidFor validFor = null;
    Setting validForSetting = settings.get(ConfigKey.VALID_FOR);
    if (validForSetting != null) {
      Checked<ValidFor> parsed = ValidFor.parse(validForSetting.value(), validForSetting.source());
      if (parsed.isOk()) {
        validFor = parsed.value();
      } else {
        problems.addAll(parsed.problems());
      }
    }
    if (!problems.isEmpty() || issuer == null || reportIdBase == null || operator == null) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        new IssuerConfig(
            issuer.value(),
            reportIdBase.value(),
            operator.value(),
            validFor,
            path(settings.get(ConfigKey.SIGNING_KEY)),
            path(settings.get(ConfigKey.KEY_HISTORY))));
  }

  private static @Nullable Path path(@Nullable Setting setting) {
    return setting == null ? null : Path.of(setting.value());
  }

  private static void checkHttpsWithoutFragment(Setting setting, List<Problem> problems) {
    String name = setting.key().fileName();
    if (!Uris.checkHttps(setting.value(), "/" + name).isValid()) {
      problems.add(
          new Problem(
              OfeCode.INVALID_URI,
              setting.source(),
              name + " must be an HTTPS URI, found \"" + printable(setting.value()) + "\""));
    } else if (setting.value().indexOf('#') >= 0) {
      problems.add(
          new Problem(
              OfeCode.FRAGMENT_NOT_ALLOWED,
              setting.source(),
              name + " must not contain a fragment (#…)"));
    }
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
