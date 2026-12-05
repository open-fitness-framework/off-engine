package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.evidence.EvidenceSettings;
import org.openfitnessframework.off.engine.evidence.SizeLimits;
import org.openfitnessframework.off.engine.keys.HistoryEntry;
import org.openfitnessframework.off.engine.keys.KeyHistory;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.SigningKey;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** {@code ofe config}: the effective configuration. */
@Command(
    name = "config",
    description = "Show the effective configuration.",
    subcommands = {ConfigCommand.Show.class})
final class ConfigCommand {

  /**
   * {@code ofe config show}: every effective value and its source (the size limits with their
   * defaults), whether evidence is on, and for keys only paths, {@code kid} and thumbprint, never
   * key material. Exits 2 if a value is invalid (the values are still printed).
   */
  @Command(
      name = "show",
      description = {
        "Print every effective configuration value and its source.",
        "For keys only paths, kid and thumbprint are shown, never key material."
      })
  static final class Show implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin ConfigOptions options = new ConfigOptions();

    @Option(names = "--json", description = "Print one JSON document.")
    boolean json;

    @Override
    public Integer call() {
      EffectiveConfig config = CliSupport.loadConfig(spec, options);
      List<Setting> settings = new ArrayList<>(IssuerConfig.effectiveSettings(config));
      for (Setting limit : SizeLimits.effectiveSettings(config)) {
        if (config.get(limit.key()) == null) {
          settings.add(limit);
        }
      }
      List<Problem> problems = new ArrayList<>();
      Checked<EvidenceSettings> evidence = EvidenceSettings.from(config);
      problems.addAll(evidence.problems());
      String evidenceLine = evidenceLine(config);
      SigningKey key = null;
      KeyHistory history = null;
      Checked<IssuerConfig> issuerConfig = IssuerConfig.from(config);
      if (issuerConfig.isOk()) {
        IssuerConfig valid = issuerConfig.value();
        KeyStore store = CliSupport.keyStore(spec);
        if (valid.signingKey() != null) {
          Checked<SigningKey> loaded = store.loadSigningKey(valid.signingKey(), valid.issuer());
          problems.addAll(loaded.problems());
          key = loaded.isOk() ? loaded.value() : null;
        }
        Checked<KeyHistory> loadedHistory = store.loadHistory(valid.keyHistory(), valid.issuer());
        problems.addAll(loadedHistory.problems());
        history = loadedHistory.isOk() && valid.keyHistory() != null ? loadedHistory.value() : null;
      } else {
        // config show does not need an issuer; every other problem counts.
        issuerConfig.problems().stream()
            .filter(p -> p.code() != OfeCode.ISSUER_MISSING)
            .forEach(problems::add);
      }
      PrintWriter out = spec.commandLine().getOut();
      if (json) {
        out.println(
            CliSupport.json(toJson(config, settings, evidenceLine, key, history, problems)));
      } else {
        print(out, config, settings, evidenceLine, key, history);
      }
      if (!problems.isEmpty()) {
        throw new ProblemsException(problems);
      }
      return 0;
    }

    /** {@code off}, or {@code on (<base URL>)}. */
    private static String evidenceLine(EffectiveConfig config) {
      Setting base = config.get(ConfigKey.EVIDENCE_BASE_URL);
      return base == null ? "off" : "on (" + base.value().strip() + ")";
    }

    private static void print(
        PrintWriter out,
        EffectiveConfig config,
        List<Setting> settings,
        String evidenceLine,
        @Nullable SigningKey key,
        @Nullable KeyHistory history) {
      out.println("config file: " + (config.configFile() == null ? "(none)" : config.configFile()));
      Map<String, Setting> byName = new LinkedHashMap<>();
      settings.forEach(s -> byName.put(s.key().fileName(), s));
      for (ConfigKey configKey : ConfigKey.values()) {
        Setting setting = byName.get(configKey.fileName());
        out.println(
            configKey.fileName()
                + " = "
                + (setting == null
                    ? "(not set)"
                    : setting.value() + "  [" + setting.source() + "]"));
      }
      out.println("evidence: " + evidenceLine);
      if (key != null) {
        out.println("signing key: kid " + key.kid() + ", thumbprint " + key.thumbprint());
      }
      if (history != null) {
        out.println("key history: " + history.entries().size() + " previous key(s)");
        for (HistoryEntry entry : history.entries()) {
          out.println("  kid " + entry.kid() + ", thumbprint " + entry.thumbprint());
        }
      }
    }

    private static JsonValue toJson(
        EffectiveConfig config,
        List<Setting> settings,
        String evidenceLine,
        @Nullable SigningKey key,
        @Nullable KeyHistory history,
        List<Problem> problems) {
      Map<String, JsonValue> values = new LinkedHashMap<>();
      for (Setting setting : settings) {
        values.put(
            setting.key().fileName(),
            CliSupport.object(
                Map.of(
                    "value",
                    CliSupport.string(setting.value()),
                    "source",
                    CliSupport.string(setting.source()))));
      }
      Map<String, JsonValue> root = new LinkedHashMap<>();
      if (config.configFile() != null) {
        root.put("configFile", CliSupport.string(config.configFile().toString()));
      }
      root.put("settings", CliSupport.object(values));
      root.put("evidence", CliSupport.string(evidenceLine.startsWith("on") ? "on" : "off"));
      if (key != null) {
        root.put(
            "signingKey",
            CliSupport.object(
                Map.of(
                    "path", CliSupport.string(key.file().toString()),
                    "kid", CliSupport.string(key.kid()),
                    "thumbprint", CliSupport.string(key.thumbprint()))));
      }
      if (history != null) {
        List<JsonValue> entries = new ArrayList<>();
        for (HistoryEntry entry : history.entries()) {
          entries.add(
              CliSupport.object(
                  Map.of(
                      "kid", CliSupport.string(entry.kid()),
                      "thumbprint", CliSupport.string(entry.thumbprint()))));
        }
        root.put("keyHistory", CliSupport.object(Map.of("keys", new JsonArray(entries))));
      }
      root.put("problems", CliSupport.problemsJson(problems));
      return CliSupport.object(root);
    }
  }
}
