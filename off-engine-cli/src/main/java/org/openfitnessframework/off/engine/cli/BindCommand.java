package org.openfitnessframework.off.engine.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingCode;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

/**
 * {@code ofe bind}: binds a file ({@code content}) or a directory snapshot ({@code manifest}) to an
 * asset binding and writes the binding as JCS. Calls {@link OffEngine#bind}.
 *
 * <p>Output: without {@code --out} the binding goes to stdout and the summary to stderr; with
 * {@code --out} the summary goes to stdout; with {@code --json} stdout gets one JSON document with
 * the binding and the summary facts. Nothing is written when the command fails.
 */
@Command(
    name = "bind",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Bind a file (digestKind content) or a directory (digestKind manifest) to an asset binding.",
      "Directories need --manifest-out: the manifest is written there and the binding digest is",
      "the SHA-256 of exactly those bytes. Exit 0 on success, 2 on invalid input."
    })
final class BindCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  @ParentCommand @Nullable Ofe ofe;

  @Parameters(index = "0", paramLabel = "<path>", description = "The file or directory to bind.")
  @Nullable Path path;

  @Option(names = "--asset-id", paramLabel = "<uri>", description = "assetId, an absolute URI.")
  @Nullable String assetId;

  @Option(
      names = "--representation-id",
      paramLabel = "<uri>",
      description = "representationId, an absolute URI.")
  @Nullable String representationId;

  @Option(
      names = "--snapshot-id",
      paramLabel = "<uri>",
      description = "snapshotId, an absolute URI.")
  @Nullable String snapshotId;

  @Option(
      names = "--manifest-out",
      paramLabel = "<file>",
      description = "Where to write the manifest (required for directories).")
  @Nullable Path manifestOut;

  @Option(
      names = "--out",
      paramLabel = "<file>",
      description = "Write the binding to this file instead of stdout.")
  @Nullable Path out;

  @Option(names = "--json", description = "Print one JSON document with the binding and summary.")
  boolean json;

  @Override
  public Integer call() {
    PrintWriter err = spec.commandLine().getErr();
    Path target = required(path);
    String label = "\"" + target + "\"";
    boolean directory =
        Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target);
    if (directory && manifestOut == null) {
      err.println("ofe: --manifest-out <file> is required for directories");
      return Ofe.EXIT_USAGE;
    }
    if (!directory
        && manifestOut != null
        && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
      err.println("ofe: --manifest-out applies only to directories; " + label + " is a file");
      return Ofe.EXIT_USAGE;
    }
    if (out != null && manifestOut != null && sameFile(out, manifestOut)) {
      err.println("ofe: --out and --manifest-out must name different files");
      return Ofe.EXIT_USAGE;
    }
    if (directory) {
      List<EngineViolation> inside = outputsInside(target);
      if (!inside.isEmpty()) {
        CliOutput.printViolations(err, inside, label);
        return Ofe.EXIT_USAGE;
      }
    }

    EngineValidation<BindResult> result =
        OffEngine.create().bind(target, assetId, representationId, snapshotId);
    if (!result.isValid()) {
      CliOutput.printViolations(err, result.violations(), label);
      return Ofe.EXIT_USAGE;
    }
    BindResult bound = result.value();
    byte[] binding = CliOutput.jcs(bound.binding().toJson());
    byte[] manifest = bound.manifest();
    if (manifest != null && manifestOut != null) {
      CliOutput.writeFile(manifestOut, manifest);
    }
    if (out != null) {
      CliOutput.writeFile(out, binding);
    }

    Ofe root = required(ofe);
    if (json) {
      CliOutput.write(root.stdout(), CliOutput.jcs(summaryJson(bound)));
    } else if (out != null) {
      CliOutput.write(root.stdout(), summaryText(target, bound));
    } else {
      CliOutput.write(root.stdout(), binding);
      err.print(summaryText(target, bound));
      err.flush();
    }
    return 0;
  }

  private List<EngineViolation> outputsInside(Path dir) {
    List<EngineViolation> violations = new ArrayList<>();
    Path real;
    try {
      real = dir.toRealPath();
    } catch (IOException e) {
      return violations; // the engine reports an unreadable directory
    }
    for (Path file : new Path[] {out, manifestOut}) {
      if (file != null && resolved(file).startsWith(real)) {
        violations.add(
            EngineViolation.of(
                BindingCode.OUTPUT_INSIDE_SNAPSHOT,
                EngineViolation.SNAPSHOT,
                "",
                "the output file "
                    + file
                    + " lies inside the directory being bound; the snapshot would contain its own"
                    + " output"));
      }
    }
    return violations;
  }

  /** The absolute path of an output file with its existing parent folders resolved. */
  private static Path resolved(Path file) {
    Path abs = file.toAbsolutePath().normalize();
    Path parent = abs.getParent();
    Path name = abs.getFileName();
    if (parent == null || name == null) {
      return abs;
    }
    try {
      return parent.toRealPath().resolve(name);
    } catch (IOException e) {
      return abs;
    }
  }

  private static boolean sameFile(Path a, Path b) {
    return resolved(a).equals(resolved(b));
  }

  private String summaryText(Path target, BindResult bound) {
    StringBuilder text = new StringBuilder();
    text.append("Bound ")
        .append(bound.manifest() == null ? "file" : "directory")
        .append(" \"")
        .append(target)
        .append("\"\n");
    text.append("  digestKind: ").append(bound.binding().digestKind().specName()).append('\n');
    text.append("  files:      ").append(bound.fileCount()).append('\n');
    text.append("  total size: ").append(bound.totalSize()).append(" bytes\n");
    text.append("  digest:     sha-256 ").append(bound.binding().digest().value()).append('\n');
    if (manifestOut != null) {
      text.append("  manifest:   ").append(manifestOut).append('\n');
    }
    if (out != null) {
      text.append("  binding:    ").append(out).append('\n');
    }
    return text.toString();
  }

  private JsonValue summaryJson(BindResult bound) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("binding", bound.binding().toJson());
    members.put("digestKind", new JsonString(bound.binding().digestKind().specName()));
    members.put("digest", bound.binding().digest().toJson());
    members.put("fileCount", new JsonNumber(Long.toString(bound.fileCount())));
    members.put("totalSize", new JsonNumber(Long.toString(bound.totalSize())));
    if (manifestOut != null) {
      members.put("manifestFile", new JsonString(manifestOut.toString()));
    }
    if (out != null) {
      members.put("bindingFile", new JsonString(out.toString()));
    }
    return new JsonObject(members);
  }

  private static <T> T required(@Nullable T value) {
    if (value == null) {
      throw new IllegalStateException("set by picocli");
    }
    return value;
  }
}
