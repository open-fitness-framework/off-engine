package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.OffEngine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code ofe order-format}: prints the order format v1 schema (JSON Schema 2020-12) exactly as
 * shipped, or with {@code --ref} / {@code --json} its {@code ArtifactRef} as JCS.
 */
@Command(
    name = "order-format",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Print the order format v1 schema (JSON Schema 2020-12).",
      "The bytes are exactly the pinned ones; with --ref / --json print its ArtifactRef",
      "(id and SHA-256 digest of these bytes) instead."
    })
final class OrderFormatCommand implements Callable<Integer> {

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
    var artifact = OffEngine.create().orderFormat();
    ArtifactRef artifactRef = artifact.ref();
    byte[] bytes = ref ? CliOutput.jcs(artifactRef.toJson()) : artifact.bytes();
    if (out != null) {
      CliOutput.writeFile(out, bytes);
    } else {
      CliOutput.write(parent().stdout(), bytes);
    }
    return 0;
  }

  private Ofe parent() {
    if (ofe == null) {
      throw new IllegalStateException("order-format runs as a subcommand of ofe");
    }
    return ofe;
  }
}
