package org.openfitnessframework.off.engine.config;

import java.util.Objects;

/**
 * One effective configuration value and where it came from.
 *
 * @param key the setting
 * @param value the value as text (paths already resolved)
 * @param source the source, e.g. {@code option --issuer}, {@code environment OFE_ISSUER}, {@code
 *     file /etc/ofe.yaml} or {@code default (from issuer)}
 */
public record Setting(ConfigKey key, String value, String source) {

  /** Checks that no component is {@code null}. */
  public Setting {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(value, "value");
    Objects.requireNonNull(source, "source");
  }
}
