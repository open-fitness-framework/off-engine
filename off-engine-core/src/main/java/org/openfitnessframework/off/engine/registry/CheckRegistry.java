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
import org.openfitnessframework.off.engine.registry.internal.PluginJars;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.ExternalChecks;
import org.openfitnessframework.off.engine.runner.LaunchSettings;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * The checks the engine can run: every built-in check, every check found in the JARs of the
 * configured plug-in directory through {@link ServiceLoader}, and every external check of the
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

  private CheckRegistry(
      List<RegisteredCheck> checks,
      SupportedDefinitions generic,
      SupportedDefinitions withPlugins) {
    this.checks = List.copyOf(checks);
    Map<ArtifactRef, RegisteredCheck> index = new HashMap<>();
    for (RegisteredCheck check : checks) {
      check.definitions().forEach(ref -> index.put(ref, check));
    }
    this.byRef = Map.copyOf(index);
    this.generic = generic;
    this.withPlugins = withPlugins;
    this.digest = digestOf(checks);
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
    Checked<List<Check>> builtIn = builtInChecks();
    if (!builtIn.isOk()) {
      return Checked.failed(builtIn.problems());
    }
    return fromConfig(builtIn.value(), config);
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
    List<Problem> problems = new ArrayList<>();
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
        load(builtIn, plugins == null ? null : Path.of(plugins.value()), external, disabled);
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
    Map<Check, CheckSource> candidates = new LinkedHashMap<>();
    List<Problem> problems = new ArrayList<>();
    builtIn.forEach(check -> candidates.put(check, CheckSource.BUILT_IN));
    if (pluginDirectory != null) {
      PluginJars.Result plugins =
          PluginJars.load(pluginDirectory, CheckRegistry.class.getClassLoader());
      problems.addAll(plugins.problems());
      plugins
          .checks()
          .forEach(
              loaded -> candidates.put(loaded.check(), CheckSource.plugin(loaded.jarFileName())));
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
    return build(candidates, problems);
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
      Map<Check, CheckSource> candidates, List<Problem> problems) {
    List<RegisteredCheck> registered = new ArrayList<>();
    List<DefinitionEntry> genericEntries = new ArrayList<>();
    List<DefinitionEntry> pluginEntries = new ArrayList<>();
    Map<ArtifactRef, RegisteredCheck> byRef = new HashMap<>();
    Map<String, RegisteredCheck> byId = new HashMap<>();
    candidates.forEach((check, source) -> {
      RegisteredCheck candidate = describe(check, source, problems);
      if (candidate == null) {
        return;
      }
      registerOne(candidate, registered, genericEntries, pluginEntries, byRef, byId, problems);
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
            SupportedDefinitions.build(pluginEntries).value()));
  }

  private static void registerOne(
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

  private static Digest digestOf(List<RegisteredCheck> checks) {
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
   * definition refs, sorted. It is identical across restarts and platforms for the same checks and
   * changes when a check, a version or a definition ref changes; the source of a check is not part
   * of it.
   *
   * @return the digest
   */
  public Digest digest() {
    return digest;
  }
}
