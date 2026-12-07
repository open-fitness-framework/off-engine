package org.openfitnessframework.off.engine.registry.internal;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.registry.PluginJar;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * Turns the JARs of a plug-in directory into registry entries (PROJ-19): every JAR must carry a
 * valid plug-in manifest ({@link PluginManifests}); each manifest entry becomes a {@link
 * ManifestCheck}. With {@link PluginLoading#LOAD_CLASSES} the classes are loaded as well and must
 * match the manifest exactly ({@link OfeCode#PLUGIN_MANIFEST_MISMATCH}, AC-7, EC-3, EC-11).
 */
public final class PluginDirectory {

  private PluginDirectory() {}

  /**
   * The result of reading a plug-in directory.
   *
   * @param checks the checks of every JAR without problems, JARs ordered by file name, inside a JAR
   *     in manifest order
   * @param jars every JAR whose manifest could be read
   * @param problems all problems; when not empty, the engine must not start
   */
  public record Result(List<ManifestCheck> checks, List<PluginJar> jars, List<Problem> problems) {

    /** Copies the lists. */
    public Result {
      checks = List.copyOf(checks);
      jars = List.copyOf(jars);
      problems = List.copyOf(problems);
    }
  }

  /**
   * Reads a plug-in directory.
   *
   * @param directory the plug-in directory
   * @param loading whether the classes are loaded
   * @param parent the class loader with the engine and the SPI (used only with {@code
   *     LOAD_CLASSES})
   * @return the checks, the JARs and the problems
   */
  public static Result load(Path directory, PluginLoading loading, ClassLoader parent) {
    List<Problem> problems = new ArrayList<>();
    SortedMap<String, Path> files = PluginJars.list(directory, problems);
    List<ManifestCheck> checks = new ArrayList<>();
    List<PluginJar> jars = new ArrayList<>();
    files.forEach((name, file) -> {
      PluginManifests.Read read = PluginManifests.read(file, name);
      problems.addAll(read.problems());
      Digest sha256 = read.sha256();
      if (!read.problems().isEmpty() || sha256 == null) {
        return;
      }
      jars.add(
          new PluginJar(
              name, sha256, read.entries().stream().map(PluginManifests.Entry::id).toList()));
      if (loading == PluginLoading.MANIFEST_ONLY) {
        for (PluginManifests.Entry entry : read.entries()) {
          checks.add(new ManifestCheck(entry, file, name, sha256, null, Map.of()));
        }
        return;
      }
      List<Problem> own = new ArrayList<>();
      List<Check> classes = PluginJars.loadClasses(name, file, parent, own);
      List<ManifestCheck> matched = null;
      if (classes != null) {
        matched = match(read, sha256, classes, own);
      }
      problems.addAll(own);
      if (matched != null && own.isEmpty()) {
        checks.addAll(matched);
      }
    });
    return new Result(checks, jars, problems);
  }

  /** What a loaded check answered about itself. */
  private record Answers(
      Check check,
      String id,
      String version,
      Set<ArtifactRef> definitions,
      Map<ArtifactRef, DefinitionPlugin> plugins) {}

  /**
   * Compares the loaded checks with the manifest (AC-7): one check per entry and one entry per
   * check, same id, version and definitions, and a {@code DefinitionPlugin} exactly where the
   * manifest says so.
   */
  private static @Nullable List<ManifestCheck> match(
      PluginManifests.Read read, Digest sha256, List<Check> classes, List<Problem> problems) {
    String source = "plug-in " + read.fileName();
    Map<String, PluginManifests.Entry> entries = new LinkedHashMap<>();
    for (PluginManifests.Entry entry : read.entries()) {
      entries.putIfAbsent(entry.id().strip(), entry);
    }
    Map<String, Answers> byId = new HashMap<>();
    Set<String> matchedIds = new HashSet<>();
    for (Check check : classes) {
      Answers answers = ask(check, source, problems);
      if (answers == null) {
        continue;
      }
      String where =
          "check " + check.getClass().getName() + " (id " + printable(answers.id()) + ")";
      PluginManifests.Entry entry = entries.get(answers.id());
      if (entry == null) {
        problems.add(mismatch(source, where, "the check has no entry in the plug-in manifest"));
        continue;
      }
      if (!matchedIds.add(answers.id())) {
        problems.add(
            mismatch(
                source, where, "more than one check of the JAR answers to this manifest entry"));
        continue;
      }
      List<String> differences = differences(entry, answers);
      if (!differences.isEmpty()) {
        problems.add(
            mismatch(
                source,
                where,
                "the check differs from its manifest entry: " + String.join("; ", differences)));
        continue;
      }
      byId.put(answers.id(), answers);
    }
    for (Map.Entry<String, PluginManifests.Entry> entry : entries.entrySet()) {
      if (!matchedIds.contains(entry.getKey())) {
        problems.add(
            mismatch(
                source,
                "manifest entry " + printable(entry.getKey()),
                "no check of the JAR's service file " + PluginJars.SERVICE_FILE + " has this id"));
      }
    }
    if (!problems.isEmpty()) {
      return null;
    }
    List<ManifestCheck> checks = new ArrayList<>();
    for (PluginManifests.Entry entry : read.entries()) {
      Answers answers = byId.get(entry.id().strip());
      if (answers == null) {
        continue; // a second manifest entry with the same id: the registry reports DUPLICATE_CHECK
      }
      checks.add(
          new ManifestCheck(
              entry, read.jar(), read.fileName(), sha256, answers.check(), answers.plugins()));
    }
    return checks;
  }

  private static List<String> differences(PluginManifests.Entry entry, Answers answers) {
    List<String> differences = new ArrayList<>();
    if (!entry.version().strip().equals(answers.version())) {
      differences.add(
          "version "
              + printable(answers.version())
              + " instead of "
              + printable(entry.version().strip()));
    }
    Set<ArtifactRef> declared = new LinkedHashSet<>();
    entry.definitions().forEach(d -> declared.add(d.ref()));
    if (!declared.equals(answers.definitions())) {
      Set<String> extra = new TreeSet<>();
      Set<String> missing = new TreeSet<>();
      answers.definitions().stream()
          .filter(r -> !declared.contains(r))
          .forEach(r -> extra.add(describe(r)));
      declared.stream()
          .filter(r -> !answers.definitions().contains(r))
          .forEach(r -> missing.add(describe(r)));
      if (!extra.isEmpty()) {
        differences.add("definitions not in the manifest: " + String.join(", ", extra));
      }
      if (!missing.isEmpty()) {
        differences.add(
            "manifest definitions the check does not declare: " + String.join(", ", missing));
      }
      return differences;
    }
    for (PluginManifests.Definition d : entry.definitions()) {
      boolean supplied = answers.plugins().containsKey(d.ref());
      if (supplied != d.definitionPlugin()) {
        differences.add(
            "definition "
                + describe(d.ref())
                + (supplied
                    ? " has a DefinitionPlugin but the manifest says definitionPlugin: false"
                    : " has no DefinitionPlugin but the manifest says definitionPlugin: true"));
      }
    }
    return differences;
  }

  /**
   * Asks a loaded check for id, version, definitions and plug-ins; {@code null} after a problem.
   */
  private static @Nullable Answers ask(Check check, String source, List<Problem> problems) {
    String where = "check " + check.getClass().getName() + " (" + source + ")";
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
    if (id == null || id.isBlank() || version == null || version.isBlank() || definitions == null) {
      problems.add(
          new Problem(
              OfeCode.INVALID_CHECK, where, "the check declares no id, version or definitions"));
      return null;
    }
    Set<ArtifactRef> refs = new LinkedHashSet<>();
    for (ArtifactRef ref : definitions) {
      if (ref == null) {
        problems.add(
            new Problem(OfeCode.INVALID_CHECK, where, "the check declares a null definition"));
        return null;
      }
      refs.add(ref);
    }
    Map<ArtifactRef, DefinitionPlugin> plugins = new HashMap<>();
    for (ArtifactRef ref : refs) {
      try {
        Optional<DefinitionPlugin> plugin = check.definitionPlugin(ref);
        if (plugin == null) {
          throw new IllegalStateException("definitionPlugin returned null");
        }
        if (plugin.isPresent()) {
          plugins.put(ref, GuardedPlugin.of(plugin.get()));
        }
      } catch (RuntimeException | LinkageError e) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CHECK,
                where,
                "definitionPlugin for "
                    + describe(ref)
                    + " failed ("
                    + e.getClass().getSimpleName()
                    + ")"));
        return null;
      }
    }
    return new Answers(check, id.strip(), version.strip(), refs, plugins);
  }

  private static Problem mismatch(String source, String where, String message) {
    return new Problem(OfeCode.PLUGIN_MANIFEST_MISMATCH, source + ", " + where, message);
  }

  private static String describe(ArtifactRef ref) {
    return ref.id() + " (" + ref.digest().algorithm() + " " + ref.digest().value() + ")";
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
