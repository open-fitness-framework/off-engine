package org.openfitnessframework.off.engine.testchecks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;
import org.openfitnessframework.off.engine.spi.Check;

/** Writes plug-in manifests (PROJ-19) for test plug-in JARs. */
public final class TestManifests {

  private TestManifests() {}

  /** One definition of a manifest check. */
  public record Def(ArtifactRef ref, String path, boolean definitionPlugin) {}

  /** One manifest check. */
  public record Entry(String id, String version, List<Def> definitions) {}

  /**
   * The manifest bytes for the given entries.
   *
   * @param entries the checks
   * @return the manifest (JCS)
   */
  public static byte[] manifest(List<Entry> entries) {
    List<JsonValue> checks = new ArrayList<>();
    for (Entry entry : entries) {
      List<JsonValue> defs = new ArrayList<>();
      for (Def d : entry.definitions()) {
        Map<String, JsonValue> m = new LinkedHashMap<>();
        m.put("definition", d.ref().toJson());
        m.put("path", new JsonString(d.path()));
        m.put("definitionPlugin", new JsonBoolean(d.definitionPlugin()));
        defs.add(new JsonObject(m));
      }
      Map<String, JsonValue> c = new LinkedHashMap<>();
      c.put("id", new JsonString(entry.id()));
      c.put("version", new JsonString(entry.version()));
      c.put("definitions", new JsonArray(defs));
      checks.add(new JsonObject(c));
    }
    Map<String, JsonValue> root = new LinkedHashMap<>();
    root.put("format", new JsonString(PluginManifestFormat.ID));
    root.put("checks", new JsonArray(checks));
    return Jcs.write(new JsonObject(root)).value();
  }

  /**
   * The manifest that describes check objects exactly as they answer (the way a plug-in author
   * would generate it at build time).
   *
   * @param checks the checks of the JAR
   * @param path where each definition document lies inside the JAR
   * @return the manifest bytes
   */
  public static byte[] describing(
      List<? extends Check> checks, Function<ArtifactRef, String> path) {
    List<Entry> entries = new ArrayList<>();
    for (Check check : checks) {
      List<Def> defs = new ArrayList<>();
      check.definitions().stream()
          .sorted(
              java.util.Comparator.comparing(ArtifactRef::id)
                  .thenComparing(r -> r.digest().value()))
          .forEach(ref ->
              defs.add(new Def(ref, path.apply(ref), check.definitionPlugin(ref).isPresent())));
      entries.add(new Entry(check.id(), check.version(), defs));
    }
    return manifest(entries);
  }
}
