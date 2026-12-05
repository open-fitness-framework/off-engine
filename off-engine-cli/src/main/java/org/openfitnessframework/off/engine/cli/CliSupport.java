package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import picocli.CommandLine.Model.CommandSpec;

/** Shared steps of the commands: configuration, key store, JSON output. */
final class CliSupport {

  private CliSupport() {}

  static Ofe root(CommandSpec spec) {
    return (Ofe) spec.root().userObject();
  }

  static EffectiveConfig loadConfig(CommandSpec spec, ConfigOptions options) {
    Checked<EffectiveConfig> config =
        ConfigLoader.load(root(spec).environment(), options.configFile, options.values());
    return orFail(config);
  }

  /** The validated issuer configuration; every problem ends the command with exit code 2. */
  static IssuerConfig issuerConfig(CommandSpec spec, ConfigOptions options) {
    return orFail(IssuerConfig.from(loadConfig(spec, options)));
  }

  /**
   * The check registry with the built-in checks and the configured plug-in directory; every
   * registry problem ends the command with exit code 2.
   */
  static CheckRegistry checkRegistry(EffectiveConfig config) {
    Setting directory = config.get(ConfigKey.PLUGIN_DIRECTORY);
    return orFail(CheckRegistry.load(directory == null ? null : Path.of(directory.value())));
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
}
