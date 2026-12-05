package org.openfitnessframework.off.engine.testchecks;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * A configurable check for tests: id, version, definitions with their bytes and a behaviour. Test
 * scope only; never registered in a service file, so never part of the shipped registry.
 */
public class TestCheck implements Check {

  /** What the check does when executed. */
  @FunctionalInterface
  public interface Behaviour {
    @Nullable CheckResult run(CheckContext context) throws Exception;
  }

  private final String id;
  private final String version;
  private final Map<ArtifactRef, byte[]> documents;
  private final Behaviour behaviour;
  private final @Nullable DefinitionPlugin plugin;

  public TestCheck(
      String id, String version, Behaviour behaviour, TestDefinitions.Definition... ds) {
    this(id, version, behaviour, null, ds);
  }

  public TestCheck(
      String id,
      String version,
      Behaviour behaviour,
      @Nullable DefinitionPlugin plugin,
      TestDefinitions.Definition... ds) {
    this.id = id;
    this.version = version;
    this.behaviour = behaviour;
    this.plugin = plugin;
    Map<ArtifactRef, byte[]> map = new LinkedHashMap<>();
    for (TestDefinitions.Definition d : ds) {
      map.put(d.ref(), d.bytes());
    }
    this.documents = map;
  }

  /** A check whose definition documents are given explicitly (e.g. wrong bytes). */
  public TestCheck(String id, Map<ArtifactRef, byte[]> documents) {
    this.id = id;
    this.version = "1";
    this.behaviour = c -> null;
    this.plugin = null;
    this.documents = new LinkedHashMap<>(documents);
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public String version() {
    return version;
  }

  @Override
  public Set<ArtifactRef> definitions() {
    return new LinkedHashSet<>(documents.keySet());
  }

  @Override
  public @Nullable InputStream openDefinition(ArtifactRef definition) {
    byte[] bytes = documents.get(definition);
    return bytes == null ? null : new ByteArrayInputStream(bytes);
  }

  @Override
  public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
    return Optional.ofNullable(plugin);
  }

  @Override
  @SuppressWarnings("NullAway") // a misbehaving check may return null
  public CheckResult execute(CheckContext context) throws Exception {
    return behaviour.run(context);
  }

  /** Convenience: a list of definitions. */
  public static List<TestDefinitions.Definition> list(TestDefinitions.Definition... ds) {
    return List.of(ds);
  }
}
