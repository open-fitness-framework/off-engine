package org.openfitnessframework.off.engine.registry.internal;

import java.io.IOException;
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
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.registry.PluginAllowlist;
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
   * @param files the file each JAR was read from (the JAR or its private copy), by file name
   */
  public record Result(
      List<ManifestCheck> checks,
      List<PluginJar> jars,
      List<Problem> problems,
      Map<String, Path> files) {

    /** Copies the lists. */
    public Result {
      checks = List.copyOf(checks);
      jars = List.copyOf(jars);
      problems = List.copyOf(problems);
      files = Map.copyOf(files);
    }

    /**
     * A result without file paths.
     *
     * @param checks the checks
     * @param jars the JARs
     * @param problems the problems
     */
    public Result(List<ManifestCheck> checks, List<PluginJar> jars, List<Problem> problems) {
      this(checks, jars, problems, Map.of());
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
    return load(directory, loading, parent, null);
  }

  /**
   * Reads a plug-in directory and enforces an allowlist (PROJ-21 AC-5, AC-12): with an allowlist
   * every JAR is first read once as a byte stream into a private copy ({@link JarSnapshots}) while
   * its SHA-256 is computed, before anything opens it as an archive. If any JAR is not listed,
   * every such JAR is reported ({@link OfeCode#PLUGIN_NOT_ALLOWED}) and nothing of any JAR is
   * parsed or loaded. Otherwise the JARs are read as without an allowlist, but only from their
   * private copies.
   *
   * @param directory the plug-in directory
   * @param loading whether the classes are loaded
   * @param parent the class loader with the engine and the SPI (used only with {@code
   *     LOAD_CLASSES})
   * @param allowlist the allowlist to enforce, or {@code null} to accept every JAR
   * @return the checks, the JARs and the problems
   */
  public static Result load(
      Path directory,
      PluginLoading loading,
      ClassLoader parent,
      @Nullable PluginAllowlist allowlist) {
    return load(directory, loading, parent, allowlist, null);
  }

  /**
   * Reads a plug-in directory as {@link #load(Path, PluginLoading, ClassLoader, PluginAllowlist)},
   * with the private copies of an allowlist below a given folder instead of the temporary directory
   * (the check runner has no shared temporary directory, PROJ-20 AC-7).
   *
   * @param directory the plug-in directory
   * @param loading whether the classes are loaded
   * @param parent the class loader with the engine and the SPI
   * @param allowlist the allowlist to enforce, or {@code null} to accept every JAR
   * @param snapshotParent the existing folder for the private copies, or {@code null} for the
   *     temporary directory
   * @return the checks, the JARs, the problems and the file each JAR was read from
   */
  public static Result load(
      Path directory,
      PluginLoading loading,
      ClassLoader parent,
      @Nullable PluginAllowlist allowlist,
      @Nullable Path snapshotParent) {
    List<Problem> problems = new ArrayList<>();
    SortedMap<String, Path> files = PluginJars.list(directory, problems);
    if (allowlist != null && !files.isEmpty()) {
      files = allowed(files, allowlist, problems, snapshotParent);
      if (!problems.isEmpty()) {
        return new Result(List.of(), List.of(), problems);
      }
    }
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
    return new Result(checks, jars, problems, files);
  }

  /**
   * The digest pass (AC-5): copies every JAR privately while computing its SHA-256 and compares it
   * with the allowlist; returns the copies by file name, or adds a problem for every JAR that
   * cannot be read or is not listed (then every copy is deleted).
   */
  private static SortedMap<String, Path> allowed(
      SortedMap<String, Path> files,
      PluginAllowlist allowlist,
      List<Problem> problems,
      @Nullable Path snapshotParent) {
    JarSnapshots snapshots;
    try {
      snapshots = JarSnapshots.create(snapshotParent);
    } catch (IOException | RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              "plug-in directory",
              "no private copy of the plug-in JARs can be created in the temporary directory ("
                  + e.getClass().getSimpleName()
                  + ")"));
      return new TreeMap<>();
    }
    SortedMap<String, Path> copies = new TreeMap<>();
    files.forEach((name, file) -> {
      String source = "plug-in " + name;
      JarSnapshots.Snapshot snapshot;
      try {
        snapshot = snapshots.copy(name, file);
      } catch (IOException | RuntimeException e) {
        // EC-5: as for an unreadable JAR without an allowlist
        problems.add(
            new Problem(OfeCode.PLUGIN_MANIFEST_INVALID, source, "the JAR cannot be read"));
        return;
      }
      if (allowlist.allows(snapshot.sha256())) {
        copies.put(name, snapshot.copy());
      } else {
        JarSnapshots.discard(snapshot);
        String entry = PluginAllowlist.entry(snapshot.sha256());
        problems.add(
            new Problem(
                OfeCode.PLUGIN_NOT_ALLOWED,
                source,
                "the JAR "
                    + entry
                    + " is not listed in "
                    + ConfigKey.PLUGIN_ALLOWLIST.fileName()
                    + "; nothing of it was read. Review it (ofe checks list) and add the entry "
                    + entry
                    + " to approve it, or remove the JAR"));
      }
    });
    if (!problems.isEmpty()) {
      snapshots.delete();
    }
    return copies;
  }

  /** What a loaded check answered about itself. */
  private record Answers(
      Check check,
      String id,
      String version,
      Set<ArtifactRef> definitions,
      Map<ArtifactRef, DefinitionPlugin> plugins) {}

  /**
   * Compares the loaded checks of one JAR with its manifest (PROJ-19 AC-7): one check per entry and
   * one entry per check, same id, version and definitions, and a {@code DefinitionPlugin} exactly
   * where the manifest says so. A check worker uses it for the JAR it loads (PROJ-20).
   *
   * @param read the JAR's manifest
   * @param sha256 the SHA-256 of the JAR
   * @param classes the checks loaded from the JAR
   * @param problems receives every problem ({@code PLUGIN_MANIFEST_MISMATCH}, {@code
   *     INVALID_CHECK})
   * @return the checks in manifest order, or {@code null} after a problem
   */
  public static @Nullable List<ManifestCheck> match(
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
