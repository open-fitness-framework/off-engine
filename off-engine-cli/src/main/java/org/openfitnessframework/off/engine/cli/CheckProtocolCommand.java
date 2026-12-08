package org.openfitnessframework.off.engine.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.runner.CheckProtocol;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

/**
 * {@code ofe check-protocol [--version 1|2]}: prints an external check protocol schema (JSON Schema
 * 2020-12; request, response and declaration): v1 (PROJ-11) by default, v2 (PROJ-24, artifact
 * access) with {@code --version 2}, exactly as shipped, or with {@code --ref} / {@code --json} its
 * {@code ArtifactRef} as JCS. The subcommand has no {@code -V}: {@code --version} chooses the
 * protocol version; {@code ofe --version} prints the OFE's version.
 */
@Command(
    name = "check-protocol",
    description = {
      "Print an external check protocol schema (JSON Schema 2020-12): request, response",
      "and declaration (check.json) of external checks. Protocol v1 by default; v2 adds",
      "artifactParameters and read-only artifact copies listed in the request.",
      "The bytes are exactly the pinned ones; with --ref / --json print its ArtifactRef",
      "(id and SHA-256 digest of these bytes) instead."
    })
final class CheckProtocolCommand implements Callable<Integer> {

  @ParentCommand @Nullable Ofe ofe;

  @Spec CommandSpec spec = CommandSpec.create();

  @Option(
      names = {"-h", "--help"},
      usageHelp = true,
      description = "Show this help message and exit.")
  boolean help;

  @Option(
      names = "--version",
      paramLabel = "<n>",
      description = "The protocol version: 1 (default) or 2.")
  int version = 1;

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
    CheckProtocol format =
        CheckProtocol.of(version)
            .orElseThrow(() ->
                new ParameterException(
                    spec.commandLine(),
                    "Unknown protocol version "
                        + version
                        + " for --version: this OFE speaks 1 and 2"));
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
      throw new IllegalStateException("check-protocol runs as a subcommand of ofe");
    }
    return ofe;
  }
}
