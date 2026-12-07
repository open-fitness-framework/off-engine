package org.openfitnessframework.off.engine.report;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;

/**
 * The check configuration of an OFE instance, pinned at startup: one JSON document {@code {"id":
 * <absolute URI>, "checks": {"<check id>": {…}}}} from the file named by {@code
 * checkConfiguration}. Every report carries its {@link #ref()} as {@code assessment.configuration};
 * each check receives only its own entry.
 *
 * <p>The file is read once; its {@code ArtifactRef} is {@code id} from the file and the SHA-256 of
 * the exact file bytes. Problems stop startup: {@link OfeCode#INVALID_CONFIG} for an unreadable
 * file, invalid JSON, a missing or non-absolute {@code id}, a missing or non-object {@code checks},
 * an entry that is not an object or any other top-level member; {@link
 * OfeCode#UNKNOWN_CHECK_IN_CONFIGURATION} for a check id that is not registered.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §6.2</a>
 */
public final class CheckConfiguration {

  /** The largest accepted file: 16 MiB. */
  public static final int MAX_BYTES = 16 * 1024 * 1024;

  private final ArtifactRef ref;
  private final Map<String, JsonObject> entries;
  private final byte[] bytes;

  private CheckConfiguration(ArtifactRef ref, Map<String, JsonObject> entries, byte[] bytes) {
    this.ref = ref;
    this.entries = Map.copyOf(entries);
    this.bytes = bytes.clone();
  }

  /**
   * Loads the configured check configuration, if one is configured.
   *
   * @param config the merged configuration
   * @param registry the registered checks
   * @return the configuration, empty without {@code checkConfiguration}, or every problem
   */
  public static Checked<Optional<CheckConfiguration>> from(
      EffectiveConfig config, CheckRegistry registry) {
    Setting setting = config.get(ConfigKey.CHECK_CONFIGURATION);
    if (setting == null) {
      return Checked.ok(Optional.empty());
    }
    return load(Path.of(setting.value()), setting.source(), registry).map(Optional::of);
  }

  /**
   * Loads and pins a check configuration file.
   *
   * @param file the file
   * @param source where the path came from, for problems
   * @param registry the registered checks
   * @return the configuration, or every problem
   */
  public static Checked<CheckConfiguration> load(Path file, String source, CheckRegistry registry) {
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(registry, "registry");
    String where = source + " (" + file + ")";
    byte[] bytes;
    try {
      bytes = read(file);
    } catch (NoSuchFileException e) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG, where, "the check configuration file does not exist");
    } catch (IOException e) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG,
          where,
          "the check configuration file cannot be read (" + e.getClass().getSimpleName() + ")");
    }
    if (bytes == null) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG,
          where,
          "the check configuration file is larger than " + MAX_BYTES + " bytes");
    }
    return parse(bytes, where, registry);
  }

  /**
   * Pins a check configuration document.
   *
   * @param bytes the exact document bytes
   * @param where the source for problems
   * @param registry the registered checks
   * @return the configuration, or every problem
   */
  static Checked<CheckConfiguration> parse(byte[] bytes, String where, CheckRegistry registry) {
    Validation<JsonValue> json = OffJson.parse(bytes);
    if (!json.isValid()) {
      // off-core's messages never quote the document; codes and pointers are enough
      Set<String> codes = new TreeSet<>();
      json.violations().forEach(v -> codes.add(v.code().name()));
      return Checked.failed(
          OfeCode.INVALID_CONFIG,
          where,
          "the check configuration is not valid JSON (" + String.join(", ", codes) + ")");
    }
    if (!(json.value() instanceof JsonObject root)) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG, where, "the check configuration must be a JSON object");
    }
    List<Problem> problems = new ArrayList<>();
    for (String name : root.members().keySet()) {
      if (!name.equals("id") && !name.equals("checks")) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                where,
                "unknown member \"" + printable(name) + "\"; allowed are id and checks"));
      }
    }
    String id = null;
    JsonValue idJson = root.members().get("id");
    if (idJson == null) {
      problems.add(new Problem(OfeCode.INVALID_CONFIG, where, "missing member id"));
    } else if (!(idJson instanceof JsonString s) || !Uris.isAbsolute(s.value())) {
      problems.add(new Problem(OfeCode.INVALID_CONFIG, where, "id must be an absolute URI"));
    } else {
      id = s.value();
    }
    Map<String, JsonObject> entries = new LinkedHashMap<>();
    JsonValue checksJson = root.members().get("checks");
    if (checksJson == null) {
      problems.add(new Problem(OfeCode.INVALID_CONFIG, where, "missing member checks"));
    } else if (!(checksJson instanceof JsonObject checks)) {
      problems.add(new Problem(OfeCode.INVALID_CONFIG, where, "checks must be a JSON object"));
    } else {
      for (Map.Entry<String, JsonValue> entry : checks.members().entrySet()) {
        String checkId = entry.getKey();
        if (!(entry.getValue() instanceof JsonObject value)) {
          problems.add(
              new Problem(
                  OfeCode.INVALID_CONFIG,
                  where,
                  "the entry of check " + printable(checkId) + " must be a JSON object"));
          continue;
        }
        if (registry.checks().stream().map(RegisteredCheck::id).noneMatch(checkId::equals)) {
          problems.add(
              new Problem(
                  OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION,
                  where,
                  "check " + printable(checkId) + " is not registered"));
          continue;
        }
        entries.put(checkId, value);
      }
    }
    if (!problems.isEmpty() || id == null) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        new CheckConfiguration(new ArtifactRef(id, Digests.sha256(bytes)), entries, bytes));
  }

  private static byte @Nullable [] read(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      byte[] bytes = in.readNBytes(MAX_BYTES + 1);
      return bytes.length > MAX_BYTES ? null : bytes;
    }
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  /**
   * The reference written to {@code assessment.configuration}: the file's {@code id} and the
   * SHA-256 of its exact bytes.
   *
   * @return the reference
   */
  public ArtifactRef ref() {
    return ref;
  }

  /**
   * The exact bytes of the file, as pinned by {@link #ref()} (published to the OFC by PROJ-18).
   *
   * @return a fresh copy of the bytes
   */
  public byte[] bytes() {
    return bytes.clone();
  }

  /**
   * The entry of one check.
   *
   * @param checkId the check id
   * @return the check's own entry, or {@code null} if the file has none for it
   */
  public @Nullable JsonObject entry(String checkId) {
    return entries.get(checkId);
  }

  @Override
  public String toString() {
    return "CheckConfiguration[" + ref.id() + ", " + entries.size() + " check(s)]";
  }
}
