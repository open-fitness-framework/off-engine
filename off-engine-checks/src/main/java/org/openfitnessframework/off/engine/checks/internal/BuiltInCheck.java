package org.openfitnessframework.off.engine.checks.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * Common parts of the built-in checks: id, the engine version, the published definition (a resource
 * in this JAR) and optional additional definitions supplied by a test configuration (PROJ-9 AC-3).
 */
public abstract class BuiltInCheck implements Check {

  private static final String BUILD_RESOURCE =
      "/org/openfitnessframework/off/engine/checks/ofe-checks.properties";

  private static final String VERSION = loadVersion();

  private final String id;
  private final ArtifactRef published;
  private final String resource;
  private final Map<ArtifactRef, byte[]> additional;

  /**
   * Creates the check.
   *
   * @param id the check id, an absolute URI
   * @param published the published definition
   * @param resource the class path resource of the published definition document
   * @param additional further definitions and their document bytes (test configuration only)
   */
  protected BuiltInCheck(
      String id, ArtifactRef published, String resource, Map<ArtifactRef, byte[]> additional) {
    this.id = Objects.requireNonNull(id, "id");
    this.published = Objects.requireNonNull(published, "published");
    this.resource = Objects.requireNonNull(resource, "resource");
    Map<ArtifactRef, byte[]> copy = new LinkedHashMap<>();
    additional.forEach((ref, bytes) -> copy.put(ref, bytes.clone()));
    if (copy.containsKey(published)) {
      throw new IllegalArgumentException("the published definition is declared already");
    }
    this.additional = copy;
  }

  /**
   * The version of the engine build these checks belong to.
   *
   * @return e.g. {@code 0.1.0-SNAPSHOT}
   */
  public static String engineVersion() {
    return VERSION;
  }

  @Override
  public final String id() {
    return id;
  }

  @Override
  public final String version() {
    return VERSION;
  }

  @Override
  public final Set<ArtifactRef> definitions() {
    Set<ArtifactRef> all = new LinkedHashSet<>();
    all.add(published);
    all.addAll(additional.keySet());
    return Set.copyOf(all);
  }

  @Override
  public final @Nullable InputStream openDefinition(ArtifactRef definition) {
    if (published.equals(definition)) {
      return BuiltInCheck.class.getResourceAsStream(resource);
    }
    byte[] bytes = additional.get(definition);
    return bytes == null ? null : new ByteArrayInputStream(bytes);
  }

  private static String loadVersion() {
    try (InputStream in = BuiltInCheck.class.getResourceAsStream(BUILD_RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + BUILD_RESOURCE + " is missing");
      }
      Properties properties = new Properties();
      properties.load(in);
      String version = properties.getProperty("version", "").strip();
      if (version.isEmpty() || version.startsWith("${")) {
        throw new IllegalStateException("the engine version was not filled in by the build");
      }
      return version;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
