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
 * {@code ofe method}: prints the OFE method document v1, named by every report as assessment.method
 * exactly as shipped, or with {@code --ref} / {@code --json} its {@code ArtifactRef} as JCS.
 */
@Command(
    name = "method",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Print the OFE method document v1 (https://open-fitness-framework.org/ofe/method/v1).",
      "The bytes are exactly the pinned ones; with --ref / --json print its ArtifactRef",
      "(id and SHA-256 digest of these bytes) instead."
    })
final class MethodCommand implements Callable<Integer> {

  @ParentCommand @Nullable Ofe ofe;

  @Option(
      names = {"--ref", "--json"},
      description = "Print the ArtifactRef of the method document instead of the method document.")
  boolean ref;

  @Option(
      names = "--out",
      paramLabel = "<file>",
      description = "Write to this file instead of stdout.")
  @Nullable Path out;

  @Override
  public Integer call() {
    var artifact = OffEngine.create().method();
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
      throw new IllegalStateException("method runs as a subcommand of ofe");
    }
    return ofe;
  }
}
