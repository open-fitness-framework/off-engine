package org.openfitnessframework.off.engine.evidence;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * Whether and where evidence is published, and the size limits (PROJ-8).
 *
 * @param baseUrl the base URL of published evidence files ({@code href} = base URL + SHA-256 hex),
 *     or {@code null}: evidence is off, evidence files are discarded and reports carry {@code
 *     "evidence": []}
 * @param limits the size limits
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §6.4</a>
 */
public record EvidenceSettings(@Nullable String baseUrl, SizeLimits limits) {

  /**
   * Checks the components.
   *
   * @throws IllegalArgumentException if {@code baseUrl} is not a valid evidence base URL
   */
  public EvidenceSettings {
    Objects.requireNonNull(limits, "limits");
    if (baseUrl != null && checkBaseUrl(baseUrl) != null) {
      throw new IllegalArgumentException("invalid evidence base URL: " + checkBaseUrl(baseUrl));
    }
  }

  /**
   * Evidence off with the default limits.
   *
   * @return the settings
   */
  public static EvidenceSettings off() {
    return new EvidenceSettings(null, SizeLimits.defaults());
  }

  /**
   * Whether evidence is on.
   *
   * @return {@code true} if a base URL is configured
   */
  public boolean isOn() {
    return baseUrl != null;
  }

  /**
   * Reads {@code evidenceBaseUrl} and the four limits.
   *
   * @param config the merged configuration
   * @return the settings, or every problem ({@link OfeCode#INVALID_EVIDENCE_BASE_URL}, {@link
   *     OfeCode#INVALID_CONFIG})
   */
  public static Checked<EvidenceSettings> from(EffectiveConfig config) {
    List<Problem> problems = new ArrayList<>();
    Setting base = config.get(ConfigKey.EVIDENCE_BASE_URL);
    String baseUrl = null;
    if (base != null) {
      baseUrl = base.value().strip();
      String problem = checkBaseUrl(baseUrl);
      if (problem != null) {
        problems.add(
            new Problem(
                OfeCode.INVALID_EVIDENCE_BASE_URL,
                base.source(),
                ConfigKey.EVIDENCE_BASE_URL.fileName() + " " + problem));
      }
    }
    Checked<SizeLimits> limits = SizeLimits.from(config);
    problems.addAll(limits.problems());
    return problems.isEmpty()
        ? Checked.ok(new EvidenceSettings(baseUrl, limits.value()))
        : Checked.failed(problems);
  }

  /**
   * Checks an evidence base URL.
   *
   * @param value the value
   * @return what is wrong with it, or {@code null} if it is valid
   */
  public static @Nullable String checkBaseUrl(String value) {
    if (!Uris.checkHttps(value, "/" + ConfigKey.EVIDENCE_BASE_URL.fileName()).isValid()) {
      return "must be an HTTPS URL";
    }
    URI uri;
    try {
      uri = new URI(value);
    } catch (URISyntaxException e) {
      return "must be an HTTPS URL";
    }
    if (!"https".equals(uri.getScheme()) || uri.getRawAuthority() == null) {
      return "must be an HTTPS URL";
    }
    if (uri.getRawUserInfo() != null || value.indexOf('@') >= 0) {
      return "must not contain user info";
    }
    if (uri.getRawQuery() != null || value.indexOf('?') >= 0) {
      return "must not contain a query";
    }
    if (uri.getRawFragment() != null || value.indexOf('#') >= 0) {
      return "must not contain a fragment";
    }
    if (!value.endsWith("/")) {
      return "must end with /";
    }
    return null;
  }
}
