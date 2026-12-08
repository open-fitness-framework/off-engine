package org.openfitnessframework.off.engine.registry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * The plug-in allowlist (PROJ-21): the SHA-256 digests of the plug-in JARs an OFE or a check runner
 * accepts, each written {@code sha-256:<64 lowercase hex>}. It is opt-in: without {@code
 * pluginAllowlist} every JAR is accepted. With it, every JAR in the plug-in directory whose digest
 * is not listed stops startup ({@link OfeCode#PLUGIN_NOT_ALLOWED}) before the JAR is opened as an
 * archive. The allowlist is neither part of the registry digest nor of the runner's {@code hello}.
 */
public final class PluginAllowlist {

  /** The prefix of every entry. */
  public static final String PREFIX = "sha-256:";

  private static final Pattern ENTRY = Pattern.compile("^sha-256:[0-9a-f]{64}$");

  private final Set<String> entries;
  private final List<String> order;

  private PluginAllowlist(Set<String> entries) {
    this.entries = Set.copyOf(entries);
    this.order = List.copyOf(entries);
  }

  /**
   * Reads the allowlist from the configuration ({@code pluginAllowlist}, {@code
   * OFE_PLUGIN_ALLOWLIST}, {@code --plugin-allow}). The configuration loader has already refused
   * every empty form (AC-2).
   *
   * @param config the merged configuration
   * @return the allowlist, empty if not configured, or {@link OfeCode#INVALID_CONFIG} naming each
   *     invalid entry
   */
  public static Checked<Optional<PluginAllowlist>> from(EffectiveConfig config) {
    Setting setting = config.get(ConfigKey.PLUGIN_ALLOWLIST);
    if (setting == null) {
      return Checked.ok(Optional.empty());
    }
    List<String> values =
        ConfigLoader.split(setting.value(), ConfigKey.PLUGIN_ALLOWLIST.listSeparator());
    if (values.isEmpty()) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG,
          setting.source(),
          ConfigKey.PLUGIN_ALLOWLIST.fileName() + " is given without entries");
    }
    Checked<PluginAllowlist> allowlist = of(values, setting.source());
    return allowlist.isOk()
        ? Checked.ok(Optional.of(allowlist.value()))
        : Checked.failed(allowlist.problems());
  }

  /**
   * Creates an allowlist from its entries; the same entry given twice counts once.
   *
   * @param values the entries, at least one
   * @param source where they come from, for problems
   * @return the allowlist, or {@link OfeCode#INVALID_CONFIG} naming each invalid entry
   */
  public static Checked<PluginAllowlist> of(Collection<String> values, String source) {
    List<Problem> problems = new ArrayList<>();
    Set<String> entries = new LinkedHashSet<>();
    for (String value : values) {
      String entry = Objects.requireNonNull(value, "entry").strip();
      if (ENTRY.matcher(entry).matches()) {
        entries.add(entry);
      } else {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                source,
                "the "
                    + ConfigKey.PLUGIN_ALLOWLIST.fileName()
                    + " entry \""
                    + printable(entry)
                    + "\" is not sha-256: followed by 64 lowercase hexadecimal digits"));
      }
    }
    if (entries.isEmpty() && problems.isEmpty()) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CONFIG,
              source,
              ConfigKey.PLUGIN_ALLOWLIST.fileName() + " is given without entries"));
    }
    return problems.isEmpty() ? Checked.ok(new PluginAllowlist(entries)) : Checked.failed(problems);
  }

  /**
   * The entry that approves a JAR with this digest.
   *
   * @param sha256 the SHA-256 of the JAR file
   * @return {@code sha-256:<hex>}
   */
  public static String entry(Digest sha256) {
    return PREFIX + sha256.value();
  }

  /**
   * Whether a JAR with this SHA-256 is accepted.
   *
   * @param sha256 the SHA-256 of the JAR file's bytes
   * @return {@code true} if its entry is listed
   */
  public boolean allows(Digest sha256) {
    return "sha-256".equals(sha256.algorithm()) && entries.contains(entry(sha256));
  }

  /**
   * The number of distinct entries.
   *
   * @return at least 1
   */
  public int size() {
    return entries.size();
  }

  /**
   * The distinct entries in the order they were given.
   *
   * @return the entries
   */
  public List<String> entries() {
    return order;
  }

  /**
   * The entries that match none of the given JAR digests (AC-8), in the order they were given.
   *
   * @param jarDigests the SHA-256 of every JAR in the plug-in directory
   * @return the unused entries
   */
  public List<String> unused(Collection<Digest> jarDigests) {
    Set<String> used = new HashSet<>();
    jarDigests.forEach(d -> used.add(entry(d)));
    return order.stream().filter(e -> !used.contains(e)).toList();
  }

  private static String printable(String value) {
    String cut = value.length() > 160 ? value.substring(0, 160) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
