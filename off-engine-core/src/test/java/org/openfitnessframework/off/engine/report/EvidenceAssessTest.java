package org.openfitnessframework.off.engine.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.report.AssessFixture.COMPLETENESS;
import static org.openfitnessframework.off.engine.report.AssessFixture.COMPLETENESS_CHECK;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA;
import static org.openfitnessframework.off.engine.report.AssessFixture.SCHEMA_CHECK;
import static org.openfitnessframework.off.engine.report.AssessFixture.completenessCheck;
import static org.openfitnessframework.off.engine.report.AssessFixture.completenessPlugin;
import static org.openfitnessframework.off.engine.report.AssessFixture.utf8;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.evidence.StoredEvidence;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** PROJ-8: evidence items, the evidence store and the size limits through {@code assess}. */
@SuppressWarnings("NullAway") // records of known kinds; members known to be present
class EvidenceAssessTest {

  private static final String BASE = "https://evidence.example.org/ofe/";

  private static final String IDS =
      "\"assetId\":\"https://data.city.example/buildings\","
          + "\"representationId\":\"https://data.city.example/buildings/csv\","
          + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/1\"";

  @TempDir Path temp;

  private AssessFixture fixture;
  private Path data;
  private Path evidenceDir;

  @BeforeEach
  void setUp() throws IOException {
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("fixture")));
    data = fixture.data();
    evidenceDir = temp.resolve("evidence");
  }

  // ------------------------------------------------------------------------------ helpers

  /** What a statement's check writes: file name, content, media type, role, description. */
  private record Out(
      String name, String content, String mediaType, EvidenceRole role, @Nullable String text) {}

  private static Out out(String name, String content, String mediaType, EvidenceRole role) {
    return new Out(name, content, mediaType, role, null);
  }

  /** A schema check whose output depends on the statement index (its output directory name). */
  private static TestCheck evidenceCheck(Map<Integer, List<Out>> outputs) {
    return new TestCheck(
        SCHEMA_CHECK,
        "1.0.0",
        c -> CheckResult.test(Outcome.PASSED).withEvidence(write(c, outputs)),
        SCHEMA);
  }

  private static List<EvidenceFile> write(CheckContext c, Map<Integer, List<Out>> outputs)
      throws IOException {
    int index = Integer.parseInt(c.outputDirectory().getFileName().toString().substring(10));
    List<EvidenceFile> files = new ArrayList<>();
    for (Out o : outputs.getOrDefault(index, List.of())) {
      Files.writeString(c.outputDirectory().resolve(o.name()), o.content());
      files.add(new EvidenceFile(o.name(), o.mediaType(), o.role(), o.text()));
    }
    return files;
  }

  private static String ref(ArtifactRef ref) {
    return new String(Jcs.write(ref.toJson()).value(), StandardCharsets.UTF_8);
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

  private static String schemaStatement(String id) {
    return statement(id, SCHEMA, "{\"schema\":" + ref(SCHEMA.ref()) + "}");
  }

  private Order order(String... statements) {
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{"
            + IDS
            + ",\"location\":{\"path\":\""
            + data
            + "\"}},\"statements\":["
            + String.join(",", statements)
            + "]}";
    EngineValidation<Order> order = Order.read(utf8(json), temp);
    assertThat(order.violations()).isEmpty();
    return order.value();
  }

  private static Map<ConfigKey, String> on(Object... extra) {
    Map<ConfigKey, String> map = new EnumMap<>(ConfigKey.class);
    map.put(ConfigKey.EVIDENCE_BASE_URL, BASE);
    map.put(ConfigKey.CHECK_PARALLELISM, "1");
    for (int i = 0; i < extra.length; i += 2) {
      map.put((ConfigKey) extra[i], (String) extra[i + 1]);
    }
    return map;
  }

  private AssessmentSetup setup(List<Check> checks, Map<ConfigKey, String> extra) {
    Checked<AssessmentSetup> setup = fixture.trySetup(checks, extra, evidenceDir);
    assertThat(setup.problems()).isEmpty();
    return setup.value();
  }

  private AssessmentResult assess(AssessmentSetup setup, String... statements) {
    EngineValidation<AssessmentResult> result = OffEngine.create(setup).assess(order(statements));
    assertThat(result.violations()).isEmpty();
    return result.value();
  }

  private static FitnessReport body(IssuedReport report) {
    return report.credential().offReport();
  }

  private static String hex(String content) {
    return Digests.sha256(content.getBytes(StandardCharsets.UTF_8)).value();
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  // ------------------------------------------------------------------------------ AC-1 … AC-3,
  // AC-8

  @Test
  void evidenceFilesBecomeContentAddressedItemsSharedAcrossRecords() throws IOException {
    Out log = new Out("log.txt", "same", "text/plain", EvidenceRole.LOG, "validator log");
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(
                        0,
                        List.of(log, out("result.csv", "a,b\n", "text/csv", EvidenceRole.RESULT)),
                        1,
                        List.of(
                            log,
                            out("same.md", "same", "text/markdown", EvidenceRole.LOG),
                            out("empty.txt", "", "text/plain", EvidenceRole.OTHER))))),
            on());
    AssessmentResult result = assess(setup, schemaStatement("a"), schemaStatement("b"));
    FitnessReport body = body(result.report());

    // AC-1, AC-2, EC-1, EC-2: one item per distinct bytes + media type + role + description
    List<EvidenceItem> items = body.evidence();
    assertThat(items).extracting(EvidenceItem::id).containsExactly("e1", "e2", "e3", "e4");
    EvidenceItem first = items.get(0);
    assertThat(first.resource().id()).isEqualTo(BASE + hex("same"));
    assertThat(first.href()).isEqualTo(BASE + hex("same"));
    assertThat(first.resource().digest().value()).isEqualTo(hex("same"));
    assertThat(first.mediaType()).isEqualTo("text/plain");
    assertThat(first.role()).isEqualTo(EvidenceRole.LOG);
    assertThat(first.description()).isEqualTo("validator log");
    assertThat(items.get(1).mediaType()).isEqualTo("text/csv");
    assertThat(items.get(1).description()).isNull();
    assertThat(items.get(2).href()).isEqualTo(BASE + hex("same"));
    assertThat(items.get(2).mediaType()).isEqualTo("text/markdown");
    assertThat(items.get(3).resource().digest().value()).isEqualTo(hex(""));

    // AC-3: each record lists exactly its own items
    assertThat(body.assertions().get(0).evidence()).containsExactly("e1", "e2");
    assertThat(body.assertions().get(1).evidence()).containsExactly("e1", "e3", "e4");
    AssessFixture.verify(result.report(), setup); // off-core validation of the signed report

    // AC-8, AC-17: one stored file per distinct digest, with sidecar
    assertThat(result.evidence())
        .extracting(e -> e.digest().value())
        .containsExactly(hex("same"), hex("a,b\n"), hex(""));
    StoredEvidence same = result.evidence().get(0);
    assertThat(same.mediaType()).isEqualTo("text/plain");
    assertThat(same.size()).isEqualTo(4);
    assertThat(same.path()).isEqualTo(evidenceDir.toAbsolutePath().resolve(hex("same")));
    assertThat(Files.readString(same.path())).isEqualTo("same");
    assertThat(Files.readString(evidenceDir.resolve(hex("same") + ".json")))
        .isEqualTo("{\"mediaType\":\"text/plain\",\"size\":4}");
    assertThat(Files.readAllBytes(evidenceDir.resolve(hex("")))).isEmpty();
    try (Stream<Path> files = Files.list(evidenceDir)) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder(
              hex("same"),
              hex("same") + ".json",
              hex("a,b\n"),
              hex("a,b\n") + ".json",
              hex(""),
              hex("") + ".json");
    }
    // the sidecar never appears in the report
    assertThat(new String(result.report().jws(), StandardCharsets.UTF_8)).doesNotContain(".json");
    // the work directory is gone
    try (Stream<Path> left = Files.list(fixture.dir().resolve("work"))) {
      assertThat(left).isEmpty();
    }
  }

  @Test
  void sameOrderTwiceReusesTheStoredFiles() throws IOException {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(0, List.of(out("log.txt", "log", "text/plain", EvidenceRole.LOG))))),
            on());
    AssessmentResult first = assess(setup, schemaStatement("a"));
    var modified = Files.getLastModifiedTime(evidenceDir.resolve(hex("log")));
    AssessmentResult second = assess(setup, schemaStatement("a"));
    assertThat(second.evidence()).isEqualTo(first.evidence());
    assertThat(body(second.report()).evidence()).isEqualTo(body(first.report()).evidence());
    assertThat(second.report().credential().id()).isNotEqualTo(first.report().credential().id());
    assertThat(Files.getLastModifiedTime(evidenceDir.resolve(hex("log")))).isEqualTo(modified);
  }

  @Test
  void sidecarOfTheFirstUseIsKept() throws IOException {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(
                        0, List.of(out("a.txt", "x", "text/plain", EvidenceRole.LOG)),
                        1, List.of(out("b.md", "x", "text/markdown", EvidenceRole.RESULT))))),
            on());
    AssessmentResult result = assess(setup, schemaStatement("a"), schemaStatement("b"));
    assertThat(body(result.report()).evidence()).hasSize(2);
    assertThat(result.evidence()).hasSize(1);
    assertThat(Files.readString(evidenceDir.resolve(hex("x") + ".json")))
        .isEqualTo("{\"mediaType\":\"text/plain\",\"size\":1}");
  }

  @Test
  void aRecordListingTheSameItemTwiceReferencesItOnce() {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(
                        0,
                        List.of(
                            out("a.txt", "x", "text/plain", EvidenceRole.LOG),
                            out("b.txt", "x", "text/plain", EvidenceRole.LOG))))),
            on());
    AssessmentResult result = assess(setup, schemaStatement("a"));
    assertThat(body(result.report()).assertions().get(0).evidence()).containsExactly("e1");
    assertThat(body(result.report()).evidence()).hasSize(1);
  }

  // ------------------------------------------------------------------------------ AC-4, AC-5, AC-7

  @Test
  void invalidEvidenceBaseUrlsFailAtStartup() {
    for (String bad :
        List.of(
            "http://evidence.example.org/",
            "https://user@evidence.example.org/",
            "https://evidence.example.org/?a=b",
            "https://evidence.example.org/#x",
            "https://evidence.example.org/e",
            "not a url")) {
      Checked<AssessmentSetup> setup =
          fixture.trySetup(
              List.of(AssessFixture.schemaCheck()),
              Map.of(ConfigKey.EVIDENCE_BASE_URL, bad),
              evidenceDir);
      assertThat(codes(setup)).as(bad).containsExactly(OfeCode.INVALID_EVIDENCE_BASE_URL);
    }
  }

  @Test
  void evidenceOnWithoutEvidenceDirectoryFailsBeforeAnythingRuns() {
    Checked<AssessmentSetup> setup =
        fixture.trySetup(List.of(AssessFixture.schemaCheck()), on(), null);
    assertThat(codes(setup)).containsExactly(OfeCode.EVIDENCE_DIR_REQUIRED);
  }

  @Test
  void evidenceOffDiscardsFilesAndWritesNothing() {
    Map<ConfigKey, String> off = new EnumMap<>(ConfigKey.class);
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(0, List.of(out("log.txt", "log", "text/plain", EvidenceRole.LOG))))),
            off);
    assertThat(setup.evidence().isOn()).isFalse();
    assertThat(setup.evidenceStore()).isNull(); // EC-6: the directory is ignored
    AssessmentResult result = assess(setup, schemaStatement("a"));
    assertThat(body(result.report()).evidence()).isEmpty();
    assertThat(body(result.report()).assertions().get(0).evidence()).isEmpty();
    assertThat(result.evidence()).isEmpty();
    assertThat(evidenceDir).doesNotExist();
  }

  @Test
  void setupWithEvidenceOnRequiresAStore() {
    AssessmentSetup off = setup(List.of(AssessFixture.schemaCheck()), Map.of());
    assertThatThrownBy(() ->
            new AssessmentSetup(
                off.registry(),
                off.execution(),
                off.issuer(),
                off.signingKey(),
                null,
                off.artifactDirectories(),
                off.clock(),
                off.ids(),
                off.workDirectory(),
                new org.openfitnessframework.off.engine.evidence.EvidenceSettings(
                    BASE, org.openfitnessframework.off.engine.evidence.SizeLimits.defaults()),
                null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // ------------------------------------------------------------------------------ AC-10, AC-11

  @Test
  void corruptStoredFileStopsTheRunAndStaysAsItIs() throws IOException {
    Files.createDirectories(evidenceDir);
    Path corrupt = evidenceDir.resolve(hex("log"));
    Files.writeString(corrupt, "tampered");
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(0, List.of(out("log.txt", "log", "text/plain", EvidenceRole.LOG))))),
            on());
    assertThatThrownBy(() -> OffEngine.create(setup).assess(order(schemaStatement("a"))))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> {
              assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_CORRUPT);
              assertThat(e.getMessage()).startsWith("EVIDENCE_STORE_CORRUPT").contains(hex("log"));
            });
    assertThat(Files.readString(corrupt)).isEqualTo("tampered");
  }

  @Test
  void unwritableEvidenceDirectoryGivesNoReport() throws IOException {
    Files.writeString(evidenceDir, "a file, not a directory");
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(0, List.of(out("log.txt", "log", "text/plain", EvidenceRole.LOG))))),
            on());
    assertThatThrownBy(() -> OffEngine.create(setup).assess(order(schemaStatement("a"))))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> assertThat(e.code()).isEqualTo(OfeCode.EVIDENCE_STORE_FAILED));
  }

  // ------------------------------------------------------------------------------ AC-14 … AC-16

  @Test
  void oversizedDetailsMakeTheRecordInconclusive() {
    AssessmentSetup setup =
        setup(
            List.of(completenessCheck()),
            Map.of(ConfigKey.MAX_DETAILS_BYTES, "20", ConfigKey.CHECK_PARALLELISM, "1"));
    AssessmentResult result =
        assess(setup, statement("a", COMPLETENESS, "{\"attribute\":\"height\"}"));
    AssertionRecord record = body(result.report()).assertions().get(0);
    assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertThat(record.value()).isNull();
    assertThat(record.details()).isNull();
    assertThat(record.limitations())
        .containsExactly(
            "CHECK_OUTPUT_INVALID: the check returned an invalid result (DETAILS_TOO_LARGE)");
  }

  @Test
  void detailsAtTheLimitAreKept() {
    // {"eligibleRecords":"1000","presentRecords":"987"} has 49 JCS bytes
    AssessmentSetup setup =
        setup(List.of(completenessCheck()), Map.of(ConfigKey.MAX_DETAILS_BYTES, "49"));
    AssessmentResult result =
        assess(setup, statement("a", COMPLETENESS, "{\"attribute\":\"height\"}"));
    assertThat(body(result.report()).assertions().get(0).executionStatus())
        .isEqualTo(ExecutionStatus.COMPLETED);
  }

  @Test
  void oversizedEvidenceFileDropsOnlyThatRecordsFiles() throws IOException {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(
                        0,
                        List.of(
                            out("ok.txt", "ok", "text/plain", EvidenceRole.LOG),
                            out("big.txt", "0123456789", "text/plain", EvidenceRole.LOG)),
                        1,
                        List.of(out("small.txt", "abc", "text/plain", EvidenceRole.LOG))))),
            on(ConfigKey.MAX_EVIDENCE_FILE_BYTES, "5"));
    AssessmentResult result = assess(setup, schemaStatement("a"), schemaStatement("b"));
    FitnessReport body = body(result.report());
    AssertionRecord a = body.assertions().get(0);
    assertThat(a.result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(a.result().reason()).isEqualTo(ResultReason.EXECUTION_ERROR);
    assertThat(a.evidence()).isEmpty();
    assertThat(a.limitations())
        .containsExactly(
            "CHECK_OUTPUT_INVALID: the check returned an invalid result (EVIDENCE_TOO_LARGE)");
    assertThat(body.assertions().get(1).evidence()).containsExactly("e1");
    assertThat(body.evidence()).hasSize(1);
    assertThat(result.evidence()).extracting(e -> e.digest().value()).containsExactly(hex("abc"));
    assertThat(evidenceDir.resolve(hex("ok"))).doesNotExist();
  }

  @Test
  void perReportTotalCountsDistinctFilesInRecordOrder() {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(
                        0, List.of(out("a.txt", "aaaaaa", "text/plain", EvidenceRole.LOG)),
                        1, List.of(out("b.txt", "bbbbbb", "text/plain", EvidenceRole.LOG)),
                        2, List.of(out("c.txt", "aaaaaa", "text/plain", EvidenceRole.RESULT)),
                        3, List.of(out("d.txt", "dddd", "text/plain", EvidenceRole.LOG))))),
            on(ConfigKey.MAX_EVIDENCE_BYTES_PER_REPORT, "10"));
    AssessmentResult result =
        assess(
            setup,
            schemaStatement("a"),
            schemaStatement("b"),
            schemaStatement("c"),
            schemaStatement("d"));
    FitnessReport body = body(result.report());
    assertThat(body.assertions().get(0).evidence()).containsExactly("e1");
    assertThat(body.assertions().get(1).evidence()).isEmpty();
    assertThat(body.assertions().get(1).limitations().get(0)).contains("EVIDENCE_TOO_LARGE");
    assertThat(body.assertions().get(2).evidence()).containsExactly("e2"); // already counted
    assertThat(body.assertions().get(3).evidence()).containsExactly("e3"); // 6 + 4 = 10
    assertThat(result.evidence()).hasSize(2);
  }

  @Test
  void reportAboveTheLimitIsNeverSignedAndNothingIsStored() {
    AssessmentSetup setup =
        setup(
            List.of(
                evidenceCheck(
                    Map.of(0, List.of(out("log.txt", "log", "text/plain", EvidenceRole.LOG))))),
            on(ConfigKey.MAX_REPORT_BYTES, "500"));
    assertThatThrownBy(() -> OffEngine.create(setup).assess(order(schemaStatement("a"))))
        .isInstanceOfSatisfying(
            AssessmentFailedException.class,
            e -> {
              assertThat(e.code()).isEqualTo(OfeCode.REPORT_TOO_LARGE);
              assertThat(e.getMessage()).startsWith("REPORT_TOO_LARGE").contains("500");
            });
    assertThat(evidenceDir).doesNotExist();
  }

  @Test
  void reportSizeIsMeasuredExactly() throws IOException {
    AssessmentSetup big = setup(List.of(AssessFixture.schemaCheck()), Map.of());
    AssessmentResult issued = assess(big, schemaStatement("a"));
    int size = issued.report().jws().length;
    // the same order on a fresh fixture state gives the same size (ids are drawn the same way)
    AssessFixture again = new AssessFixture(Files.createDirectories(temp.resolve("f2")));
    AssessmentSetup exact =
        again.setup(
            List.of(AssessFixture.schemaCheck()),
            Map.of(ConfigKey.MAX_REPORT_BYTES, Integer.toString(size)));
    EngineValidation<AssessmentResult> atLimit =
        OffEngine.create(exact).assess(order(schemaStatement("a")));
    assertThat(atLimit.value().report().jws()).hasSize(size);
    AssessFixture third = new AssessFixture(Files.createDirectories(temp.resolve("f3")));
    AssessmentSetup below =
        third.setup(
            List.of(AssessFixture.schemaCheck()),
            Map.of(ConfigKey.MAX_REPORT_BYTES, Integer.toString(size - 1)));
    assertThatThrownBy(() -> OffEngine.create(below).assess(order(schemaStatement("a"))))
        .isInstanceOf(AssessmentFailedException.class);
  }

  // ------------------------------------------------------------------------------ plug-in pass

  @Test
  void itemsAreNumberedAgainWhenThePluginReplacesARecord() {
    TestCheck check =
        new TestCheck(
            COMPLETENESS_CHECK,
            "2.1.0",
            c -> {
              int index =
                  Integer.parseInt(c.outputDirectory().getFileName().toString().substring(10));
              Files.writeString(c.outputDirectory().resolve("log.txt"), "log " + index);
              return CheckResult.completed(
                      new TypedValue(
                          ValueType.DECIMAL, "0.987", "http://qudt.org/vocab/unit/UNITLESS"))
                  .withDetails(
                      TestDefinitions.json(
                          "{\"eligibleRecords\":\"1000\",\"presentRecords\":\""
                              + (index == 0 ? "900" : "987")
                              + "\"}"))
                  .withEvidence(
                      List.of(new EvidenceFile("log.txt", "text/plain", EvidenceRole.LOG)));
            },
            completenessPlugin(),
            COMPLETENESS);
    AssessmentSetup setup = setup(List.of(check), on());
    AssessmentResult result =
        assess(
            setup,
            statement("a", COMPLETENESS, "{\"attribute\":\"height\"}"),
            statement("b", COMPLETENESS, "{\"attribute\":\"height\"}"));
    FitnessReport body = body(result.report());
    assertThat(body.assertions().get(0).executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertThat(body.assertions().get(0).evidence()).isEmpty();
    assertThat(body.assertions().get(1).evidence()).containsExactly("e1");
    assertThat(body.evidence()).extracting(EvidenceItem::href).containsExactly(BASE + hex("log 1"));
    assertThat(result.evidence()).extracting(e -> e.digest().value()).containsExactly(hex("log 1"));
  }

  // ------------------------------------------------------------------------------ AC-6

  @Test
  void reportsWithoutCheckEvidenceHaveNoItems() {
    AssessmentSetup setup = setup(List.of(AssessFixture.schemaCheck()), on());
    AssessmentResult result = assess(setup, schemaStatement("a"));
    assertThat(body(result.report()).evidence()).isEmpty();
    assertThat(result.evidence()).isEmpty();
    assertThat(evidenceDir).doesNotExist();
  }
}
