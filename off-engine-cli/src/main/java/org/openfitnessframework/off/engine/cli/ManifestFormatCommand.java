package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.binding.ManifestFormat;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code ofe manifest-format}: prints the manifest format v1 schema (JSON Schema 2020-12) exactly
 * as shipped, or with {@code --ref} / {@code --json} its {@code ArtifactRef} as JCS.
 */
@Command(
    name = "manifest-format",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Print the manifest format v1 schema (JSON Schema 2020-12).",
      "The bytes are exactly the pinned ones; with --ref / --json print its ArtifactRef",
      "(id and SHA-256 digest of these bytes) instead."
    })
final class ManifestFormatCommand implements Callable<Integer> {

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
    ManifestFormat format = OffEngine.create().manifestFormat();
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
      throw new IllegalStateException("manifest-format runs as a subcommand of ofe");
    }
    return ofe;
  }
}
