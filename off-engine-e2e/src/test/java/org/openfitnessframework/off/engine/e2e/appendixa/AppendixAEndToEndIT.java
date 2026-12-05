package org.openfitnessframework.off.engine.e2e.appendixa;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DecisionResult;
import org.openfitnessframework.off.core.model.EvaluationStatus;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.RequirementOutcome;
import org.openfitnessframework.off.core.model.RequirementResult;

/**
 * PROJ-10 AC-4 to AC-12: the specification's Appendix A example with the runnable JAR started as
 * separate processes ({@code ofe keys generate}, {@code bind}, {@code assess}, {@code keys
 * export-jwks}) and off-core's {@code ReportVerifier} and {@code Evaluator}. One report serves both
 * profiles; three negative checks show the binding.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppendixAEndToEndIT {

  static final String GPKG_REPRESENTATION = "https://data.city.example/buildings/geopackage";
  static final String CSV_REPRESENTATION = "https://data.city.example/buildings/csv";
  static final String UNITLESS = "http://qudt.org/vocab/unit/UNITLESS";

  private AppendixARun run;
  private Path gpkg;
  private Path csv;
  private byte[] loose;
  private byte[] strict;
  private ArtifactRef method;
  private AppendixAEvaluation evaluation;
  private List<AppendixARun.Exit> steps;

  @BeforeAll
  void runTheExample(@TempDir Path dir) throws IOException {
    Path data = Files.createDirectories(dir.resolve("data"));
    Path artifacts = Files.createDirectories(dir.resolve("artifacts"));
    gpkg = copy(AppendixAFixtures.GPKG, data);
    csv = copy(AppendixAFixtures.CSV, data);
    for (String name :
        List.of(
            AppendixAFixtures.SCHEMA,
            AppendixAFixtures.PROFILE_098,
            AppendixAFixtures.PROFILE_0995,
            AppendixAFixtures.INDEX)) {
      copy(name, artifacts);
    }
    loose = AppendixAFixtures.resource(AppendixAFixtures.PROFILE_098);
    strict = AppendixAFixtures.resource(AppendixAFixtures.PROFILE_0995);
    Path ofeJar = Path.of(Objects.requireNonNull(System.getProperty("ofe.jar"), "ofe.jar"));
    run = new AppendixARun(ofeJar, Files.createDirectories(dir.resolve("work")), artifacts);
    ArtifactRef profile = profileRef(loose);
    steps =
        List.of(
            run.generateKey(),
            run.bind(gpkg, GPKG_REPRESENTATION),
            run.assess(gpkg, profile),
            run.bind(csv, CSV_REPRESENTATION),
            run.assess(csv, profile),
            run.exportJwks());
    method = run.method();
    evaluation = AppendixAEvaluation.fromJwks(Files.readAllBytes(run.jwksFile()));
  }

  private static Path copy(String name, Path folder) throws IOException {
    return Files.write(folder.resolve(name), AppendixAFixtures.resource(name));
  }

  private static ArtifactRef profileRef(byte[] profile) {
    return new ArtifactRef(AppendixAFixtures.PROFILE_ID, Digests.sha256(profile));
  }

  private byte[] report(Path data) throws IOException {
    return Files.readAllBytes(run.reportFile(data));
  }

  private VerifiedReport verified(Path data) throws IOException {
    Validation<VerifiedReport> verified = evaluation.verify(report(data));
    assertThat(verified.violations()).isEmpty();
    return verified.value();
  }

  private FitnessReport body(Path data) throws IOException {
    return verified(data).credential().offReport();
  }

  private Instant evaluatedAt() throws IOException {
    // the CLI process signs with the system clock: one minute after validFrom is always valid
    return verified(gpkg).credential().validFrom().plusSeconds(60);
  }

  private FitnessDecision decide(
      byte[] jws, AssetBinding subject, byte[] profile, List<ArtifactRef> methods)
      throws IOException {
    String reportId = verified(gpkg).credential().id();
    return evaluation.evaluate(jws, reportId, subject, profile, methods, evaluatedAt());
  }

  /**
   * Changes exactly one byte of the decoded payload: a letter of the evidence description, so the
   * payload stays a valid credential and only the signature no longer matches.
   */
  static byte[] tamper(byte[] jws) {
    String text = new String(jws, StandardCharsets.US_ASCII);
    int first = text.indexOf('.');
    int last = text.lastIndexOf('.');
    byte[] payload = Base64.getUrlDecoder().decode(text.substring(first + 1, last));
    String json = new String(payload, StandardCharsets.UTF_8);
    int at = json.indexOf("Validation log");
    assertThat(at).isNotNegative();
    payload[at] = (byte) 'v';
    return (text.substring(0, first + 1)
            + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
            + text.substring(last))
        .getBytes(StandardCharsets.US_ASCII);
  }

  private static RequirementResult requirement(FitnessDecision decision, String id) {
    return decision.requirementResults().stream()
        .filter(r -> r.id().equals(id))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> exclusionReasons(FitnessDecision decision) {
    return decision.requirementResults().stream()
        .flatMap(r -> r.excludedTrace().stream())
        .flatMap(e -> e.reasons().stream())
        .distinct()
        .toList();
  }

  @Test
  @DisplayName("AC-4: bind and assess on the GeoPackage exit 0 and write a report")
  void bindAndAssessSucceed() {
    for (AppendixARun.Exit exit : steps) {
      assertThat(exit.code()).as(exit.command() + "\n" + exit.stderr()).isEqualTo(0);
    }
    assertThat(run.reportFile(gpkg)).isNotEmptyFile();
    assertThat(run.reportFile(csv)).isNotEmptyFile();
  }

  @Test
  @DisplayName("AC-5: the report verifies against the JWKS and its records match the profile")
  void reportVerifiesAndMatchesTheProfile() throws IOException {
    VerifiedReport verified = verified(gpkg);
    assertThat(verified.credential().issuer()).isEqualTo(AppendixAEvaluation.ISSUER);
    assertThat(verified.kid()).isEqualTo(evaluation.kid());
    FitnessReport body = verified.credential().offReport();
    assertThat(body.subject()).isEqualTo(run.binding(gpkg));
    assertThat(body.assessment().method()).isEqualTo(method);

    FitnessProfile profile = FitnessProfile.read(loose).value();
    List<AssertionRecord> records = body.assertions();
    assertThat(records)
        .extracting(AssertionRecord::id)
        .containsExactly("schema", "height-completeness");
    for (int i = 0; i < records.size(); i++) {
      Requirement requirement = profile.requirements().get(i);
      assertThat(records.get(i).definition()).isEqualTo(requirement.statement().definition());
      assertThat(Jcs.write(records.get(i).parameters()).value())
          .isEqualTo(Jcs.write(requirement.statement().parameters()).value());
    }

    AssertionRecord schema = records.get(0);
    assertThat(Objects.requireNonNull(schema.result()).outcome().specName())
        .isEqualTo("earl:passed");

    AssertionRecord completeness = records.get(1);
    assertThat(Objects.requireNonNull(completeness.executionStatus()).specName())
        .isEqualTo("completed");
    assertThat(Objects.requireNonNull(completeness.value()).type().name()).isEqualTo("DECIMAL");
    assertThat(completeness.value().value()).isEqualTo("0.987");
    assertThat(completeness.value().unit()).isEqualTo(UNITLESS);
    JsonObject details = Objects.requireNonNull(completeness.details());
    assertThat(details.members())
        .containsEntry("eligibleRecords", new JsonString("1000"))
        .containsEntry("presentRecords", new JsonString("987"))
        .hasSize(2);
  }

  @Test
  @DisplayName(
      "AC-6: exactly one evidence item, the schema log, stored with its digest, value-free")
  void oneValueFreeEvidenceItem() throws IOException {
    FitnessReport body = body(gpkg);
    assertThat(body.evidence()).hasSize(1);
    EvidenceItem item = body.evidence().getFirst();
    assertThat(item.role().specName()).isEqualTo("log");
    assertThat(body.assertions().get(0).evidence()).containsExactly(item.id());
    assertThat(body.assertions().get(1).evidence()).isEmpty();

    Path file = run.evidenceDir().resolve(item.resource().digest().value());
    assertThat(file).isRegularFile();
    byte[] bytes = Files.readAllBytes(file);
    assertThat(Digests.sha256(bytes)).isEqualTo(item.resource().digest());

    String text = new String(bytes, StandardCharsets.UTF_8);
    List<BuildingsGenerator.Building> buildings = BuildingsGenerator.buildings();
    List<String> values =
        Stream.concat(
                buildings.stream()
                    .flatMap(b -> Stream.of(b.buildingId(), b.use(), b.height()))
                    .filter(Objects::nonNull),
                Stream.of(BuildingsGenerator.USES))
            .map(Objects::toString)
            .distinct()
            .toList();
    for (String value : values) {
      assertThat(text)
          .as("evidence must not contain the attribute value " + value)
          .doesNotContain(value);
    }
  }

  @Test
  @DisplayName("AC-7: the CSV gives the same outcomes, values and details")
  void csvGivesTheSameRecords() throws IOException {
    List<AssertionRecord> fromGpkg = body(gpkg).assertions();
    List<AssertionRecord> fromCsv = body(csv).assertions();
    assertThat(fromCsv).hasSameSizeAs(fromGpkg);
    for (int i = 0; i < fromGpkg.size(); i++) {
      AssertionRecord g = fromGpkg.get(i);
      AssertionRecord c = fromCsv.get(i);
      assertThat(c.id()).isEqualTo(g.id());
      assertThat(c.result()).isEqualTo(g.result());
      assertThat(c.executionStatus()).isEqualTo(g.executionStatus());
      assertThat(c.value()).isEqualTo(g.value());
      assertThat(c.details()).isEqualTo(g.details());
    }
    assertThat(body(csv).subject().representationId()).isEqualTo(CSV_REPRESENTATION);
  }

  @Test
  @DisplayName("AC-8: the 0.98 profile gives FIT, both requirements PASS")
  void fit() throws IOException {
    FitnessDecision decision = decide(report(gpkg), run.binding(gpkg), loose, List.of(method));

    assertThat(decision.evaluationStatus()).isEqualTo(EvaluationStatus.COMPLETED);
    assertThat(decision.result()).as(decision.toJson().toString()).isEqualTo(DecisionResult.FIT);
    for (String id : List.of("schema", "height-completeness")) {
      RequirementResult result = requirement(decision, id);
      assertThat(result.outcome()).isEqualTo(RequirementOutcome.PASS);
      assertThat(result.acceptedTrace()).hasSize(1);
      assertThat(result.reasons()).containsExactly("PREDICATE_SATISFIED");
      assertThat(result.acceptedTrace().getFirst().predicate().specName()).isEqualTo("PASS");
    }
  }

  @Test
  @DisplayName("AC-9: the same report with the 0.995 profile gives NOT_FIT")
  void notFit() throws IOException {
    FitnessDecision decision = decide(report(gpkg), run.binding(gpkg), strict, List.of(method));

    assertThat(decision.result())
        .as(decision.toJson().toString())
        .isEqualTo(DecisionResult.NOT_FIT);
    assertThat(requirement(decision, "schema").outcome()).isEqualTo(RequirementOutcome.PASS);
    RequirementResult completeness = requirement(decision, "height-completeness");
    assertThat(completeness.outcome()).isEqualTo(RequirementOutcome.FAIL);
    assertThat(completeness.reasons()).containsExactly("PREDICATE_VIOLATED");
    assertThat(completeness.acceptedTrace().getFirst().predicate().specName()).isEqualTo("FAIL");
  }

  @Test
  @DisplayName("AC-10: another snapshot digest excludes the report with SUBJECT_MISMATCH")
  void otherSnapshot() throws IOException {
    FitnessDecision decision =
        decide(
            report(gpkg),
            AppendixAEvaluation.otherSnapshot(run.binding(gpkg)),
            loose,
            List.of(method));

    assertThat(decision.result()).isNotEqualTo(DecisionResult.FIT);
    assertThat(exclusionReasons(decision)).contains("SUBJECT_MISMATCH");
  }

  @Test
  @DisplayName("AC-11: allowedMethods without the OFE's method gives METHOD_NOT_ALLOWED")
  void methodNotAllowed() throws IOException {
    ArtifactRef other =
        new ArtifactRef("https://methods.example/other/1", Digests.sha256(new byte[] {1}));

    FitnessDecision decision = decide(report(gpkg), run.binding(gpkg), loose, List.of(other));

    assertThat(decision.result()).isNotEqualTo(DecisionResult.FIT);
    assertThat(exclusionReasons(decision)).contains("METHOD_NOT_ALLOWED");
  }

  @Test
  @DisplayName("AC-12: one changed payload byte gives INVALID_SIGNATURE")
  void tampered() throws IOException {
    byte[] tampered = tamper(report(gpkg));
    assertThat(Digests.sha256(tampered)).isNotEqualTo(Digests.sha256(report(gpkg)));

    FitnessDecision decision = decide(tampered, run.binding(gpkg), loose, List.of(method));

    assertThat(decision.result()).isNotEqualTo(DecisionResult.FIT);
    assertThat(exclusionReasons(decision)).contains("INVALID_SIGNATURE");
  }
}
