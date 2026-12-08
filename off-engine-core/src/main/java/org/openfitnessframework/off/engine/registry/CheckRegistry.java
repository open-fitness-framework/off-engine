package org.openfitnessframework.off.engine.registry;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.definition.DefinitionEntry;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.SupportedDefinition;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.resolve.Resolution;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.registry.internal.ManifestCheck;
import org.openfitnessframework.off.engine.registry.internal.PluginDirectory;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.ExternalChecks;
import org.openfitnessframework.off.engine.runner.LaunchSettings;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * The checks the engine can run: every built-in check, every check declared by the plug-in manifest
 * of a JAR in the configured plug-in directory (PROJ-19), and every external check of the
 * configured external-checks directory (PROJ-11); no other source of code is used. Checks whose id
 * is listed in {@code checksDisable} are not registered; a listed id that matches no check is
 * refused ({@link OfeCode#UNKNOWN_CHECK_IN_CONFIGURATION}).
 *
 * <p>Loading collects every problem and refuses the whole registry if there is one: a definition
 * document that is missing ({@link OfeCode#DEFINITION_NOT_FOUND}), does not match its digest
 * ({@link OfeCode#DEFINITION_DIGEST_MISMATCH}) or is not a valid {@code AssertionDefinition}
 * ({@link OfeCode#DEFINITION_INVALID}); a check without id, version or definitions, or whose id is
 * not an absolute URI ({@link OfeCode#INVALID_CHECK}; the id becomes the tool id in {@code
 * assessment.tools}); two checks for the same {@code ArtifactRef}, two checks with the same id, or
 * a check listed twice ({@link OfeCode#DUPLICATE_CHECK}); a plug-in JAR that cannot be loaded or a
 * missing plug-in directory ({@link OfeCode#PLUGIN_LOAD_FAILED}). The engine never starts with a
 * partial set.
 *
 * <p>Plug-in JARs join from their manifests ({@link PluginManifestFormat}) in both {@link
 * PluginLoading} modes: a JAR without a valid manifest is refused ({@link
 * OfeCode#PLUGIN_MANIFEST_INVALID}), the definition documents are read from the manifest paths and
 * never through {@code openDefinition}. With {@link PluginLoading#MANIFEST_ONLY} no plug-in class
 * is loaded; with {@link PluginLoading#LOAD_CLASSES} the classes must match the manifest ({@link
 * OfeCode#PLUGIN_MANIFEST_MISMATCH}).
 *
 * <p>With a {@link PluginAllowlist} ({@code pluginAllowlist}, PROJ-21) the SHA-256 of every JAR is
 * compared before the JAR is opened as an archive: an unlisted JAR refuses the registry ({@link
 * OfeCode#PLUGIN_NOT_ALLOWED}) and the accepted JARs are used only from private copies of the
 * checked bytes. The allowlist is not part of the {@link #digest()}.
 *
 * <p>A statement is matched only by an exact {@code ArtifactRef} (id and digest). The registry is
 * immutable and thread-safe; it reads no clock and uses no network.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §7.1</a>
 */
public final class CheckRegistry {

  private static final Comparator<ArtifactRef> REF_ORDER =
      Comparator.comparing(ArtifactRef::id).thenComparing(r -> r.digest().value());

  private final List<RegisteredCheck> checks;
  private final Map<ArtifactRef, RegisteredCheck> byRef;
  private final SupportedDefinitions generic;
  private final SupportedDefinitions withPlugins;
  private final Digest digest;
  private final List<PluginJar> pluginJars;
  private final Set<ArtifactRef> remotePlugins;
  private final Map<String, Digest> jarDigests;
  private final @Nullable PluginAllowlist allowlist;
  private final Map<String, Path> jarFiles;

  private CheckRegistry(
      List<RegisteredCheck> checks,
      SupportedDefinitions generic,
      SupportedDefinitions withPlugins,
      List<PluginJar> pluginJars,
      Set<ArtifactRef> remotePlugins,
      @Nullable PluginAllowlist allowlist,
      Map<String, Path> jarFiles) {
    this.allowlist = allowlist;
    this.jarFiles = Map.copyOf(jarFiles);
    this.checks = List.copyOf(checks);
    Map<ArtifactRef, RegisteredCheck> index = new HashMap<>();
    for (RegisteredCheck check : checks) {
      check.definitions().forEach(ref -> index.put(ref, check));
    }
    this.byRef = Map.copyOf(index);
    this.generic = generic;
    this.withPlugins = withPlugins;
    this.pluginJars = List.copyOf(pluginJars);
    this.remotePlugins = Set.copyOf(remotePlugins);
    Map<String, Digest> jars = new HashMap<>();
    for (RegisteredCheck check : checks) {
      if (check.check() instanceof ManifestCheck plugin) {
        jars.put(check.id(), plugin.jarSha256());
      }
    }
    this.jarDigests = Map.copyOf(jars);
    this.digest = digestOf(checks, jarDigests);
  }

  /**
   * Finds the built-in checks: the {@link Check} providers on the engine's own class path.
   *
   * @return the checks, or {@link OfeCode#PLUGIN_LOAD_FAILED} if a provider cannot be loaded
   */
  public static Checked<List<Check>> builtInChecks() {
    try {
      List<Check> found = new ArrayList<>();
      ServiceLoader.load(Check.class, CheckRegistry.class.getClassLoader()).forEach(found::add);
      return Checked.ok(found);
    } catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
      return Checked.failed(
          OfeCode.PLUGIN_LOAD_FAILED,
          "built-in checks",
          "a built-in check cannot be loaded (" + e.getClass().getSimpleName() + ")");
    }
  }

  /**
   * Loads the registry with the built-in checks and the checks of the plug-in directory.
   *
   * @param pluginDirectory the configured plug-in directory, or {@code null} for none; a configured
   *     but missing directory is a problem, an empty one adds nothing
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> load(@Nullable Path pluginDirectory) {
    Checked<List<Check>> builtIn = builtInChecks();
    if (!builtIn.isOk()) {
      return Checked.failed(builtIn.problems());
    }
    return load(builtIn.value(), pluginDirectory);
  }

  /**
   * Loads the registry with the given built-in checks and the checks of the plug-in directory.
   *
   * @param builtIn the built-in checks
   * @param pluginDirectory the configured plug-in directory, or {@code null} for none
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> load(List<Check> builtIn, @Nullable Path pluginDirectory) {
    return load(builtIn, pluginDirectory, List.of(), Set.of());
  }

  /**
   * Loads the registry from the configuration: the built-in checks, the plug-in directory ({@code
   * pluginDirectory}), the external checks ({@code externalChecksDirectory}, PROJ-11, with the
   * process limits of {@link LaunchSettings#from(EffectiveConfig)}) and {@code checksDisable}.
   *
   * @param config the merged configuration
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> fromConfig(EffectiveConfig config) {
    return fromConfig(config, PluginLoading.LOAD_CLASSES);
  }

  /**
   * Loads the registry from the configuration as {@link #fromConfig(EffectiveConfig)}, with plug-in
   * JARs joining as {@code loading} says (PROJ-19).
   *
   * @param config the merged configuration
   * @param loading whether plug-in classes are loaded
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> fromConfig(EffectiveConfig config, PluginLoading loading) {
    Checked<List<Check>> builtIn = builtInChecks();
    if (!builtIn.isOk()) {
      return Checked.failed(builtIn.problems());
    }
    return fromConfig(builtIn.value(), config, loading);
  }

  /**
   * Loads the registry from the configuration with the given built-in checks: see {@link
   * #fromConfig(EffectiveConfig)}.
   *
   * @param builtIn the built-in checks
   * @param config the merged configuration
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> fromConfig(List<Check> builtIn, EffectiveConfig config) {
    return fromConfig(builtIn, config, PluginLoading.LOAD_CLASSES);
  }

  /**
   * Loads the registry from the configuration with the given built-in checks, with plug-in JARs
   * joining as {@code loading} says: see {@link #fromConfig(EffectiveConfig)}.
   *
   * @param builtIn the built-in checks
   * @param config the merged configuration
   * @param loading whether plug-in classes are loaded
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> fromConfig(
      List<Check> builtIn, EffectiveConfig config, PluginLoading loading) {
    return fromConfig(builtIn, config, loading, true);
  }

  /**
   * Loads the registry from the configuration for inspection ({@code ofe checks list}, PROJ-21
   * AC-9): plug-in JARs join from their manifests only ({@link PluginLoading#MANIFEST_ONLY}) and
   * the configured {@code pluginAllowlist} is not enforced, so the manifests of unlisted JARs are
   * read too; {@link #allowlist()} and {@link #allowlistStatus(PluginJar)} tell what it would
   * accept.
   *
   * @param config the merged configuration
   * @return the registry, or every problem (an invalid allowlist entry is still {@link
   *     OfeCode#INVALID_CONFIG})
   */
  public static Checked<CheckRegistry> inspect(EffectiveConfig config) {
    Checked<List<Check>> builtIn = builtInChecks();
    if (!builtIn.isOk()) {
      return Checked.failed(builtIn.problems());
    }
    return fromConfig(builtIn.value(), config, PluginLoading.MANIFEST_ONLY, false);
  }

  /**
   * Loads the registry from the merged configuration as {@link #fromConfig(EffectiveConfig,
   * PluginLoading)}, with the private copies of an allowlist below a given folder instead of the
   * temporary directory (the check runner, PROJ-20).
   *
   * @param config the merged configuration
   * @param loading whether plug-in classes are loaded
   * @param snapshotParent the existing folder for private JAR copies
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> fromConfig(
      EffectiveConfig config, PluginLoading loading, Path snapshotParent) {
    Checked<List<Check>> builtIn = builtInChecks();
    if (!builtIn.isOk()) {
      return Checked.failed(builtIn.problems());
    }
    return fromConfig(
        builtIn.value(),
        config,
        loading,
        true,
        Objects.requireNonNull(snapshotParent, "snapshotParent"));
  }

  private static Checked<CheckRegistry> fromConfig(
      List<Check> builtIn, EffectiveConfig config, PluginLoading loading, boolean enforce) {
    return fromConfig(builtIn, config, loading, enforce, null);
  }

  private static Checked<CheckRegistry> fromConfig(
      List<Check> builtIn,
      EffectiveConfig config,
      PluginLoading loading,
      boolean enforce,
      @Nullable Path snapshotParent) {
    List<Problem> problems = new ArrayList<>();
    Checked<Optional<PluginAllowlist>> allowlist = PluginAllowlist.from(config);
    if (!allowlist.isOk()) {
      return Checked.failed(allowlist.problems());
    }
    Setting plugins = config.get(ConfigKey.PLUGIN_DIRECTORY);
    Setting externalSetting = config.get(ConfigKey.EXTERNAL_CHECKS_DIRECTORY);
    List<ExternalCheck> external = List.of();
    if (externalSetting != null) {
      Checked<LaunchSettings> settings = LaunchSettings.from(config);
      if (settings.isOk()) {
        Checked<List<ExternalCheck>> loaded =
            ExternalChecks.load(Path.of(externalSetting.value()), settings.value());
        problems.addAll(loaded.problems());
        if (loaded.isOk()) {
          external = loaded.value();
        }
      } else {
        problems.addAll(settings.problems());
      }
    }
    Setting disable = config.get(ConfigKey.CHECKS_DISABLE);
    Set<String> disabled = new LinkedHashSet<>();
    if (disable != null) {
      disabled.addAll(
          ConfigLoader.split(disable.value(), ConfigKey.CHECKS_DISABLE.listSeparator()));
    }
    Checked<CheckRegistry> registry =
        load(
            builtIn,
            plugins == null ? null : Path.of(plugins.value()),
            external,
            disabled,
            loading,
            allowlist.value().orElse(null),
            enforce,
            snapshotParent);
    if (!problems.isEmpty()) {
      problems.addAll(registry.problems());
      return Checked.failed(problems);
    }
    return registry;
  }

  /**
   * Loads the registry with the given built-in checks, the checks of the plug-in directory and the
   * external checks, without the disabled ones (PROJ-11 AC-12).
   *
   * @param builtIn the built-in checks
   * @param pluginDirectory the configured plug-in directory, or {@code null} for none
   * @param external the external checks read from the external-checks directory
   * @param disabled the ids of checks that are not registered ({@code checksDisable}); an id that
   *     matches no check is a problem ({@link OfeCode#UNKNOWN_CHECK_IN_CONFIGURATION})
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> load(
      List<Check> builtIn,
      @Nullable Path pluginDirectory,
      List<ExternalCheck> external,
      Set<String> disabled) {
    return load(builtIn, pluginDirectory, external, disabled, PluginLoading.LOAD_CLASSES);
  }

  /**
   * Loads the registry with the given built-in checks, the checks of the plug-in directory (joining
   * as {@code loading} says, PROJ-19) and the external checks, without the disabled ones.
   *
   * @param builtIn the built-in checks
   * @param pluginDirectory the configured plug-in directory, or {@code null} for none
   * @param external the external checks read from the external-checks directory
   * @param disabled the ids of checks that are not registered ({@code checksDisable})
   * @param loading whether plug-in classes are loaded
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> load(
      List<Check> builtIn,
      @Nullable Path pluginDirectory,
      List<ExternalCheck> external,
      Set<String> disabled,
      PluginLoading loading) {
    return load(builtIn, pluginDirectory, external, disabled, loading, null, true, null);
  }

  /**
   * Loads the registry as {@link #load(List, Path, List, Set, PluginLoading)} and enforces a
   * plug-in allowlist (PROJ-21 AC-5, AC-12): the SHA-256 of every JAR is compared before the JAR is
   * opened as an archive; any unlisted JAR refuses the registry ({@link
   * OfeCode#PLUGIN_NOT_ALLOWED}, naming every such JAR) and nothing of any JAR is parsed or loaded;
   * the accepted JARs are used only from private copies of the checked bytes.
   *
   * @param builtIn the built-in checks
   * @param pluginDirectory the configured plug-in directory, or {@code null} for none
   * @param external the external checks read from the external-checks directory
   * @param disabled the ids of checks that are not registered ({@code checksDisable})
   * @param loading whether plug-in classes are loaded
   * @param allowlist the allowlist, or {@code null} to accept every JAR (AC-3)
   * @return the registry, or every problem
   */
  public static Checked<CheckRegistry> load(
      List<Check> builtIn,
      @Nullable Path pluginDirectory,
      List<ExternalCheck> external,
      Set<String> disabled,
      PluginLoading loading,
      @Nullable PluginAllowlist allowlist) {
    return load(builtIn, pluginDirectory, external, disabled, loading, allowlist, true, null);
  }

  private static Checked<CheckRegistry> load(
      List<Check> builtIn,
      @Nullable Path pluginDirectory,
      List<ExternalCheck> external,
      Set<String> disabled,
      PluginLoading loading,
      @Nullable PluginAllowlist allowlist,
      boolean enforce,
      @Nullable Path snapshotParent) {
    Map<Check, CheckSource> candidates = new LinkedHashMap<>();
    List<Problem> problems = new ArrayList<>();
    List<PluginJar> jars = List.of();
    Map<String, Path> jarFiles = Map.of();
    builtIn.forEach(check -> candidates.put(check, CheckSource.BUILT_IN));
    if (pluginDirectory != null) {
      PluginDirectory.Result plugins =
          PluginDirectory.load(
              pluginDirectory,
              Objects.requireNonNull(loading, "loading"),
              CheckRegistry.class.getClassLoader(),
              enforce ? allowlist : null,
              snapshotParent);
      problems.addAll(plugins.problems());
      jars = plugins.jars();
      jarFiles = plugins.files();
      plugins
          .checks()
          .forEach(check -> candidates.put(check, CheckSource.plugin(check.jarFileName())));
    }
    external.forEach(
        check -> candidates.put(check, CheckSource.external(check.directory().toString())));
    if (!disabled.isEmpty()) {
      Set<String> used = new HashSet<>();
      candidates
          .entrySet()
          .removeIf(entry -> {
            String id = safeId(entry.getKey());
            if (id != null && disabled.contains(id)) {
              used.add(id);
              return true;
            }
            return false;
          });
      for (String id : disabled) {
        if (!used.contains(id)) {
          problems.add(
              new Problem(
                  OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION,
                  "configuration (" + ConfigKey.CHECKS_DISABLE.fileName() + ")",
                  "the check id \"" + printable(id) + "\" matches no check"));
        }
      }
    }
    return build(candidates, problems, jars, allowlist, jarFiles);
  }

  private static @Nullable String safeId(Check check) {
    try {
      String id = check.id();
      return id == null ? null : id.strip();
    } catch (RuntimeException | LinkageError e) {
      return null;
    }
  }

  private static Checked<CheckRegistry> build(
      Map<Check, CheckSource> candidates,
      List<Problem> problems,
      List<PluginJar> jars,
      @Nullable PluginAllowlist allowlist,
      Map<String, Path> jarFiles) {
    List<RegisteredCheck> registered = new ArrayList<>();
    Set<ArtifactRef> remotePlugins = new HashSet<>();
    List<DefinitionEntry> genericEntries = new ArrayList<>();
    List<DefinitionEntry> pluginEntries = new ArrayList<>();
    Map<ArtifactRef, RegisteredCheck> byRef = new HashMap<>();
    Map<String, RegisteredCheck> byId = new HashMap<>();
    candidates.forEach((check, source) -> {
      RegisteredCheck candidate = describe(check, source, problems);
      if (candidate == null) {
        return;
      }
      if (registerOne(candidate, registered, genericEntries, pluginEntries, byRef, byId, problems)
          && check instanceof ManifestCheck plugin
          && !plugin.isLoaded()) {
        candidate.definitions().stream().filter(plugin::declaresPlugin).forEach(remotePlugins::add);
      }
    });
    if (!problems.isEmpty()) {
      return Checked.failed(problems);
    }
    registered.sort(
        Comparator.comparing(RegisteredCheck::id).thenComparing(c -> c.source().toString()));
    // every entry was valid on its own and no ref is duplicated, so both sets build
    return Checked.ok(
        new CheckRegistry(
            registered,
            SupportedDefinitions.build(genericEntries).value(),
            SupportedDefinitions.build(pluginEntries).value(),
            jars,
            remotePlugins,
            allowlist,
            jarFiles));
  }

  /** Registers one check; returns whether it was registered. */
  private static boolean registerOne(
      RegisteredCheck candidate,
      List<RegisteredCheck> registered,
      List<DefinitionEntry> genericEntries,
      List<DefinitionEntry> pluginEntries,
      Map<ArtifactRef, RegisteredCheck> byRef,
      Map<String, RegisteredCheck> byId,
      List<Problem> problems) {
    {
      boolean ok = true;
      RegisteredCheck sameId = byId.putIfAbsent(candidate.id(), candidate);
      if (sameId != null) {
        ok = false;
        problems.add(
            new Problem(
                OfeCode.DUPLICATE_CHECK,
                "check " + candidate.describe(),
                "the check id is also used by check " + sameId.describe()));
      }
      for (ArtifactRef ref : candidate.definitions()) {
        RegisteredCheck other = byRef.putIfAbsent(ref, candidate);
        if (other != null) {
          ok = false;
          problems.add(
              new Problem(
                  OfeCode.DUPLICATE_CHECK,
                  "check " + candidate.describe(),
                  "definition "
                      + describe(ref)
                      + " is also declared by check "
                      + other.describe()));
        }
      }
      for (ArtifactRef ref : candidate.definitions()) {
        DefinitionPlugin plugin = plugin(candidate, ref, problems);
        byte[] bytes = definitionBytes(candidate, ref, problems);
        if (bytes == null || plugin == INVALID_PLUGIN) {
          ok = false;
          continue;
        }
        DefinitionEntry genericEntry = DefinitionEntry.genericOnly(ref, bytes);
        DefinitionEntry pluginEntry =
            plugin == null ? genericEntry : DefinitionEntry.withPlugin(ref, bytes, plugin);
        Validation<SupportedDefinitions> single = SupportedDefinitions.build(List.of(pluginEntry));
        if (!single.isValid()) {
          ok = false;
          problems.add(definitionProblem(candidate, ref, single.violations()));
          continue;
        }
        genericEntries.add(genericEntry);
        pluginEntries.add(pluginEntry);
      }
      if (ok) {
        registered.add(candidate);
      }
      return ok;
    }
  }

  /** Marker for a {@code definitionPlugin} call that failed (the problem is already recorded). */
  private static final DefinitionPlugin INVALID_PLUGIN =
      new DefinitionPlugin() {
        @Override
        public ArtifactRef definition() {
          throw new UnsupportedOperationException();
        }

        @Override
        public List<Violation> checkRecord(
            org.openfitnessframework.off.core.model.AssertionRecord record,
            AssertionDefinition definition,
            org.openfitnessframework.off.core.definition.ReportContext context) {
          throw new UnsupportedOperationException();
        }
      };

  /** Asks the check for id, version and definitions once; {@code null} after a problem. */
  private static @Nullable RegisteredCheck describe(
      Check check, CheckSource source, List<Problem> problems) {
    String where =
        source.isExternal()
            ? "external check (" + source + ")"
            : check instanceof ManifestCheck
                ? "manifest check (" + source + ")"
                : "check " + check.getClass().getName() + " (" + source + ")";
    String id;
    String version;
    Set<ArtifactRef> definitions;
    try {
      id = check.id();
      version = check.version();
      definitions = check.definitions();
    } catch (RuntimeException | LinkageError e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CHECK,
              where,
              "the check threw " + e.getClass().getSimpleName() + " when asked for its identity"));
      return null;
    }
    List<String> missing = new ArrayList<>();
    if (isBlank(id)) {
      missing.add("an id");
    }
    if (isBlank(version)) {
      missing.add("a version");
    }
    List<ArtifactRef> refs = new ArrayList<>();
    if (definitions == null || definitions.isEmpty()) {
      missing.add("definitions");
    } else {
      for (ArtifactRef ref : definitions) {
        if (ref == null) {
          missing.add("a definition without null entries");
          break;
        }
        refs.add(ref);
      }
    }
    if (!missing.isEmpty()) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CHECK, where, "the check declares no " + String.join(", ", missing)));
      return null;
    }
    if (!Uris.isAbsolute(id.strip())) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CHECK,
              where,
              "the check id \""
                  + printable(id.strip())
                  + "\" is not an absolute URI (it becomes the tool id in assessment.tools), e.g."
                  + " https://example.org/checks/topology"));
      return null;
    }
    refs.sort(REF_ORDER);
    return new RegisteredCheck(check, id.strip(), version.strip(), source, refs);
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  private static boolean isBlank(@Nullable String value) {
    return value == null || value.isBlank();
  }

  private static @Nullable DefinitionPlugin plugin(
      RegisteredCheck check, ArtifactRef ref, List<Problem> problems) {
    try {
      Optional<DefinitionPlugin> plugin = check.check().definitionPlugin(ref);
      if (plugin == null) {
        throw new IllegalStateException("definitionPlugin returned null");
      }
      return plugin.orElse(null);
    } catch (RuntimeException | LinkageError e) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CHECK,
              "check " + check.describe(),
              "definitionPlugin for "
                  + describe(ref)
                  + " failed ("
                  + e.getClass().getSimpleName()
                  + ")"));
      return INVALID_PLUGIN;
    }
  }

  /** Reads and verifies the definition document; {@code null} after a problem. */
  private static byte @Nullable [] definitionBytes(
      RegisteredCheck check, ArtifactRef ref, List<Problem> problems) {
    String where = "check " + check.describe();
    ArtifactResolver fromCheck =
        wanted -> {
          InputStream stream;
          try {
            stream = check.check().openDefinition(wanted);
          } catch (Exception | LinkageError e) {
            return ArtifactResolver.Lookup.missing(
                "the check failed to open it (" + e.getClass().getSimpleName() + ")");
          }
          return stream == null
              ? ArtifactResolver.Lookup.missing("the check does not supply it")
              : ArtifactResolver.Lookup.found(stream);
        };
    Resolution resolution;
    try {
      resolution = VerifiedResolution.of(fromCheck).resolve(ref);
    } catch (RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.DEFINITION_NOT_FOUND,
              where,
              "definition "
                  + describe(ref)
                  + " cannot be read ("
                  + e.getClass().getSimpleName()
                  + ")"));
      return null;
    }
    return switch (resolution) {
      case Resolution.Verified verified -> verified.bytes();
      case Resolution.NotFound notFound -> {
        problems.add(
            new Problem(
                OfeCode.DEFINITION_NOT_FOUND,
                where,
                "definition " + describe(ref) + " is not available: " + notFound.message()));
        yield null;
      }
      case Resolution.DigestMismatch mismatch -> {
        problems.add(
            new Problem(
                OfeCode.DEFINITION_DIGEST_MISMATCH,
                where,
                "definition "
                    + describe(ref)
                    + " does not match its digest (actual sha-256 "
                    + mismatch.actual().value()
                    + ")"));
        yield null;
      }
      case Resolution.ResourceLimit limit -> {
        problems.add(
            new Problem(
                OfeCode.DEFINITION_INVALID,
                where,
                "definition " + describe(ref) + " is larger than " + limit.maxBytes() + " bytes"));
        yield null;
      }
    };
  }

  private static Problem definitionProblem(
      RegisteredCheck check, ArtifactRef ref, List<Violation> violations) {
    boolean pluginMismatch =
        violations.stream().anyMatch(v -> v.code() == ViolationCode.PLUGIN_MISMATCH);
    Set<String> codes = new TreeSet<>();
    for (Violation v : violations) {
      codes.add(
          v.code().name() + (v.pointer().length() > 2 ? " at " + v.pointer().substring(2) : ""));
    }
    return new Problem(
        pluginMismatch ? OfeCode.INVALID_CHECK : OfeCode.DEFINITION_INVALID,
        "check " + check.describe(),
        "definition " + describe(ref) + " is refused: " + String.join(", ", codes));
  }

  private static String describe(ArtifactRef ref) {
    return ref.id() + " (" + ref.digest().algorithm() + " " + ref.digest().value() + ")";
  }

  private static Digest digestOf(List<RegisteredCheck> checks, Map<String, Digest> jarDigests) {
    List<JsonValue> entries = new ArrayList<>();
    checks.stream()
        .sorted(Comparator.comparing(RegisteredCheck::id))
        .forEach(check -> {
          List<JsonValue> refs = new ArrayList<>();
          check.definitions().forEach(ref -> refs.add(ref.toJson()));
          Map<String, JsonValue> members = new LinkedHashMap<>();
          members.put("id", new JsonString(check.id()));
          members.put("version", new JsonString(check.version()));
          members.put("definitions", new JsonArray(refs));
          Digest jar = jarDigests.get(check.id());
          if (jar != null) {
            members.put("jarSha256", new JsonString(jar.value()));
          }
          entries.add(new JsonObject(members));
        });
    JsonObject root = new JsonObject(Map.of("checks", new JsonArray(entries)));
    return Digests.sha256(Jcs.write(root).value());
  }

  /**
   * The registered checks, sorted by id.
   *
   * @return the checks
   */
  public List<RegisteredCheck> checks() {
    return checks;
  }

  /**
   * Finds the check for a definition by exact {@code ArtifactRef} (id and digest).
   *
   * @param definition the definition reference
   * @return the check, or empty if none is registered for exactly this reference
   */
  public Optional<RegisteredCheck> find(ArtifactRef definition) {
    return Optional.ofNullable(byRef.get(Objects.requireNonNull(definition, "definition")));
  }

  /**
   * The verified definition document of a registered definition.
   *
   * @param definition the exact reference
   * @return the parsed document, or empty if no check declares it
   */
  public Optional<AssertionDefinition> definition(ArtifactRef definition) {
    return generic.find(definition).map(SupportedDefinition::definition);
  }

  /**
   * The registered definitions marked "generic only": off-core's generic record checks (kind,
   * {@code parameterSchema}, value type, unit, range, required details), used by the execution API.
   *
   * @return the set
   */
  public SupportedDefinitions genericDefinitions() {
    return generic;
  }

  /**
   * The registered definitions with the {@code DefinitionPlugin}s the checks supply ("generic only"
   * where a check supplies none), for the record check on the final report (PROJ-7).
   *
   * @return the set
   */
  public SupportedDefinitions definitionsWithPlugins() {
    return withPlugins;
  }

  /**
   * The registry digest: SHA-256 over the canonical JSON (JCS) of every check's id, version and
   * definition refs, sorted, and for a plug-in check the SHA-256 of its JAR file ({@code
   * jarSha256}, PROJ-19 AC-9). It is identical across restarts and platforms for the same checks
   * and JAR files and changes when a check, a version, a definition ref or the bytes of a plug-in
   * JAR change; otherwise the source of a check is not part of it.
   *
   * @return the digest
   */
  public Digest digest() {
    return digest;
  }

  /**
   * The JARs of the plug-in directory with their SHA-256, ordered by file name (PROJ-19).
   *
   * @return the JARs, empty without plug-in directory
   */
  public List<PluginJar> pluginJars() {
    return pluginJars;
  }

  /**
   * The SHA-256 of the JAR a registered plug-in check comes from (PROJ-19 AC-16).
   *
   * @param check a registered check
   * @return the digest, or empty for a built-in or external check
   */
  public Optional<Digest> jarDigest(RegisteredCheck check) {
    return Optional.ofNullable(jarDigests.get(check.id()));
  }

  /**
   * The file a JAR of the plug-in directory was read from: the JAR itself, or with an allowlist its
   * private copy (PROJ-21 AC-12). The check runner reads the registered bytes from it once at
   * startup (PROJ-20 AC-4).
   *
   * @param fileName the JAR's file name, one of {@link #pluginJars()}
   * @return the file, or empty for an unknown name
   */
  public Optional<Path> pluginJarFile(String fileName) {
    return Optional.ofNullable(jarFiles.get(fileName));
  }

  /**
   * The configured plug-in allowlist (PROJ-21); it is not part of the {@link #digest()}.
   *
   * @return the allowlist, empty if none is configured
   */
  public Optional<PluginAllowlist> allowlist() {
    return Optional.ofNullable(allowlist);
  }

  /**
   * The allowlist entries that match no JAR of the plug-in directory (PROJ-21 AC-8), in the order
   * they were given.
   *
   * @return the unused entries, empty without an allowlist
   */
  public List<String> unusedAllowlistEntries() {
    return allowlist == null
        ? List.of()
        : allowlist.unused(pluginJars.stream().map(PluginJar::sha256).toList());
  }

  /**
   * What the allowlist says about a JAR of the plug-in directory (PROJ-21 AC-9).
   *
   * @param jar one of {@link #pluginJars()}
   * @return {@code allowed}, {@code not allowed} or {@code no allowlist}
   */
  public String allowlistStatus(PluginJar jar) {
    if (allowlist == null) {
      return "no allowlist";
    }
    return allowlist.allows(jar.sha256()) ? "allowed" : "not allowed";
  }

  /**
   * The definitions whose plug-in check declares a {@code DefinitionPlugin} that is not loaded in
   * this process ({@link PluginLoading#MANIFEST_ONLY}, PROJ-19 AC-10): records of these definitions
   * are judged by the check runner ({@code validate}). Empty when plug-in classes are loaded.
   *
   * @return the definitions
   */
  public Set<ArtifactRef> remoteDefinitionPlugins() {
    return remotePlugins;
  }

  /**
   * Whether a registered check comes from a plug-in JAR whose classes are loaded in this process
   * (PROJ-19 AC-18).
   *
   * @return {@code true} if plug-in code runs in this process
   */
  public boolean runsPluginCode() {
    return checks.stream()
        .anyMatch(c -> c.check() instanceof ManifestCheck plugin && plugin.isLoaded());
  }
}
