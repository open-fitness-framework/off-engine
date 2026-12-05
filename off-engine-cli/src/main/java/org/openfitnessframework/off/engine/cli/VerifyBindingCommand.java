package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.binding.BindingSource;
import org.openfitnessframework.off.engine.binding.BindingSources;
import org.openfitnessframework.off.engine.binding.ManifestDifferences;
import org.openfitnessframework.off.engine.binding.VerificationResult;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.Spec;

/**
 * {@code ofe verify-binding}: checks a file or directory against an asset binding taken from a
 * binding file, a report, or an evaluation request (optionally pinned by a decision). Calls {@link
 * BindingSources} and {@link OffEngine#verifyBinding}. Exit 0 match, 1 mismatch, 2 invalid input.
 */
@Command(
    name = "verify-binding",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Check a file or directory against an asset binding; compares bytes only.",
      "Exactly one of --binding, --from-report, --from-request; --decision only with",
      "--from-request. Exit 0 if the data matches, 1 if not, 2 on invalid input."
    })
final class VerifyBindingCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  @ParentCommand @Nullable Ofe ofe;

  @Parameters(index = "0", paramLabel = "<path>", description = "The file or directory to check.")
  @Nullable Path path;

  @Option(names = "--binding", paramLabel = "<file>", description = "An asset binding (JSON).")
  @Nullable Path bindingFile;

  @Option(
      names = "--from-report",
      paramLabel = "<file>",
      description =
          "A fitness report (compact JWS or decoded JSON); its signature is NOT verified.")
  @Nullable Path reportFile;

  @Option(
      names = "--from-request",
      paramLabel = "<file>",
      description = "An evaluation request (JSON); its subject is the binding.")
  @Nullable Path requestFile;

  @Option(
      names = "--decision",
      paramLabel = "<file>",
      description = "A fitness decision whose request.digest must pin the --from-request file.")
  @Nullable Path decisionFile;

  @Option(
      names = "--manifest",
      paramLabel = "<file>",
      description = "The bound manifest: lists every changed, added and removed file.")
  @Nullable Path manifestFile;

  @Option(names = "--json", description = "Print one JSON document with the result.")
  boolean json;

  @Override
  public Integer call() {
    PrintWriter err = spec.commandLine().getErr();
    Path target = required(path);
    int sources =
        (bindingFile == null ? 0 : 1)
            + (reportFile == null ? 0 : 1)
            + (requestFile == null ? 0 : 1);
    if (sources != 1) {
      err.println(
          "ofe: give exactly one of --binding, --from-report, --from-request (found "
              + sources
              + ")");
      return Ofe.EXIT_USAGE;
    }
    if (decisionFile != null && requestFile == null) {
      err.println("ofe: --decision can only be used together with --from-request");
      return Ofe.EXIT_USAGE;
    }

    EngineValidation<BindingSource> source = readSource();
    if (!source.isValid()) {
      CliOutput.printViolations(err, source.violations(), "\"" + target + "\"");
      return Ofe.EXIT_USAGE;
    }
    byte[] manifest = manifestFile == null ? null : CliOutput.readFile(manifestFile, "--manifest");
    EngineValidation<VerificationResult> result =
        OffEngine.create().verifyBinding(target, source.value().binding(), manifest);
    if (!result.isValid()) {
      CliOutput.printViolations(err, result.violations(), "\"" + target + "\"");
      return Ofe.EXIT_USAGE;
    }
    VerificationResult verification = result.value();
    Ofe root = required(ofe);
    if (json) {
      CliOutput.write(root.stdout(), CliOutput.jcs(toJson(source.value(), verification)));
    } else {
      CliOutput.write(root.stdout(), toText(target, source.value(), verification));
    }
    return verification.match() ? 0 : Ofe.EXIT_MISMATCH;
  }

  private EngineValidation<BindingSource> readSource() {
    if (bindingFile != null) {
      return BindingSources.fromBinding(CliOutput.readFile(bindingFile, "--binding"));
    }
    if (reportFile != null) {
      return BindingSources.fromReport(CliOutput.readFile(reportFile, "--from-report"));
    }
    byte[] request = CliOutput.readFile(required(requestFile), "--from-request");
    byte[] decision = decisionFile == null ? null : CliOutput.readFile(decisionFile, "--decision");
    return BindingSources.fromRequest(request, decision);
  }

  private Path sourceFile() {
    return required(
        bindingFile != null ? bindingFile : reportFile != null ? reportFile : requestFile);
  }

  private String toText(Path target, BindingSource source, VerificationResult result) {
    StringBuilder text = new StringBuilder();
    text.append("Source:     ")
        .append(source.kind().jsonName())
        .append(" (")
        .append(sourceFile())
        .append(')');
    if (source.kind() == BindingSource.Kind.REPORT) {
      text.append("; the report's signature was NOT verified");
    }
    text.append('\n');
    if (source.decisionId() != null) {
      text.append("Decision:   ")
          .append(source.decisionId())
          .append(" (the request is the one it pinned)\n");
    }
    text.append("Path:       ").append(target).append('\n');
    text.append("digestKind: ").append(result.digestKind().specName()).append('\n');
    text.append("Expected:   sha-256 ").append(result.expected().value()).append('\n');
    if (result.actual() != null) {
      text.append("Actual:     sha-256 ").append(result.actual().value()).append('\n');
    }
    text.append("Result:     ").append(result.match() ? "match" : "mismatch").append('\n');
    ManifestDifferences differences = result.differences();
    if (differences != null) {
      differences.changed().forEach(p -> text.append("  changed  ").append(p).append('\n'));
      differences.added().forEach(p -> text.append("  added    ").append(p).append('\n'));
      differences.removed().forEach(p -> text.append("  removed  ").append(p).append('\n'));
    } else if (!result.match() && result.digestKind().specName().equals("manifest")) {
      text.append(
          "Hint: run again with --manifest <file> (the bound manifest) to see which files differ.\n");
    }
    return text.toString();
  }

  private JsonValue toJson(BindingSource source, VerificationResult result) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("result", new JsonString(result.match() ? "match" : "mismatch"));
    members.put("source", new JsonString(source.kind().jsonName()));
    members.put("signatureVerified", new JsonBoolean(source.signatureVerified()));
    members.put("digestKind", new JsonString(result.digestKind().specName()));
    members.put("expected", result.expected().toJson());
    if (result.actual() != null) {
      members.put("actual", result.actual().toJson());
    }
    if (source.decisionId() != null) {
      members.put("decision", new JsonString(source.decisionId()));
    }
    ManifestDifferences differences = result.differences();
    if (differences != null) {
      members.put("changed", strings(differences.changed()));
      members.put("added", strings(differences.added()));
      members.put("removed", strings(differences.removed()));
    }
    return new JsonObject(members);
  }

  private static JsonArray strings(List<String> values) {
    List<JsonValue> elements = new ArrayList<>(values.size());
    values.forEach(v -> elements.add(new JsonString(v)));
    return new JsonArray(elements);
  }

  private static <T> T required(@Nullable T value) {
    if (value == null) {
      throw new IllegalStateException("set by picocli");
    }
    return value;
  }
}
