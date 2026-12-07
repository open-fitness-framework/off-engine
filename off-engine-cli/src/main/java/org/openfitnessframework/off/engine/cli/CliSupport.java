package org.openfitnessframework.off.engine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.OfeArtifact;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginJar;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import picocli.CommandLine.Model.CommandSpec;

/** Shared steps of the commands: configuration, key store, JSON output. */
final class CliSupport {

  private CliSupport() {}

  static Ofe root(CommandSpec spec) {
    return (Ofe) spec.root().userObject();
  }

  static EffectiveConfig loadConfig(CommandSpec spec, ConfigOptions options) {
    Ofe root = root(spec);
    java.util.Map<ConfigKey, String> values = options.values();
    if (root.logLevel != null) {
      values.put(ConfigKey.LOG_LEVEL, root.logLevel);
    }
    Checked<EffectiveConfig> config =
        ConfigLoader.load(root.environment(), options.configFile, values);
    EffectiveConfig loaded = orFail(config);
    Ofe.applyLogLevel(loaded.get(ConfigKey.LOG_LEVEL));
    return loaded;
  }

  /** The validated issuer configuration; every problem ends the command with exit code 2. */
  static IssuerConfig issuerConfig(CommandSpec spec, ConfigOptions options) {
    return orFail(IssuerConfig.from(loadConfig(spec, options)));
  }

  /**
   * The check registry with the built-in checks, the configured plug-in directory (joining as
   * {@code loading} says, PROJ-19), the external checks and {@code checksDisable}; every registry
   * problem ends the command with exit code 2.
   */
  static CheckRegistry checkRegistry(EffectiveConfig config, PluginLoading loading) {
    return orFail(CheckRegistry.fromConfig(config, loading));
  }

  /**
   * PROJ-19 AC-18: one {@code checks.plugins_in_process} warning when plug-in JARs are loaded into
   * this process, which holds the signing key; nothing without plug-in JARs.
   *
   * @param registry a registry loaded with {@link PluginLoading#LOAD_CLASSES}
   */
  static void warnPluginsInProcess(CheckRegistry registry) {
    if (registry.pluginJars().isEmpty()) {
      return;
    }
    OfeEvent.CHECKS_PLUGINS_IN_PROCESS
        .line()
        .with("jars", registry.pluginJars().stream().map(PluginJar::describe).toList())
        .log();
  }

  static KeyStore keyStore(CommandSpec spec) {
    Ofe root = root(spec);
    return new KeyStore(root.clock(), root.random());
  }

  static <T> T orFail(Checked<T> checked) {
    if (!checked.isOk()) {
      throw new ProblemsException(checked.problems());
    }
    return checked.value();
  }

  static JsonObject object(Map<String, ? extends JsonValue> members) {
    return new JsonObject(new LinkedHashMap<>(members));
  }

  static JsonString string(String value) {
    return new JsonString(value);
  }

  static JsonArray problemsJson(List<Problem> problems) {
    return new JsonArray(
        problems.stream()
            .map(p ->
                (JsonValue)
                    object(
                        Map.of(
                            "code", string(p.code().name()),
                            "source", string(p.source()),
                            "message", string(p.message()))))
            .toList());
  }

  /** JSON output: JCS, so the same result always gives the same bytes. */
  static String json(JsonValue value) {
    return new String(Jcs.write(value).value(), java.nio.charset.StandardCharsets.UTF_8);
  }

  /**
   * The OFE's own artifact set (PROJ-18 AC-1): manifest format, method, the definitions the OFE
   * ships and the pinned check configuration, if any.
   *
   * @param configuration the check configuration, or {@code null}
   * @return the set
   */
  static ArtifactSet artifactSet(@Nullable CheckConfiguration configuration) {
    List<OfeArtifact> definitions = new ArrayList<>();
    OfeDefinitions.documents()
        .forEach((ref, bytes) -> definitions.add(OfeArtifact.definition(ref, bytes)));
    return ArtifactSet.of(definitions, configuration);
  }
}
