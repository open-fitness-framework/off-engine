package org.openfitnessframework.off.engine.e2e.appendixa;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.TestConfiguration;
import org.openfitnessframework.off.engine.e2e.appendixa.plugin.AppendixAAttributeCompletenessCheck;
import org.openfitnessframework.off.engine.e2e.appendixa.plugin.AppendixASchemaConformityCheck;
import org.openfitnessframework.off.engine.e2e.appendixa.plugin.FixtureDefinitionCheck;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.testchecks.TestManifests;

/**
 * Writes the test-only plug-in JAR that installs the PROJ-9 test configuration into a separately
 * started OFE (through {@code --plugin-dir}, PROJ-6): the plug-in classes, PROJ-9's {@code
 * TestConfiguration} and off-core's Appendix A fixture definitions, copied from the test class
 * path. The check classes themselves come from the runnable JAR.
 */
public final class AppendixAPlugin {

  /** File name of the plug-in JAR. */
  public static final String JAR_NAME = "appendix-a-test-configuration.jar";

  private static final FileTime FIXED = FileTime.from(Instant.parse("2026-12-05T00:00:00Z"));

  private static final List<Class<?>> CLASSES =
      List.of(
          FixtureDefinitionCheck.class,
          AppendixASchemaConformityCheck.class,
          AppendixAAttributeCompletenessCheck.class,
          TestConfiguration.class);

  private static final List<String> DEFINITIONS =
      List.of("schema-conformity-1.0.json", "attribute-completeness-1.0.json");

  private AppendixAPlugin() {}

  /**
   * Writes the plug-in JAR into a (new or empty) plug-in directory.
   *
   * @param pluginDir the directory
   * @return the JAR file
   * @throws IOException if writing fails
   */
  public static Path write(Path pluginDir) throws IOException {
    Files.createDirectories(pluginDir);
    Path jar = pluginDir.resolve(JAR_NAME);
    Manifest manifest = new Manifest();
    manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
    try (OutputStream file = Files.newOutputStream(jar);
        JarOutputStream out = new JarOutputStream(file, manifest)) {
      put(
          out,
          "META-INF/services/" + Check.class.getName(),
          (AppendixASchemaConformityCheck.class.getName()
                  + "\n"
                  + AppendixAAttributeCompletenessCheck.class.getName()
                  + "\n")
              .getBytes(StandardCharsets.UTF_8));
      for (Class<?> type : CLASSES) {
        String name = type.getName().replace('.', '/') + ".class";
        put(out, name, AppendixAFixtures.classpath("/" + name));
      }
      for (String definition : DEFINITIONS) {
        put(out, "appendix-a/" + definition, TestConfiguration.resource(definition));
      }
      // PROJ-19: the plug-in manifest, derived from the checks as a build step would derive it
      put(out, PluginManifestFormat.ENTRY, manifest());
    }
    return jar;
  }

  /**
   * The plug-in manifest of the JAR (PROJ-19 AC-21): both checks with their fixture definition and
   * whether they supply a {@code DefinitionPlugin} (attribute completeness does).
   *
   * @return the manifest bytes
   */
  public static byte[] manifest() {
    Map<ArtifactRef, String> paths =
        Map.of(
            TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY,
            "appendix-a/" + DEFINITIONS.get(0),
            TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS,
            "appendix-a/" + DEFINITIONS.get(1));
    return TestManifests.describing(
        List.of(new AppendixASchemaConformityCheck(), new AppendixAAttributeCompletenessCheck()),
        ref -> java.util.Objects.requireNonNull(paths.get(ref), "path"));
  }

  private static void put(JarOutputStream out, String name, byte[] bytes) throws IOException {
    JarEntry entry = new JarEntry(name);
    entry.setLastModifiedTime(FIXED);
    out.putNextEntry(entry);
    out.write(bytes);
    out.closeEntry();
  }
}
