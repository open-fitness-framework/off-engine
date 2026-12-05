package org.openfitnessframework.off.engine.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The merged configuration before validation: for every setting that is set anywhere, the value of
 * the source that wins (file → environment → options).
 *
 * @param configFile the YAML file that was read, or {@code null} if none was configured
 * @param settings the set values by key
 */
public record EffectiveConfig(@Nullable Path configFile, Map<ConfigKey, Setting> settings) {

  /** Copies the settings. */
  public EffectiveConfig {
    settings =
        settings.isEmpty()
            ? Map.of()
            : Collections.unmodifiableMap(new EnumMap<ConfigKey, Setting>(settings));
  }

  /**
   * The setting for a key.
   *
   * @param key the key
   * @return the setting, or {@code null} if it is not set
   */
  public @Nullable Setting get(ConfigKey key) {
    return settings.get(key);
  }
}
