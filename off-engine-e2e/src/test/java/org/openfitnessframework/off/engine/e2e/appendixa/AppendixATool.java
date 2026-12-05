package org.openfitnessframework.off.engine.e2e.appendixa;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.RequirementResult;

/**
 * The Java steps of {@code scripts/appendix-a-demo} (PROJ-10 AC-13). Two commands:
 *
 * <ul>
 *   <li>{@code plugin <dir>}: writes the test-only plug-in JAR with the PROJ-9 test configuration;
 *   <li>{@code evaluate --report <jws> --binding <file> --jwks <file> --method <ref json> --profile
 *       <file> --strict-profile <file>}: verifies the report with off-core, prints its summary and
 *       evaluates it with off-core's evaluator against both profiles; exit 0 if the decisions are
 *       {@code FIT} and {@code NOT_FIT}, 1 otherwise.
 * </ul>
 */
public final class AppendixATool {

  private AppendixATool() {}

  /**
   * Runs a command.
   *
   * @param args the command line
   * @throws Exception on any failure
   */
  public static void main(String[] args) throws Exception {
    if (args.length == 2 && args[0].equals("plugin")) {
      AppendixAPlugin.write(Path.of(args[1]));
      return;
    }
    if (args.length > 0 && args[0].equals("evaluate")) {
      System.exit(evaluate(options(args), System.out));
    }
    System.err.println(
        "usage: AppendixATool plugin <dir> | evaluate --report <jws> --binding <file> --jwks"
            + " <file> --method <ref json> --profile <file> --strict-profile <file>");
    System.exit(2);
  }

  private static Map<String, String> options(String[] args) {
    Map<String, String> options = new HashMap<>();
    for (int i = 1; i + 1 < args.length; i += 2) {
      options.put(args[i], args[i + 1]);
    }
    for (String name :
        List.of("--report", "--binding", "--jwks", "--method", "--profile", "--strict-profile")) {
      if (!options.containsKey(name)) {
        throw new IllegalArgumentException("missing option " + name);
      }
    }
    return options;
  }

  private static byte[] read(Map<String, String> options, String name) throws Exception {
    return Files.readAllBytes(Path.of(java.util.Objects.requireNonNull(options.get(name))));
  }

  static int evaluate(Map<String, String> options, PrintStream out) throws Exception {
    byte[] jws = read(options, "--report");
    AppendixAEvaluation evaluation = AppendixAEvaluation.fromJwks(read(options, "--jwks"));
    Validation<VerifiedReport> verified = evaluation.verify(jws);
    if (!verified.isValid()) {
      out.println("The report does NOT verify with the JWKS: " + verified.violations());
      return 1;
    }
    VerifiedReport report = verified.value();
    printReport(report, out);

    AssetBinding binding =
        AssetBinding.read(OffJson.parse(read(options, "--binding")).value()).value();
    ArtifactRef method =
        ArtifactRef.read(
                OffJson.parse(
                        java.util.Objects.requireNonNull(options.get("--method"))
                            .strip()
                            .getBytes(StandardCharsets.UTF_8))
                    .value())
            .value();
    Instant evaluatedAt = report.credential().validFrom().plusSeconds(60);
    FitnessDecision fit =
        evaluation.evaluate(
            jws,
            report.credential().id(),
            binding,
            read(options, "--profile"),
            List.of(method),
            evaluatedAt);
    printDecision(read(options, "--profile"), fit, evaluatedAt, out);
    FitnessDecision notFit =
        evaluation.evaluate(
            jws,
            report.credential().id(),
            binding,
            read(options, "--strict-profile"),
            List.of(method),
            evaluatedAt);
    printDecision(read(options, "--strict-profile"), notFit, evaluatedAt, out);
    boolean expected =
        fit.result() == DecisionResult.FIT && notFit.result() == DecisionResult.NOT_FIT;
    out.println();
    out.println(
        expected
            ? "As in the specification: one report, FIT at 0.98 and NOT_FIT at 0.995."
            : "UNEXPECTED: the decisions differ from FIT and NOT_FIT.");
    return expected ? 0 : 1;
  }

  private static void printReport(VerifiedReport verified, PrintStream out) {
    FitnessReport body = verified.credential().offReport();
    out.println("Report " + verified.credential().id());
    out.println("  signature:  verified (off-core ReportVerifier, kid " + verified.kid() + ")");
    out.println("  issuer:     " + verified.credential().issuer());
    out.println(
        "  valid:      from "
            + verified.credential().validFrom()
            + (verified.credential().validUntil() == null
                ? ""
                : " until " + verified.credential().validUntil()));
    out.println(
        "  subject:    "
            + body.subject().snapshotId()
            + " ("
            + body.subject().digestKind().name().toLowerCase(java.util.Locale.ROOT)
            + " sha-256 "
            + body.subject().digest().value()
            + ")");
    out.println("  method:     " + body.assessment().method().id());
    for (AssertionRecord record : body.assertions()) {
      StringBuilder line = new StringBuilder("  record ").append(record.id()).append(": ");
      if (record.result() != null) {
        line.append(record.result().outcome().specName());
      } else {
        line.append(java.util.Objects.requireNonNull(record.executionStatus()).specName());
        if (record.value() != null) {
          line.append(", value ").append(record.value().value());
        }
        if (record.details() != null) {
          record
              .details()
              .members()
              .forEach((k, v) ->
                  line.append(", ")
                      .append(k)
                      .append(' ')
                      .append(new String(Jcs.write(v).value(), StandardCharsets.UTF_8)));
        }
      }
      out.println(line);
    }
    for (EvidenceItem item : body.evidence()) {
      out.println(
          "  evidence "
              + item.id()
              + ": "
              + item.role().specName()
              + ", "
              + item.mediaType()
              + ", sha-256 "
              + item.resource().digest().value());
    }
  }

  private static void printDecision(
      byte[] profileBytes, FitnessDecision decision, Instant evaluatedAt, PrintStream out) {
    FitnessProfile profile = FitnessProfile.read(profileBytes).value();
    out.println();
    out.println(
        "Decision for profile "
            + profile.id()
            + " version "
            + profile.version()
            + " (evaluatedAt "
            + evaluatedAt
            + "): "
            + (decision.result() == null ? decision.evaluationStatus() : decision.result()));
    for (RequirementResult result : decision.requirementResults()) {
      Requirement requirement =
          profile.requirements().stream()
              .filter(r -> r.id().equals(result.id()))
              .findFirst()
              .orElseThrow();
      out.println(
          "  "
              + result.id()
              + ": "
              + result.outcome().specName()
              + " "
              + result.reasons()
              + "  condition "
              + new String(
                  Jcs.write(requirement.condition().toJson()).value(), StandardCharsets.UTF_8));
    }
  }
}
