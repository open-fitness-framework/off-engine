package org.openfitnessframework.off.engine.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.report.AssessFixture.COMPLETENESS;
import static org.openfitnessframework.off.engine.report.AssessFixture.COMPLETENESS_CHECK;
import static org.openfitnessframework.off.engine.report.AssessFixture.ISSUER;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA_CHECK;
import static org.openfitnessframework.off.engine.report.AssessFixture.completenessCheck;
import static org.openfitnessframework.off.engine.report.AssessFixture.completenessPlugin;
import static org.openfitnessframework.off.engine.report.AssessFixture.profileBytes;
import static org.openfitnessframework.off.engine.report.AssessFixture.profileRef;
import static org.openfitnessframework.off.engine.report.AssessFixture.schemaCheck;
import static org.openfitnessframework.off.engine.report.AssessFixture.utf8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Assessment;
import org.openfitnessframework.off.core.model.AssessmentMode;
import org.openfitnessframework.off.core.model.CoverageKind;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.FitnessReportCredential;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.model.ScopeKind;
import org.openfitnessframework.off.core.model.Tool;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.MisbehavingChecks;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** {@code OffEngine.assess}: orders, records, assessment, envelope, plug-in pass and signing. */
@SuppressWarnings("NullAway") // records of known kinds; members known to be present
class AssessTest {

  private static final String IDS =
      "\"assetId\":\"https://data.city.example/buildings\","
          + "\"representationId\":\"https://data.city.example/buildings/csv\","
          + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/1\"";

  @TempDir Path temp;

