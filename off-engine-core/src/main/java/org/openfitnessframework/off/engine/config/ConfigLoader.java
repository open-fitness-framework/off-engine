package org.openfitnessframework.off.engine.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads the configuration from a YAML file, {@code OFE_…} environment variables and options. Later
 * sources win: file → environment → options. The same loader serves every command and {@code
 * serve}.
 *
 * <p>The YAML file is a mapping with the names of {@link ConfigKey#fileName()}; unknown names,
 * duplicate names and values that are not plain text are refused ({@link OfeCode#INVALID_CONFIG});
 * {@code true}, {@code false} and whole numbers count as plain text. Relative paths in the file are
 * resolved against the file's folder. Empty environment variables and options count as not set,
 * except for a setting whose empty value is refused ({@link ConfigKey#emptyIsInvalid()}, PROJ-21
 * AC-2: every empty form is {@link OfeCode#INVALID_CONFIG}). A list setting ({@link
 * ConfigKey#isList()}) is a YAML list or one string in the file and a value separated by {@link
 * ConfigKey#listSeparator()} elsewhere; its setting holds the values joined with that separator.
 */
public final class ConfigLoader {

  /** Upper limit for the size of the configuration file. */
  static final long MAX_FILE_SIZE = 1024 * 1024;

  private static final YAMLMapper YAML =
      YAMLMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  private ConfigLoader() {}

  /**
   * Loads the configuration.
   *
   * @param env the environment, usually {@link System#getenv()}
   * @param configFileOption the value of {@code --config}, or {@code null}
   * @param options the values of the options, by key
   * @return the merged configuration, or the problems of the configuration file
   */
  public static Checked<EffectiveConfig> load(
      Map<String, String> env, @Nullable String configFileOption, Map<ConfigKey, String> options) {
    Map<ConfigKey, Setting> settings = new EnumMap<>(ConfigKey.class);
    List<Problem> problems = new ArrayList<>();

    Path configFile = null;
    String fileValue = text(configFileOption);
    String fileSource = "option " + ConfigKey.OPTION_CONFIG;
    if (fileValue == null) {
      fileValue = text(env.get(ConfigKey.ENV_CONFIG));
      fileSource = "environment " + ConfigKey.ENV_CONFIG;
    }
    if (fileValue != null) {
      configFile = Path.of(fileValue);
      readFile(configFile, fileSource, settings, problems);
    }
    for (ConfigKey key : ConfigKey.values()) {
      String raw = env.get(key.environmentName());
      String source = "environment " + key.environmentName();
      if (key.emptyIsInvalid() && raw != null && split(raw, key.listSeparator()).isEmpty()) {
        problems.add(noEntries(key, source));
        continue;
      }
      String value = text(raw);
      if (value != null) {
        settings.put(key, new Setting(key, value, source));
      }
    }
    for (ConfigKey key : ConfigKey.values()) {
      String raw = options.get(key);
      String source = "option " + key.optionName();
      if (key.emptyIsInvalid() && raw != null && hasEmptyPart(raw, key.listSeparator())) {
        problems.add(noEntries(key, source));
        continue;
      }
      String value = text(raw);
      if (value != null) {
        settings.put(key, new Setting(key, value, source));
      }
    }
    return problems.isEmpty()
        ? Checked.ok(new EffectiveConfig(configFile, settings))
        : Checked.failed(problems);
  }

  private static void readFile(
      Path file, String fileSource, Map<ConfigKey, Setting> settings, List<Problem> problems) {
    String source = "file " + file;
    byte[] bytes;
    try {
      if (Files.size(file) > MAX_FILE_SIZE) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "the configuration file is larger than " + MAX_FILE_SIZE + " bytes"));
        return;
      }
      bytes = Files.readAllBytes(file);
    } catch (NoSuchFileException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              fileSource,
              "the configuration file " + file + " does not exist"));
      return;
    } catch (IOException e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              fileSource,
              "the configuration file " + file + " cannot be read"));
      return;
    }
    JsonNode root;
    try {
      root = YAML.readTree(bytes);
    } catch (JacksonException e) {
      // The parser message may quote file content; report only the location.
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              source,
              "the configuration file is not valid YAML or has a duplicate name" + location(e)));
      return;
    }
    if (root == null || root.isMissingNode() || root.isNull()) {
      return;
    }
    if (!root.isObject()) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG, source, "the configuration file must be a YAML mapping"));
      return;
    }
    Path folder = file.toAbsolutePath().getParent();
    for (Map.Entry<String, JsonNode> member : members(root)) {
      ConfigKey key = byFileName(member.getKey());
      String memberSource = source + ": " + member.getKey();
      if (key == null) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "unknown setting \""
                    + printable(member.getKey())
                    + "\"; known settings: "
                    + knownNames()));
        continue;
      }
      JsonNode node = member.getValue();
      if (key.emptyIsInvalid() && (node.isNull() || node.isMissingNode())) {
        problems.add(noEntries(key, memberSource));
        continue;
      }
      List<String> values = new ArrayList<>();
      if (key.isList() && node.isArray()) {
        boolean ok = true;
        for (JsonNode element : node) {
          if (!element.isString()) {
            ok = false;
            break;
          }
          String item = text(element.asString());
          if (item != null) {
            values.add(item);
          }
        }
        if (!ok) {
          problems.add(
              new Problem(
                  OfeCode.INVALID_CONFIG,
                  memberSource,
                  "the value must be plain text or a list of plain text"));
          continue;
        }
      } else if (node.isString() || (!key.isList() && isPlainScalar(node))) {
        String item = text(node.asString());
        if (item != null) {
          values.addAll(key.isList() ? split(item, key.listSeparator()) : List.of(item));
        }
      } else {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                memberSource,
                key.isList()
                    ? "the value must be plain text or a list of plain text"
                    : "the value must be plain text"));
        continue;
      }
      if (values.isEmpty()) {
        if (key.emptyIsInvalid()) {
          problems.add(noEntries(key, memberSource));
        }
        continue;
      }
      if (key.isPath() && folder != null) {
        Path base = folder;
        values.replaceAll(v -> base.resolve(v).normalize().toString());
      }
      settings.put(key, new Setting(key, String.join(key.listSeparator(), values), memberSource));
    }
  }

  /**
   * Splits a list value at the platform path separator; empty parts are dropped.
   *
   * @param value the value
   * @return the parts, stripped
   */
  public static List<String> split(String value) {
    return split(value, ConfigKey.PATH_LIST_SEPARATOR);
  }

  /**
   * Splits a list value at a separator; empty parts are dropped.
   *
   * @param value the value
   * @param separator the separator, e.g. {@link ConfigKey#listSeparator()}
   * @return the parts, stripped
   */
  public static List<String> split(String value, String separator) {
    List<String> parts = new ArrayList<>();
    for (String part :
        java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(separator))
            .split(value, -1)) {
      String stripped = part.strip();
      if (!stripped.isEmpty()) {
        parts.add(stripped);
      }
    }
    return parts;
  }

  /**
   * The members of the file; a mapping that is the value of a member (e.g. {@code health:
   * {tokenFile: …}}) contributes its members as {@code health.tokenFile}. Values of settings are
   * never mappings, so this cannot hide a wrong value.
   */
  private static List<Map.Entry<String, JsonNode>> members(JsonNode root) {
    List<Map.Entry<String, JsonNode>> members = new ArrayList<>();
    for (Map.Entry<String, JsonNode> member : root.properties()) {
      if (member.getValue().isObject() && !member.getValue().isEmpty()) {
        for (Map.Entry<String, JsonNode> nested : member.getValue().properties()) {
          members.add(Map.entry(member.getKey() + "." + nested.getKey(), nested.getValue()));
        }
      } else {
        members.add(member);
      }
    }
    return members;
  }

  /** {@code true}, {@code false} and whole numbers are read as their text (e.g. {@code 9464}). */
  private static boolean isPlainScalar(JsonNode node) {
    return node.isBoolean() || node.isIntegralNumber();
  }

  private static String location(JacksonException e) {
    var location = e.getLocation();
    return location == null || location.getLineNr() < 1
        ? ""
        : " (line " + location.getLineNr() + ", column " + location.getColumnNr() + ")";
  }

  private static @Nullable ConfigKey byFileName(String name) {
    for (ConfigKey key : ConfigKey.values()) {
      if (key.fileName().equals(name)) {
        return key;
      }
    }
    return null;
  }

  private static String knownNames() {
    List<String> names = new ArrayList<>();
    for (ConfigKey key : ConfigKey.values()) {
      names.add(key.fileName());
    }
    return String.join(", ", names);
  }

  private static String printable(String name) {
    String cut = name.length() > 64 ? name.substring(0, 64) + "…" : name;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  /** A setting that must not be empty ({@link ConfigKey#emptyIsInvalid()}) has no entries. */
  private static Problem noEntries(ConfigKey key, String source) {
    return new Problem(
        OfeCode.INVALID_CONFIG,
        source,
        key.fileName()
            + " is given without entries; an empty "
            + key.fileName()
            + " is never read as not set: list at least one entry or remove the setting");
  }

  /** Whether a value is blank or has an empty part between separators (e.g. {@code a,,b}). */
  private static boolean hasEmptyPart(String value, String separator) {
    for (String part :
        java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(separator))
            .split(value, -1)) {
      if (part.isBlank()) {
        return true;
      }
    }
    return false;
  }

  private static @Nullable String text(@Nullable String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
