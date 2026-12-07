package org.openfitnessframework.off.engine.registry.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * A check of a plug-in JAR as its manifest declares it (PROJ-19). Id, version and definitions come
 * from the manifest; the definition documents are read from the manifest paths of the JAR as data,
 * never through the plug-in's {@code openDefinition}.
 *
 * <p>Without loaded classes ({@code MANIFEST_ONLY}) it has no {@code DefinitionPlugin} and cannot
 * run. With loaded classes ({@code LOAD_CLASSES}) it wraps the plug-in's check, which matched the
 * manifest: {@link #execute(CheckContext)} runs it and {@link #definitionPlugin(ArtifactRef)}
 * returns its (guarded) plug-ins.
 */
public final class ManifestCheck implements Check {

  private final PluginManifests.Entry entry;
  private final Path jar;
  private final String jarFileName;
  private final Digest jarSha256;
  private final Map<ArtifactRef, PluginManifests.Definition> byRef;
  private final @Nullable Check loaded;
  private final Map<ArtifactRef, DefinitionPlugin> plugins;

  /**
   * Creates the check.
   *
   * @param entry the manifest entry
   * @param jar the JAR file
   * @param jarFileName the JAR's file name
   * @param jarSha256 the SHA-256 of the JAR file
   * @param loaded the plug-in's check that matched the entry, or {@code null} without classes
   * @param plugins the plug-in's guarded {@code DefinitionPlugin}s by definition (empty without
   *     classes)
   */
  public ManifestCheck(
      PluginManifests.Entry entry,
      Path jar,
      String jarFileName,
      Digest jarSha256,
      @Nullable Check loaded,
      Map<ArtifactRef, DefinitionPlugin> plugins) {
    this.entry = Objects.requireNonNull(entry, "entry");
    this.jar = Objects.requireNonNull(jar, "jar");
    this.jarFileName = Objects.requireNonNull(jarFileName, "jarFileName");
    this.jarSha256 = Objects.requireNonNull(jarSha256, "jarSha256");
    Map<ArtifactRef, PluginManifests.Definition> index = new LinkedHashMap<>();
    entry.definitions().forEach(d -> index.put(d.ref(), d));
    this.byRef = index;
    this.loaded = loaded;
    this.plugins = Map.copyOf(plugins);
  }

  /**
   * The JAR's file name.
   *
   * @return the file name
   */
  public String jarFileName() {
    return jarFileName;
  }

  /**
   * The SHA-256 of the JAR file.
   *
   * @return the digest
   */
  public Digest jarSha256() {
    return jarSha256;
  }

  /**
   * Whether the manifest says the check supplies a {@code DefinitionPlugin} for a definition.
   *
   * @param definition one of the definitions
   * @return {@code true} if {@code definitionPlugin} is true for it
   */
  public boolean declaresPlugin(ArtifactRef definition) {
    PluginManifests.Definition d = byRef.get(definition);
    return d != null && d.definitionPlugin();
  }

  /**
   * Whether the plug-in's classes are loaded in this process.
   *
   * @return {@code true} with {@code LOAD_CLASSES}
   */
  public boolean isLoaded() {
    return loaded != null;
  }

  @Override
  public String id() {
    return entry.id();
  }

  @Override
  public String version() {
    return entry.version();
  }

  @Override
  public Set<ArtifactRef> definitions() {
    return new LinkedHashSet<>(byRef.keySet());
  }

  @Override
  public @Nullable InputStream openDefinition(ArtifactRef definition) throws IOException {
    PluginManifests.Definition d = byRef.get(definition);
    return d == null ? null : PluginManifests.open(jar, d.path());
  }

  @Override
  public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
    return Optional.ofNullable(plugins.get(definition));
  }

  @Override
  public CheckResult execute(CheckContext context) throws Exception {
    Check check = loaded;
    if (check == null) {
      throw new IllegalStateException(
          "the plug-in's classes are not loaded in this process; its checks run in the runner");
    }
    return check.execute(context);
  }
}