  private AssessFixture fixture;
  private Path data;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("fixture")));
    data = fixture.data();
  }

  // ------------------------------------------------------------------------------ helpers

  private static String ref(ArtifactRef ref) {
    return new String(Jcs.write(ref.toJson()).value(), java.nio.charset.StandardCharsets.UTF_8);
  }

  private String snapshot() {
    return "{" + IDS + ",\"location\":{\"path\":\"" + data + "\"}}";
  }

  private String profileOrder(String extra) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":"
        + snapshot()
        + ",\"profile\":"
        + ref(profileRef())
        + extra
        + "}";
  }

  private String statementsOrder(String statements) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":"
        + snapshot()
        + ",\"statements\":"
        + statements
        + "}";
  }

  private static String statement(String id, TestDefinitions.Definition d, String parameters) {
    return "{\"id\":\""
        + id
        + "\",\"definition\":"
        + ref(d.ref())
        + ",\"parameters\":"
        + parameters
        + "}";
  }

  private Order order(String json) {
    EngineValidation<Order> order = Order.read(utf8(json), temp);
    assertThat(order.violations()).isEmpty();
    return order.value();
  }

  private Path artifactDirectory() throws IOException {
    Path dir = Files.createDirectories(temp.resolve("artifacts"));
    Files.write(dir.resolve("profile.json"), profileBytes());
    Files.writeString(
        dir.resolve("artifacts.json"),
        "{\"artifacts\":[{\"id\":\""
            + AssessFixture.PROFILE_ID
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + profileRef().digest().value()
            + "\"},\"path\":\"profile.json\"}]}");
    return dir;
  }

  private static Map<ConfigKey, String> dirs(Path dir) {
    return Map.of(ConfigKey.ARTIFACT_DIRECTORIES, dir.toString());
  }

  private static FitnessReport body(IssuedReport report) {
    return report.credential().offReport();
  }

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream().map(EngineViolation::code).toList();
  }

  // ------------------------------------------------------------------------------ AC-21, AC-8

  @Test
  void appendixAProfileGivesAVerifiableReportWhoseRecordsMatchTheProfile() throws IOException {
    AssessmentSetup setup =
        fixture.setup(List.of(schemaCheck(), completenessCheck()), dirs(artifactDirectory()));
    OffEngine engine = OffEngine.create(setup);

    EngineValidation<AssessmentResult> result = engine.assess(order(profileOrder("")));

    assertThat(result.violations()).isEmpty();
    IssuedReport report = result.value().report();
    FitnessReportCredential verified = AssessFixture.verify(report, setup).credential();
    assertThat(verified).isEqualTo(report.credential());
    FitnessProfile profile = FitnessProfile.read(profileBytes()).value();
    List<AssertionRecord> records = body(report).assertions();
    assertThat(records).hasSize(profile.requirements().size());
    for (int i = 0; i < records.size(); i++) {
      Requirement requirement = profile.requirements().get(i);
      assertThat(records.get(i).id()).isEqualTo(requirement.id());
      assertThat(records.get(i).definition()).isEqualTo(requirement.statement().definition());
      assertThat(
              Jcs.parametersEqual(
                  records.get(i).parameters(), requirement.statement().parameters()))
          .isTrue();
    }
    assertThat(records.get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(records.get(1).executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(records.get(1).value().value()).isEqualTo("0.987");
    assertThat(report.ref().id()).isEqualTo(report.credential().id());
    assertThat(report.ref().digest()).isEqualTo(Digests.sha256(report.jws()));
  }

  @Test
  void conditionIsNeverRead() throws IOException {
    // a requirement whose condition expects a measurement value, with an unregistered definition:
    // the record is still a test record (the condition is not read to pick the kind)
    OffEngine engine = fixture.engine(List.of(), dirs(artifactDirectory()));
    IssuedReport report = engine.assess(order(profileOrder(""))).value().report();
    assertThat(body(report).assertions())
        .allSatisfy(r -> {
          assertThat(r.kind()).isEqualTo(RecordKind.TEST);
          assertThat(r.result().outcome()).isEqualTo(Outcome.UNTESTED);
          assertThat(r.limitations()).singleElement().asString().startsWith("NO_CHECK");
        });
  }

  // ------------------------------------------------------------------------------ AC-9, AC-10,
  // EC-1

  @Test
  void statementsGiveOneRecordPerStatementInOrder() {
    OffEngine engine = fixture.engine(schemaCheck(), completenessCheck());
    String statements =
        "["
            + statement("b", COMPLETENESS, "{\"attribute\":\"height\"}")
            + ","
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    assertThat(body(report).assertions()).extracting(AssertionRecord::id).containsExactly("b", "a");
    assertThat(body(report).assertions().get(0).parameters())
        .isEqualTo(TestDefinitions.json("{\"attribute\":\"height\"}"));
  }

  @Test
  void onlyUntestedRecordsStillGiveAReportWithOnlyTheOfeAsTool() {
    OffEngine engine = fixture.engine();
    String statements = "[" + statement("a", COMPLETENESS, "{\"attribute\":\"x\"}") + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    AssertionRecord record = body(report).assertions().get(0);
    assertThat(record.kind()).isEqualTo(RecordKind.TEST);
    assertThat(record.result().outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(body(report).assessment().tools())
        .containsExactly(new Tool(OffEngineInfo.TOOL_ID, OffEngineInfo.version()));
  }

  // ------------------------------------------------------------------------------ AC-12, AC-13,
  // AC-14

  @Test
  void assessmentNamesMethodModeRunOperatorTimesAndOnlyTheChecksUsed() {
    TestCheck unused =
        new TestCheck(
            "https://example.org/checks/unused",
            "9",
            c -> CheckResult.test(Outcome.PASSED),
            TestDefinitions.test("https://defs.example.org/unused"));
    OffEngine engine =
        fixture.engine(
            List.of(schemaCheck(), completenessCheck(), unused),
            Map.of(ConfigKey.OPERATOR, "https://operator.example.org"));
    String statements =
        "["
            + statement("b", COMPLETENESS, "{\"attribute\":\"height\"}")
            + ","
            + statement("c", COMPLETENESS, "{\"attribute\":\"name\"}")
            + ","
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    Assessment assessment = body(report).assessment();
    assertThat(assessment.method()).isEqualTo(MethodDocument.v1().ref());
    assertThat(assessment.mode()).isEqualTo(AssessmentMode.AUTOMATIC);
    assertThat(assessment.id()).matches(ISSUER + "/runs/[0-9a-f-]{36}");
    assertThat(assessment.operator()).isEqualTo("https://operator.example.org");
    Instant second = Instant.parse("2026-12-05T10:00:00Z");
    assertThat(assessment.startedAt()).isEqualTo(second);
    assertThat(assessment.endedAt()).isEqualTo(second);
    assertThat(assessment.tools())
        .containsExactly(
            new Tool(OffEngineInfo.TOOL_ID, OffEngineInfo.version()),
            new Tool(COMPLETENESS_CHECK, "2.1.0"),
            new Tool(SCHEMA_CHECK, "1.0.0"));
    assertThat(assessment.configuration()).isNull();
  }

  @Test
  void checkConfigurationIsPinnedAndEachCheckGetsItsOwnEntry() throws IOException {
    AtomicReference<JsonObject> seen = new AtomicReference<>();
    TestCheck schema =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              seen.set(c.configuration());
              return CheckResult.test(Outcome.PASSED);
            },
            SCHEMA);
    byte[] file =
        utf8(
            "{\"id\":\"https://ofe.example.org/configurations/1\",\"checks\":{\""
                + SCHEMA_CHECK
                + "\":{\"strict\":true},\""
                + COMPLETENESS_CHECK
                + "\":{\"nulls\":\"absent\"}}}");
    Path config = Files.write(temp.resolve("checks.json"), file);
    OffEngine engine =
        fixture.engine(
            List.of(schema, completenessCheck()),
            Map.of(ConfigKey.CHECK_CONFIGURATION, config.toString()));
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    assertThat(body(report).assessment().configuration())
        .isEqualTo(
            new ArtifactRef("https://ofe.example.org/configurations/1", Digests.sha256(file)));
    assertThat(seen.get()).isEqualTo(TestDefinitions.json("{\"strict\":true}"));
  }

  @Test
  void envelopeFollowsTheIssuerConfiguration() {
    AssessmentSetup setup =
        fixture.setup(
            List.of(schemaCheck()),
            Map.of(
                ConfigKey.VALID_FOR,
                "P30D",
                ConfigKey.REPORT_ID_BASE,
                "https://reports.example.org/r/"));
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    IssuedReport report =
        OffEngine.create(setup).assess(order(statementsOrder(statements))).value().report();
    FitnessReportCredential credential = report.credential();
    Instant second = Instant.parse("2026-12-05T10:00:00Z");
    assertThat(credential.issuer()).isEqualTo(ISSUER);
    assertThat(credential.id()).matches("https://reports\\.example\\.org/r/[0-9a-f-]{36}");
    assertThat(credential.validFrom()).isEqualTo(second);
    assertThat(credential.validUntil()).isEqualTo(Instant.parse("2027-01-04T10:00:00Z"));
    assertThat(body(report).issuedAt()).isEqualTo(second);
    assertThat(body(report).scope().kind()).isEqualTo(ScopeKind.WHOLE);
    assertThat(body(report).coverage().kind()).isEqualTo(CoverageKind.COMPLETE);
    assertThat(body(report).evidence()).isEmpty();
    assertThat(credential.credentialSubjectId())
        .isEqualTo(body(report).subject().snapshotId())
        .isEqualTo("https://data.city.example/buildings/snapshots/1");
    assertThat(body(report).corrects()).isNull();
    AssessFixture.verify(report, setup);
  }

  @Test
  void sameOrderTwiceGivesDifferentIdsAndEqualRecords() {
    OffEngine engine = fixture.engine(schemaCheck(), completenessCheck());
    String statements =
        "["
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + ","
            + statement("b", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + "]";
    Order order = order(statementsOrder(statements));
    IssuedReport first = engine.assess(order).value().report();
    IssuedReport second = engine.assess(order).value().report();
    assertThat(first.credential().id()).isNotEqualTo(second.credential().id());
    assertThat(body(first).assessment().id()).isNotEqualTo(body(second).assessment().id());
    assertThat(body(first).assertions()).isEqualTo(body(second).assertions());
    // EC-2: equal statements give two records with different ids
    assertThat(body(first).assertions()).extracting(AssertionRecord::id).containsExactly("a", "b");
  }

  // ------------------------------------------------------------------------------ AC-15

  @Test
  void correctsIsCheckedAndWritten() {
    OffEngine engine = fixture.engine(schemaCheck());
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    String base = statementsOrder(statements);
    String valid = ISSUER + "/reports/0193-earlier";
    IssuedReport report =
        engine
            .assess(
                order(base.substring(0, base.length() - 1) + ",\"corrects\":\"" + valid + "\"}"))
            .value()
            .report();
    assertThat(body(report).corrects()).isEqualTo(valid);

    for (String bad :
        List.of(
            "http://ofe.example.org/reports/1",
            "https://other.example.org/reports/1",
            ISSUER + "/reports/",
            ISSUER + "/reports/1#x",
            "not a uri")) {
      EngineValidation<AssessmentResult> result =
          engine.assess(
              order(base.substring(0, base.length() - 1) + ",\"corrects\":\"" + bad + "\"}"));
      assertThat(codes(result)).as(bad).containsExactly("INVALID_CORRECTS");
      assertThat(result.violations().get(0).location()).isEqualTo("/corrects");
      assertThat(result.violations().get(0).input()).isEqualTo(EngineViolation.ORDER);
    }
  }

  @Test
  void correctsMustDifferFromTheNewReportId() {
    // the fixture's first id is the report id: ...-8000000000000001
    OffEngine engine = fixture.engine(schemaCheck());
    String sameId = ISSUER + "/reports/01938a00-0000-7000-8000-000000000001";
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    String base = statementsOrder(statements);
    EngineValidation<AssessmentResult> result =
        engine.assess(
            order(base.substring(0, base.length() - 1) + ",\"corrects\":\"" + sameId + "\"}"));
    assertThat(codes(result)).containsExactly("INVALID_CORRECTS");
    assertThat(result.violations().get(0).message()).contains("differ");
  }

  // ------------------------------------------------------------------------------ AC-3, AC-4, EC-3

  @Test
  void dataIsBoundFromTheIdsWithoutABinding() {
    OffEngine engine = fixture.engine(schemaCheck());
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    BindResult bound =
        OffEngine.create()
            .bind(
                data,
                "https://data.city.example/buildings",
                "https://data.city.example/buildings/csv",
                "https://data.city.example/buildings/snapshots/1")
            .value();
    assertThat(body(report).subject()).isEqualTo(bound.binding());
  }

  @Test
  void checksReadTheSnapshotFilesOfTheManifest() throws IOException {
    AtomicReference<List<String>> files = new AtomicReference<>();
    TestCheck schema =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              files.set(c.files());
              return CheckResult.test(Outcome.PASSED);
            },
            SCHEMA);
    BindResult bound = bindData();
    Files.write(temp.resolve("manifest.json"), bound.manifest());
    Path binding = Files.write(temp.resolve("binding.json"), Jcs.write(bound.binding()).value());
    String order =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{\"binding\":"
            + Files.readString(binding)
            + ",\"location\":{\"path\":\"data\"},\"manifest\":{\"path\":\"manifest.json\"}},"
            + "\"statements\":["
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + "]}";
    Files.move(data, temp.resolve("data"));
    data = temp.resolve("data");
    IssuedReport report = fixture.engine(schema).assess(order(order)).value().report();
    assertThat(body(report).subject()).isEqualTo(bound.binding());
    assertThat(files.get()).containsExactly("buildings.csv", "sub/readme.txt");
  }

  private BindResult bindData() {
    return OffEngine.create()
        .bind(
            data,
            "https://data.city.example/buildings",
            "https://data.city.example/buildings/csv",
            "https://data.city.example/buildings/snapshots/1")
        .value();
  }

  private String bindingOrder(BindResult bound, @Nullable String manifestPath) {
    return "{\"format\":\""
        + OrderFormat.ID
        + "\",\"snapshot\":{\"binding\":"
        + new String(Jcs.write(bound.binding()).value(), java.nio.charset.StandardCharsets.UTF_8)
        + ",\"location\":{\"path\":\""
        + data
        + "\"}"
        + (manifestPath == null ? "" : ",\"manifest\":{\"path\":\"" + manifestPath + "\"}")
        + "},\"statements\":["
        + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
        + "]}";
  }

  @Test
  void bindingMismatchWithManifestListsEveryDifferenceAndRunsNoCheck() throws IOException {
    List<String> ran = new ArrayList<>();
    TestCheck schema =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              ran.add("ran");
              return CheckResult.test(Outcome.PASSED);
            },
            SCHEMA);
    BindResult bound = bindData();
    Path manifest = Files.write(temp.resolve("manifest.json"), bound.manifest());
    Files.writeString(data.resolve("buildings.csv"), "changed");
    Files.writeString(data.resolve("new.txt"), "added");
    Files.delete(data.resolve("sub/readme.txt"));
    EngineValidation<AssessmentResult> result =
        fixture.engine(schema).assess(order(bindingOrder(bound, manifest.toString())));
    assertThat(codes(result)).containsOnly("BINDING_MISMATCH").hasSize(3);
    assertThat(result.violations())
        .extracting(EngineViolation::location)
        .containsExactly("buildings.csv", "new.txt", "sub/readme.txt");
    assertThat(result.violations()).extracting(EngineViolation::input).containsOnly("snapshot");
    assertThat(ran).isEmpty();
    // rejected before any check; the job directory is deleted (PROJ-12 AC-5)
    assertThat(fixture.dir().resolve("work")).isEmptyDirectory();
  }

  @Test
  void bindingMismatchWithoutManifestIsOneViolation() throws IOException {
    BindResult bound = bindData();
    Files.writeString(data.resolve("buildings.csv"), "changed");
    EngineValidation<AssessmentResult> result =
        fixture.engine(schemaCheck()).assess(order(bindingOrder(bound, null)));
    assertThat(codes(result)).containsExactly("BINDING_MISMATCH");
    assertThat(result.violations().get(0).location()).isEmpty();
  }

  @Test
  void contentBindingIsVerifiedAndAMatchingOneIsTheSubject() throws IOException {
    Path file = data.resolve("buildings.csv");
    data = file;
    BindResult bound = bindData();
    assertThat(bound.binding().digestKind()).isEqualTo(DigestKind.CONTENT);
    IssuedReport report =
        fixture.engine(schemaCheck()).assess(order(bindingOrder(bound, null))).value().report();
    assertThat(body(report).subject()).isEqualTo(bound.binding());
    Files.writeString(file, "changed");
    assertThat(codes(fixture.engine(schemaCheck()).assess(order(bindingOrder(bound, null)))))
        .containsExactly("BINDING_MISMATCH");
  }

  @Test
  void bindingProblemsRejectTheOrder() throws IOException {
    BindResult bound = bindData();
    assertThat(
            codes(
                fixture
                    .engine(schemaCheck())
                    .assess(order(bindingOrder(bound, temp.resolve("nope.json").toString())))))
        .containsExactly("NOT_FOUND");
    Path dir = Files.createDirectories(temp.resolve("manifest-dir"));
    assertThat(
            codes(fixture.engine(schemaCheck()).assess(order(bindingOrder(bound, dir.toString())))))
        .containsExactly("UNREADABLE");
    Path other = Files.writeString(temp.resolve("other.json"), "{}");
    assertThat(
            codes(
                fixture.engine(schemaCheck()).assess(order(bindingOrder(bound, other.toString())))))
        .containsExactly("MANIFEST_NOT_BOUND");
    data = temp.resolve("missing");
    assertThat(
            codes(
                fixture
                    .engine(schemaCheck())
                    .assess(order(statementsOrder("[" + statement("a", SCHEMA, "{}") + "]")))))
        .containsExactly("NOT_FOUND");
  }

  // ------------------------------------------------------------------------------ AC-6, AC-7, EC-7

  @Test
  void profileResolvesFromIndexAndContentAddressedDirectoriesOnly() throws IOException {
    Path addressed = Files.createDirectories(temp.resolve("cas/sha-256"));
    Files.write(addressed.resolve(profileRef().digest().value()), profileBytes());
    OffEngine engine =
        fixture.engine(List.of(schemaCheck(), completenessCheck()), dirs(temp.resolve("cas")));
    assertThat(engine.assess(order(profileOrder(""))).isValid()).isTrue();

    OffEngine none = fixture.engine(List.of(schemaCheck()), Map.of());
    EngineValidation<AssessmentResult> missing = none.assess(order(profileOrder("")));
    assertThat(codes(missing)).containsExactly("ARTIFACT_NOT_FOUND");
    assertThat(missing.violations().get(0).location()).isEqualTo("/profile");

    Path empty = Files.createDirectories(temp.resolve("empty/sha-256"));
    OffEngine emptyDir = fixture.engine(List.of(schemaCheck()), dirs(empty.getParent()));
    assertThat(codes(emptyDir.assess(order(profileOrder("")))))
        .containsExactly("ARTIFACT_NOT_FOUND");
  }

  @Test
  void profileFileIsAskedFirstAndMustMatchTheDigest() throws IOException {
    OffEngine engine = fixture.engine(schemaCheck(), completenessCheck());
    assertThat(engine.assess(order(profileOrder("")), profileBytes()).isValid()).isTrue();

    byte[] other = utf8(new String(profileBytes(), java.nio.charset.StandardCharsets.UTF_8) + " ");
    EngineValidation<AssessmentResult> mismatch = engine.assess(order(profileOrder("")), other);
    assertThat(codes(mismatch)).containsExactly("DIGEST_MISMATCH");
    assertThat(mismatch.violations().get(0).location()).isEqualTo("/profile/digest");
  }

  @Test
  void contentAddressedMismatchIsReported() throws IOException {
    Path addressed = Files.createDirectories(temp.resolve("cas/sha-256"));
    Files.writeString(addressed.resolve(profileRef().digest().value()), "{}");
    OffEngine engine = fixture.engine(List.of(schemaCheck()), dirs(temp.resolve("cas")));
    assertThat(codes(engine.assess(order(profileOrder(""))))).containsExactly("DIGEST_MISMATCH");
  }

  @Test
  void profileIdMustEqualTheReference() {
    OffEngine engine = fixture.engine(schemaCheck());
    String order =
        profileOrder("")
            .replace(
                "\"id\":\"" + AssessFixture.PROFILE_ID + "\"",
                "\"id\":\"https://profiles.example.org/other\"");
    EngineValidation<AssessmentResult> result = engine.assess(order(order), profileBytes());
    assertThat(codes(result)).containsExactly("PROFILE_ID_MISMATCH");
  }

  @Test
  void nonStrictProfilesAndRequiredExtensionsAreRejected() {
    OffEngine engine = fixture.engine(schemaCheck());
    String text = new String(profileBytes(), java.nio.charset.StandardCharsets.UTF_8);
    for (String variant :
        List.of(
            text.replace("\"version\": \"1.0.0\",", "\"version\": \"1.0.0\", \"extra\": 1,"),
            text.replace(
                "\"version\": \"1.0.0\",",
                "\"version\": \"1.0.0\", \"requiredExtensions\": [\"https://ext.example/e1\"],"),
            "{\"id\": 1,")) {
      byte[] bytes = utf8(variant);
      ArtifactRef ref = new ArtifactRef(AssessFixture.PROFILE_ID, Digests.sha256(bytes));
      String order = profileOrder("").replace(ref(profileRef()), ref(ref));
      EngineValidation<AssessmentResult> result = engine.assess(order(order), bytes);
      assertThat(result.isValid()).isFalse();
      assertThat(result.violations()).extracting(EngineViolation::input).containsOnly("profile");
    }
    String extension =
        text.replace(
            "\"version\": \"1.0.0\",",
            "\"version\": \"1.0.0\", \"requiredExtensions\": [\"https://ext.example/e1\"],");
    byte[] bytes = utf8(extension);
    String order =
        profileOrder("")
            .replace(
                ref(profileRef()),
                ref(new ArtifactRef(AssessFixture.PROFILE_ID, Digests.sha256(bytes))));
    assertThat(codes(engine.assess(order(order), bytes))).contains("UNSUPPORTED_EXTENSION");
  }

  // ------------------------------------------------------------------------------ statement checks

  @Test
  void parameterViolationsPointIntoTheOrderAndNoCheckRuns() {
    List<String> ran = new ArrayList<>();
    TestCheck schema =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              ran.add("ran");
              return CheckResult.test(Outcome.PASSED);
            },
            SCHEMA);
    OffEngine engine = fixture.engine(schema, completenessCheck());
    String statements =
        "["
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + ","
            + statement("b", COMPLETENESS, "{\"attribute\":\"\"}")
            + ","
            + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}")
            + "]";
    EngineValidation<AssessmentResult> result = engine.assess(order(statementsOrder(statements)));
    assertThat(result.violations())
        .extracting(v -> v.code() + " " + v.input() + " " + v.location())
        .contains("DUPLICATE_LOCAL_ID order /statements/2/id")
        .anyMatch(s -> s.startsWith("SCHEMA_VIOLATION order /statements/1/parameters"));
    assertThat(ran).isEmpty();
  }

  @Test
  void profileParameterViolationsPointIntoTheProfile() {
    // the definition demands a non-empty attribute; this copy of the profile gives an empty one
    OffEngine engine = fixture.engine(schemaCheck(), completenessCheck());
    String text = new String(profileBytes(), java.nio.charset.StandardCharsets.UTF_8);
    byte[] bytes = utf8(text.replace("\"attribute\": \"height\"", "\"attribute\": \"\""));
    String order =
        profileOrder("")
            .replace(
                ref(profileRef()),
                ref(new ArtifactRef(AssessFixture.PROFILE_ID, Digests.sha256(bytes))));
    EngineValidation<AssessmentResult> result = engine.assess(order(order), bytes);
    assertThat(result.violations())
        .extracting(v -> v.code() + " " + v.input() + " " + v.location())
        .anyMatch(
            s -> s.startsWith("SCHEMA_VIOLATION profile /requirements/1/statement/parameters"));
  }

  // ------------------------------------------------------------------------------ AC-22, AC-23

  @Test
  void pluginRejectingItsOwnResultReplacesOnlyThatRecord() throws IOException {
    TestCheck lying = completenessCheck("990", completenessPlugin());
    AssessmentSetup setup = fixture.setup(List.of(schemaCheck(), lying), dirs(artifactDirectory()));
    IssuedReport report = OffEngine.create(setup).assess(order(profileOrder(""))).value().report();
    AssessFixture.verify(report, setup);
    List<AssertionRecord> records = body(report).assertions();
    assertThat(records.get(0).result().outcome()).isEqualTo(Outcome.PASSED);
    AssertionRecord replaced = records.get(1);
    assertThat(replaced.id()).isEqualTo("height-completeness");
    assertThat(replaced.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertThat(replaced.value()).isNull();
    assertThat(replaced.details()).isNull();
    assertThat(replaced.limitations())
        .containsExactly(
            "CHECK_OUTPUT_INVALID: the check returned an invalid result (INVALID_VALUE)");
    assertThat(body(report).assessment().tools()).extracting(Tool::id).contains(COMPLETENESS_CHECK);
  }

  @Test
  void pluginAcceptingTheResultKeepsIt() throws IOException {
    TestCheck honest = completenessCheck("987", completenessPlugin());
    IssuedReport report =
        fixture
            .engine(List.of(schemaCheck(), honest), dirs(artifactDirectory()))
            .assess(order(profileOrder("")))
            .value()
            .report();
    assertThat(body(report).assertions().get(1).value().value()).isEqualTo("0.987");
  }

  @Test
  void throwingPluginOfATestRecordGivesCantTell() {
    org.openfitnessframework.off.core.definition.DefinitionPlugin throwing =
        new org.openfitnessframework.off.core.definition.DefinitionPlugin() {
          @Override
          public ArtifactRef definition() {
            return SCHEMA.ref();
          }

          @Override
          public List<org.openfitnessframework.off.core.Violation> checkRecord(
              AssertionRecord record,
              org.openfitnessframework.off.core.model.AssertionDefinition definition,
              org.openfitnessframework.off.core.definition.ReportContext context) {
            throw new IllegalStateException("broken plug-in");
          }
        };
    TestCheck schema =
        new TestCheck(
            SCHEMA_CHECK, "1.0.0", c -> CheckResult.test(Outcome.PASSED), throwing, SCHEMA);
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    IssuedReport report =
        fixture.engine(schema).assess(order(statementsOrder(statements))).value().report();
    AssertionRecord record = body(report).assertions().get(0);
    assertThat(record.result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(record.result().reason()).isEqualTo(ResultReason.EXECUTION_ERROR);
    assertThat(record.limitations().get(0)).contains("PLUGIN_FAILURE");
  }

  // ------------------------------------------------------------------------------ failures,
  // evidence

  @Test
  void failingAndHangingChecksStillGiveAReport() {
    TestDefinitions.Definition t = TestDefinitions.test("https://defs.example.org/crash");
    OffEngine engine = fixture.engine(MisbehavingChecks.crashing(t));
    String statements = "[" + statement("a", t, "{\"layer\":\"x\"}") + "]";
    IssuedReport report = engine.assess(order(statementsOrder(statements))).value().report();
    AssertionRecord record = body(report).assertions().get(0);
    assertThat(record.result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(record.limitations().get(0)).startsWith("CHECK_FAILED");
  }

  @Test
  void evidenceOffDropsEvidenceReferencesAndFiles() {
    TestCheck withEvidence =
        new TestCheck(
            SCHEMA_CHECK,
            "1.0.0",
            c -> {
              Files.writeString(c.outputDirectory().resolve("log.txt"), "log");
              return CheckResult.test(Outcome.PASSED)
                  .withEvidence(
                      List.of(
                          new EvidenceFile(
                              "log.txt",
                              "text/plain",
                              org.openfitnessframework.off.core.model.EvidenceRole.LOG)));
            },
            SCHEMA);
    String statements =
        "[" + statement("a", SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}") + "]";
    IssuedReport report =
        fixture.engine(withEvidence).assess(order(statementsOrder(statements))).value().report();
    assertThat(body(report).assertions().get(0).evidence()).isEmpty();
    assertThat(body(report).evidence()).isEmpty();
    try (Stream<Path> left = Files.list(fixture.dir().resolve("work"))) {
      assertThat(left).isEmpty();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  // ------------------------------------------------------------------------------ API

  @Test
  void engineWithoutSetupCannotAssess() {
    String statements = "[" + statement("a", SCHEMA, "{}") + "]";
    Order order = order(statementsOrder(statements));
    assertThatThrownBy(() -> OffEngine.create().assess(order))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void profileRefPinsTheFile() {
    assertThat(OffEngine.create().profileRef(profileBytes()).value()).isEqualTo(profileRef());
    EngineValidation<ArtifactRef> invalid = OffEngine.create().profileRef(utf8("{}"));
    assertThat(invalid.violations()).extracting(EngineViolation::input).containsOnly("profile");
  }

  @Test
  void artifactsAreExposed() {
    assertThat(OffEngine.create().orderFormat()).isSameAs(OrderFormat.v1());
    assertThat(OffEngine.create().method()).isSameAs(MethodDocument.v1());
  }
}
