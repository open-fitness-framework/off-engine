package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code ofe plugin-manifest} (PROJ-19 AC-1): prints the plug-in manifest format v1 schema (JSON
 * Schema 2020-12) exactly as shipped, or with {@code --ref} / {@code --json} its {@code
 * ArtifactRef} as JCS.
 */
@Command(
    name = "plugin-manifest",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Print the plug-in manifest format v1 schema (JSON Schema 2020-12): the format of",
      "META-INF/ofe/plugin-manifest.json, which every check plug-in JAR must contain.",
      "The bytes are exactly the pinned ones; with --ref / --json print its ArtifactRef",
      "(id and SHA-256 digest of these bytes) instead."
    })
final class PluginManifestCommand implements Callable<Integer> {

  @ParentCommand @Nullable Ofe ofe;

  @Option(
      names = {"--ref", "--json"},
      description = "Print the ArtifactRef of the schema instead of the schema.")
  boolean ref;

  @Option(
      names = "--out",
      paramLabel = "<file>",
      description = "Write to this file instead of stdout.")
  @Nullable Path out;

  @Override
  public Integer call() {
    PluginManifestFormat format = PluginManifestFormat.v1();
    byte[] bytes = ref ? CliOutput.jcs(format.ref().toJson()) : format.bytes();
    if (out != null) {
      CliOutput.writeFile(out, bytes);
    } else {
      CliOutput.write(parent().stdout(), bytes);
    }
    return 0;
  }

  private Ofe parent() {
    if (ofe == null) {
      throw new IllegalStateException("plugin-manifest runs as a subcommand of ofe");
    }
    return ofe;
  }
}
