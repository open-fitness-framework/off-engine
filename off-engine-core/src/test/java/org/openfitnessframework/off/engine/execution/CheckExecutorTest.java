package org.openfitnessframework.off.engine.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.execution.internal.GenericChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.MisbehavingChecks;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

@SuppressWarnings("NullAway") // records of known kinds; misbehaving checks pass nulls on purpose
class CheckExecutorTest {

  private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final JsonObject PARAMS = TestDefinitions.json("{\"layer\":\"roads\"}");

  private static final Definition T1 = TestDefinitions.test("https://example.org/def/t1");
  private static final Definition T2 = TestDefinitions.test("https://example.org/def/t2");
  private static final Definition M1 = TestDefinitions.measurement("https://example.org/def/m1");
  private static final Definition M2 = TestDefinitions.measurement("https://example.org/def/m2");

  private static final String FAILED_LINE =
      "CHECK_FAILED: the check failed without returning a result";
  private static final String TIMEOUT_LINE =
      "CHECK_TIMEOUT: the check did not finish before its deadline";

  @TempDir Path temp;

  private Path work() throws IOException {
    return Files.createTempDirectory(temp, "work");
  }

  private static CheckRegistry registry(Check... checks) {
    return CheckRegistry.load(List.of(checks), null).value();
  }

  private static CheckExecutor executor(CheckRegistry registry, int parallelism, Duration timeout) {
    return new CheckExecutor(registry, new ExecutionSettings(parallelism, timeout), CLOCK);
  }

  private static CheckExecutor executor(Check... checks) {
    return executor(registry(checks), 2, Duration.ofSeconds(30));
  }

  private static CheckStatement statement(String id, Definition d) {
    return new CheckStatement(id, d.definition().kind(), d.ref(), PARAMS, null);
  }

  private List<StatementResult> run(CheckExecutor executor, CheckStatement... statements)
      throws IOException {
    Validation<List<StatementResult>> result =
        executor.execute(CheckSnapshot.file(temp.resolve("data.csv")), List.of(statements), work());
    assertThat(result.isValid()).as("%s", result).isTrue();
    return result.value();
  }

  private static TypedValue integer(String value) {
    return new TypedValue(ValueType.INTEGER, value, TestDefinitions.UNIT);
  }

  private static JsonObject countDetails() {
    return TestDefinitions.json("{\"count\":42}");
  }

  /** AC-15 to AC-20: a replaced record is never earl:failed and carries only the fixed line. */
  private static void assertReplaced(StatementResult result, String limitation) {
    AssertionRecord record = result.record();
    assertThat(result.evidence()).isEmpty();
    assertThat(record.evidence()).isEmpty();
    assertThat(record.details()).isNull();
    assertThat(record.value()).isNull();
    assertThat(record.limitations()).containsExactly(limitation);
    if (record.kind() == RecordKind.TEST) {
      assertThat(record.result()).isNotNull();
      assertThat(record.result().outcome()).isNotEqualTo(Outcome.FAILED);
    }
  }

  private static void assertExecutionError(StatementResult result, String limitation) {
    assertReplaced(result, limitation);
    AssertionRecord record = result.record();
    if (record.kind() == RecordKind.TEST) {
      assertThat(record.result().outcome()).isEqualTo(Outcome.CANT_TELL);
      assertThat(record.result().reason()).isEqualTo(ResultReason.EXECUTION_ERROR);
    } else {
      assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    }
  }

  private static void assertOutputInvalid(StatementResult result, String... codes) {
    assertExecutionError(
        result,
        "CHECK_OUTPUT_INVALID: the check returned an invalid result ("
            + String.join(", ", codes)
            + ")");
  }

  // ------------------------------------------------------------------ valid results (AC-10, 12)

  @Test
  void validResultsBecomeRecordsInStatementOrder() throws IOException {
    TestCheck tests =
        new TestCheck(
            "urn:test:tests",
            "1",
            c -> {
              Files.writeString(c.outputDirectory().resolve("found.txt"), "roads found");
              Files.createDirectories(c.outputDirectory().resolve("sub"));
              Files.writeString(c.outputDirectory().resolve("sub/unreferenced.txt"), "x");
              return CheckResult.test(Outcome.PASSED)
                  .withDetails(TestDefinitions.json("{\"layers\":1}"))
                  .withEvidence(
                      List.of(new EvidenceFile("found.txt", "text/plain", EvidenceRole.LOG)))
                  .withLimitations(List.of("only the first layer was read"));
            },
            T1);
    TestCheck measurements =
        new TestCheck(
            "urn:test:measurements",
            "1",
            c -> {
              Files.createDirectories(c.outputDirectory().resolve("out"));
              Files.writeString(c.outputDirectory().resolve("out/count.csv"), "count\n42\n");
              return CheckResult.completed(integer("42"))
                  .withDetails(countDetails())
                  .withEvidence(
                      List.of(new EvidenceFile("out/count.csv", "text/csv", EvidenceRole.RESULT)));
            },
            M1);
    Path work = work();
    Validation<List<StatementResult>> validation =
        executor(tests, measurements)
            .execute(
                CheckSnapshot.file(temp.resolve("data.csv")),
                List.of(statement("m", M1), statement("t", T1)),
                work);
    List<StatementResult> results = validation.value();
    assertThat(results).hasSize(2);

    AssertionRecord m = results.get(0).record();
    assertThat(m.id()).isEqualTo("m");
    assertThat(m.kind()).isEqualTo(RecordKind.MEASUREMENT);
    assertThat(m.definition()).isEqualTo(M1.ref());
    assertThat(m.parameters()).isEqualTo(PARAMS);
    assertThat(m.assertedBy()).isNull();
    assertThat(m.executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(m.value()).isEqualTo(integer("42"));
    assertThat(m.details()).isEqualTo(countDetails());
    assertThat(m.evidence()).containsExactly("m-e1");
    AcceptedEvidence evidence = results.get(0).evidence().get(0);
    assertThat(evidence.id()).isEqualTo("m-e1");
    assertThat(evidence.path()).isEqualTo("out/count.csv");
    assertThat(evidence.mediaType()).isEqualTo("text/csv");
    assertThat(evidence.role()).isEqualTo(EvidenceRole.RESULT);
    assertThat(Files.readString(evidence.file())).isEqualTo("count\n42\n");

    AssertionRecord t = results.get(1).record();
    assertThat(t.id()).isEqualTo("t");
    assertThat(t.result().outcome()).isEqualTo(Outcome.PASSED);
    assertThat(t.limitations()).containsExactly("only the first layer was read");
    assertThat(t.evidence()).containsExactly("t-e1");
    // EC-8: unreferenced files are discarded
    Path tOut = results.get(1).evidence().get(0).file().getParent();
    try (Stream<Path> files = Files.walk(tOut)) {
      assertThat(files.filter(Files::isRegularFile).map(p -> p.getFileName().toString()))
          .containsExactly("found.txt");
    }
    // AC-12: both records pass off-core's generic record checks
    CheckRegistry registry = registry(tests, measurements);
    for (StatementResult result : results) {
      assertThat(GenericChecks.check(registry.genericDefinitions(), result.record())).isEmpty();
    }
  }

  @Test
  void checkGetsAReadOnlyCompleteContext() throws IOException {
    AtomicReference<CheckContext> seen = new AtomicReference<>();
    AtomicReference<List<Path>> outputContent = new AtomicReference<>();
    TestCheck check =
        new TestCheck(
            "urn:test:ctx",
            "1",
            c -> {
              seen.set(c);
              try (Stream<Path> files = Files.list(c.outputDirectory())) {
                outputContent.set(files.toList());
              }
              return CheckResult.test(Outcome.INAPPLICABLE);
            },
            T1);
    JsonObject configuration = TestDefinitions.json("{\"strict\":true}");
    Path snapshot = Files.createDirectories(temp.resolve("snapshot"));
    CheckExecutor executor = executor(registry(check), 1, Duration.ofMinutes(3));
    Validation<List<StatementResult>> result =
        executor.execute(
            new CheckSnapshot(snapshot, List.of("a.csv", "dir/b.csv")),
            List.of(new CheckStatement("r", RecordKind.TEST, T1.ref(), PARAMS, configuration)),
            work());
    assertThat(result.value().get(0).record().result().outcome()).isEqualTo(Outcome.INAPPLICABLE);
    CheckContext context = seen.get();
    assertThat(context.snapshot()).isEqualTo(snapshot);
    assertThat(context.files()).containsExactly("a.csv", "dir/b.csv");
    assertThatThrownBy(() -> context.files().add("x"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(context.parameters()).isEqualTo(PARAMS);
    assertThat(context.definitionRef()).isEqualTo(T1.ref());
    assertThat(context.definition()).isEqualTo(T1.definition());
    assertThat(context.checkConfiguration()).contains(configuration);
    assertThat(context.deadline()).isEqualTo(NOW.plus(Duration.ofMinutes(3)));
    assertThat(outputContent.get()).isEmpty();
  }

  @Test
  void eachStatementGetsItsOwnEmptyOutputDirectory() throws IOException {
    List<Path> directories = Collections.synchronizedList(new ArrayList<>());
    List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
    TestCheck check =
        new TestCheck(
            "urn:test:dirs",
            "1",
            c -> {
              try (Stream<Path> files = Files.list(c.outputDirectory())) {
                sizes.add((int) files.count());
              }
              directories.add(c.outputDirectory());
              Files.writeString(c.outputDirectory().resolve("same-name.txt"), "x");
              return CheckResult.test(Outcome.PASSED);
            },
            T1);
    run(executor(check), statement("a", T1), statement("b", T1), statement("c", T1));
    assertThat(sizes).containsExactly(0, 0, 0);
    assertThat(directories).doesNotHaveDuplicates().hasSize(3);
    for (Path a : directories) {
      for (Path b : directories) {
        if (!a.equals(b)) {
          assertThat(a.startsWith(b)).isFalse();
        }
      }
    }
  }

  @Test
  void keepsAValidFailedResultAndCheckLimitations() throws IOException {
    // EC-3: a valid earl:failed is kept as returned
    TestCheck check =
        new TestCheck(
            "urn:test:f",
            "1",
            c ->
                CheckResult.test(Outcome.FAILED)
                    .withLimitations(List.of("the check hit a problem it reports itself")),
            T1);
    AssertionRecord record = run(executor(check), statement("r", T1)).get(0).record();
    assertThat(record.result().outcome()).isEqualTo(Outcome.FAILED);
    assertThat(record.limitations()).containsExactly("the check hit a problem it reports itself");
  }

  @Test
  void keepsAValidInconclusiveMeasurement() throws IOException {
    TestCheck check =
        new TestCheck(
            "urn:test:i", "1", c -> CheckResult.measurement(ExecutionStatus.INCONCLUSIVE), M1);
    AssertionRecord record = run(executor(check), statement("r", M1)).get(0).record();
    assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.INCONCLUSIVE);
    assertThat(record.value()).isNull();
  }

  // ------------------------------------------------------------------ input violations (AC-11)

  @Test
  void invalidParametersRejectTheCallAndRunNoCheck() throws IOException {
    AtomicInteger runs = new AtomicInteger();
    TestCheck check =
        new TestCheck(
            "urn:test:counting",
            "1",
            c -> {
              runs.incrementAndGet();
              return CheckResult.test(Outcome.PASSED);
            },
            T1);
    Path work = work();
    Validation<List<StatementResult>> result =
        executor(check)
            .execute(
                CheckSnapshot.file(temp.resolve("x")),
                List.of(
                    statement("ok", T1),
                    new CheckStatement(
                        "bad",
                        RecordKind.TEST,
                        T1.ref(),
                        TestDefinitions.json("{\"layer\":1,\"extra\":true}"),
                        null)),
                work);
    assertThat(result.isValid()).isFalse();
    assertThat(result.violations())
        .allMatch(v -> v.code() == ViolationCode.SCHEMA_VIOLATION)
        .allMatch(v -> v.pointer().startsWith("/1/parameters"));
    assertThat(runs).hasValue(0);
    try (Stream<Path> files = Files.list(work)) {
      assertThat(files).isEmpty();
    }
  }

  @Test
  void duplicateOrInvalidRecordIdsRejectTheCall() throws IOException {
    AtomicInteger runs = new AtomicInteger();
    TestCheck check =
        new TestCheck(
            "urn:test:counting",
            "1",
            c -> {
              runs.incrementAndGet();
              return CheckResult.test(Outcome.PASSED);
            },
            T1);
    Validation<List<StatementResult>> result =
        executor(check)
            .execute(
                CheckSnapshot.file(temp.resolve("x")),
                List.of(statement("r1", T1), statement("r1", M1), statement("9-not-local", T2)),
                work());
    assertThat(result.violations())
        .extracting(Violation::code, Violation::pointer)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(ViolationCode.DUPLICATE_LOCAL_ID, "/1/id"),
            org.assertj.core.groups.Tuple.tuple(ViolationCode.INVALID_LOCAL_ID, "/2/id"));
    assertThat(runs).hasValue(0);
  }

  @Test
  void emptyStatementListRunsNothing() throws IOException {
    Path work = work();
    Validation<List<StatementResult>> result =
        executor().execute(CheckSnapshot.file(temp.resolve("x")), List.of(), work);
    assertThat(result.value()).isEmpty();
    try (Stream<Path> files = Files.list(work)) {
      assertThat(files).isEmpty();
    }
  }

  // ------------------------------------------------------------------ failures (AC-15 to AC-21)

  @Test
  void throwingCheckBecomesCheckFailed() throws IOException {
    List<StatementResult> results =
        run(executor(MisbehavingChecks.crashing(T1, M1)), statement("t", T1), statement("m", M1));
    assertExecutionError(results.get(0), FAILED_LINE);
    assertExecutionError(results.get(1), FAILED_LINE);
    assertThat(results.get(0).record().toJson().toString()).doesNotContain("secret");
  }

  @Test
  void checkWithoutResultBecomesCheckFailed() throws IOException {
    assertExecutionError(
        run(executor(MisbehavingChecks.silent(M1)), statement("m", M1)).get(0), FAILED_LINE);
  }

  @Test
  void errorsOfTheJvmBecomeCheckFailedAndOthersContinue() throws IOException {
    // EC-2: StackOverflowError and OutOfMemoryError
    TestCheck oom =
        new TestCheck(
            "urn:test:oom",
            "1",
            c -> {
              throw new OutOfMemoryError("simulated");
            },
            T2);
    TestCheck good = new TestCheck("urn:test:good", "1", c -> CheckResult.test(Outcome.PASSED), T1);
    List<StatementResult> results =
        run(
            executor(MisbehavingChecks.stackOverflow(M1), oom, good),
            statement("so", M1),
            statement("oom", T2),
            statement("ok", T1));
    assertExecutionError(results.get(0), FAILED_LINE);
    assertExecutionError(results.get(1), FAILED_LINE);
    assertThat(results.get(2).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void hangingCheckTimesOutAndTheJobContinues() throws IOException {
    // AC-16, EC-1: limit 1, the hanging check ignores interrupts; the next statement still runs
    CountDownLatch release = new CountDownLatch(1);
    TestCheck good = new TestCheck("urn:test:good", "1", c -> CheckResult.test(Outcome.PASSED), T1);
    CheckExecutor executor =
        executor(registry(MisbehavingChecks.hanging(T2, release), good), 1, Duration.ofMillis(300));
    try {
      long start = System.nanoTime();
      List<StatementResult> results = run(executor, statement("hang", T2), statement("ok", T1));
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
      assertExecutionError(results.get(0), TIMEOUT_LINE);
      assertThat(results.get(1).record().result().outcome()).isEqualTo(Outcome.PASSED);
      // the late result is ignored: the returned record stays the timeout record
      release.countDown();
      assertExecutionError(results.get(0), TIMEOUT_LINE);
    } finally {
      release.countDown();
    }
  }

  @Test
  void invalidOutputIsReplacedAndNothingOfItIsKept() throws IOException {
    Path work = work();
    List<StatementResult> results =
        executor(MisbehavingChecks.invalidOutput(M1))
            .execute(CheckSnapshot.file(temp.resolve("x")), List.of(statement("m", M1)), work)
            .value();
    assertOutputInvalid(results.get(0), "MISSING_REQUIRED_DETAIL", "OUT_OF_RANGE");
    try (Stream<Path> files = Files.walk(work)) {
      assertThat(files.filter(Files::isRegularFile)).isEmpty();
    }
  }

  @Test
  void wrongKindIsReplaced() throws IOException {
    TestCheck measurementForTest =
        new TestCheck("urn:test:mt", "1", c -> CheckResult.completed(integer("1")), T1);
    List<StatementResult> results =
        run(
            executor(MisbehavingChecks.wrongKind(M1), measurementForTest),
            statement("m", M1),
            statement("t", T1));
    assertOutputInvalid(results.get(0), "KIND_MISMATCH");
    assertThat(results.get(0).record().executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertOutputInvalid(results.get(1), "KIND_MISMATCH");
  }

  @Test
  void invalidResultFormsAreReplaced() throws IOException {
    Definition m3 = TestDefinitions.measurement("https://example.org/def/m3");
    TestCheck reasonWithPassed =
        new TestCheck(
            "urn:test:rp",
            "1",
            c ->
                new CheckResult.Test(
                    Outcome.PASSED, ResultReason.INCONCLUSIVE, null, List.of(), List.of()),
            T1);
    TestCheck valueWithoutCompleted =
        new TestCheck(
            "urn:test:vc",
            "1",
            c ->
                new CheckResult.Measurement(
                    ExecutionStatus.ERROR, integer("1"), null, List.of(), List.of()),
            M1);
    TestCheck wrongUnit =
        new TestCheck(
            "urn:test:wu",
            "1",
            c ->
                CheckResult.completed(
                        new TypedValue(ValueType.INTEGER, "1", "http://example.org/unit/other"))
                    .withDetails(countDetails()),
            M2);
    TestCheck wrongType =
        new TestCheck(
            "urn:test:wt",
            "1",
            c ->
                CheckResult.completed(new TypedValue(ValueType.STRING, "one", null))
                    .withDetails(countDetails()),
            m3);
    List<StatementResult> results =
        run(
            executor(reasonWithPassed, valueWithoutCompleted, wrongUnit, wrongType),
            statement("a", T1),
            statement("b", M1),
            statement("c", M2),
            statement("d", m3));
    assertOutputInvalid(results.get(0), "INVALID_VALUE");
    assertOutputInvalid(results.get(1), "RECORD_FORM_MISMATCH");
    assertOutputInvalid(results.get(2), "UNIT_MISMATCH");
    assertOutputInvalid(results.get(3), "VALUE_TYPE_MISMATCH");
  }

  @Test
  void evidenceOutsideTheOutputDirectoryIsReplaced() throws IOException {
    Path outside = Files.writeString(temp.resolve("outside.txt"), "secret");
    List<StatementResult> results =
        run(executor(MisbehavingChecks.evidenceOutside(T1, outside)), statement("t", T1));
    assertOutputInvalid(results.get(0), "INVALID_PATH");
    assertThat(Files.exists(outside)).isTrue();
  }

  @Test
  void invalidEvidenceFilesAreReplaced() throws IOException {
    Path outside = Files.writeString(temp.resolve("target.txt"), "secret");
    record Case(String name, String code, Behaviour behaviour) {}
    List<Case> cases =
        List.of(
            new Case(
                "missing",
                "NOT_FOUND",
                c -> evidence(new EvidenceFile("nothing.txt", "text/plain", EvidenceRole.LOG))),
            new Case(
                "absolute",
                "INVALID_PATH",
                c ->
                    evidence(new EvidenceFile(outside.toString(), "text/plain", EvidenceRole.LOG))),
            new Case(
                "dotdot",
                "INVALID_PATH",
                c -> {
                  Files.writeString(c.outputDirectory().resolve("a.txt"), "x");
                  return evidence(new EvidenceFile("sub/../a.txt", "text/plain", EvidenceRole.LOG));
                }),
            new Case(
                "symlink",
                "INVALID_PATH",
                c -> {
                  Files.createSymbolicLink(c.outputDirectory().resolve("link.txt"), outside);
                  return evidence(new EvidenceFile("link.txt", "text/plain", EvidenceRole.LOG));
                }),
            new Case(
                "directory",
                "INVALID_PATH",
                c -> {
                  Files.createDirectories(c.outputDirectory().resolve("dir"));
                  return evidence(new EvidenceFile("dir", "text/plain", EvidenceRole.LOG));
                }),
            new Case(
                "media",
                "INVALID_MEDIA_TYPE",
                c -> {
                  Files.writeString(c.outputDirectory().resolve("a.txt"), "x");
                  return evidence(new EvidenceFile("a.txt", "not a media type", EvidenceRole.LOG));
                }),
            new Case(
                "nomedia",
                "INVALID_MEDIA_TYPE",
                c -> {
                  Files.writeString(c.outputDirectory().resolve("a.txt"), "x");
                  return evidence(new EvidenceFile("a.txt", null, EvidenceRole.LOG));
                }),
            new Case(
                "role",
                "INVALID_ENUM_VALUE",
                c -> {
                  Files.writeString(c.outputDirectory().resolve("a.txt"), "x");
                  return evidence(new EvidenceFile("a.txt", "text/plain", null));
                }),
            new Case(
                "twice",
                "DUPLICATE_ENTRY",
                c -> {
                  Files.writeString(c.outputDirectory().resolve("a.txt"), "x");
                  return evidence(
                      new EvidenceFile("a.txt", "text/plain", EvidenceRole.LOG),
                      new EvidenceFile("./a.txt".substring(2), "text/plain", EvidenceRole.LOG));
                }));
    for (Case c : cases) {
      TestCheck check = new TestCheck("urn:test:ev-" + c.name(), "1", c.behaviour()::run, T1);
      List<StatementResult> results = run(executor(check), statement("t", T1));
      assertOutputInvalid(results.get(0), c.code());
    }
    assertThat(Files.readString(outside)).isEqualTo("secret");
  }

  /** The behaviour of a test check. */
  @FunctionalInterface
  interface Behaviour {
    CheckResult run(CheckContext context) throws Exception;
  }

  @SuppressWarnings("NullAway")
  private static CheckResult evidence(EvidenceFile... files) {
    List<EvidenceFile> list = new ArrayList<>();
    Collections.addAll(list, files);
    return new CheckResult.Test(Outcome.PASSED, null, null, list, List.of());
  }

  @Test
  void statementsWithoutCheckAreNotExecutedButNeverDropped() throws IOException {
    TestCheck good = new TestCheck("urn:test:good", "1", c -> CheckResult.test(Outcome.PASSED), T1);
    ArtifactRef otherDigest = new ArtifactRef(T1.ref().id(), Digests.sha256(new byte[] {7}));
    List<StatementResult> results =
        run(
            executor(good),
            statement("t", T2),
            statement("m", M1),
            new CheckStatement("o", RecordKind.TEST, otherDigest, PARAMS, null),
            statement("ok", T1));
    String line = "NO_CHECK: no check is registered for this definition";
    assertReplaced(results.get(0), line);
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.UNTESTED);
    assertReplaced(results.get(1), line);
    assertThat(results.get(1).record().executionStatus()).isEqualTo(ExecutionStatus.NOT_EXECUTED);
    assertThat(results.get(2).record().result().outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(results.get(2).record().definition()).isEqualTo(otherDigest);
    assertThat(results.get(3).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void oneFailingStatementNeverStopsTheOthers() throws IOException {
    TestCheck good = new TestCheck("urn:test:good", "1", c -> CheckResult.test(Outcome.PASSED), T1);
    TestCheck goodM =
        new TestCheck(
            "urn:test:goodm",
            "1",
            c -> CheckResult.completed(integer("5")).withDetails(countDetails()),
            M1);
    List<StatementResult> results =
        run(
            executor(MisbehavingChecks.crashing(T2), good, goodM),
            statement("a", T1),
            statement("b", T2),
            statement("c", M1),
            statement("d", T2),
            statement("e", T1));
    assertThat(results).extracting(r -> r.record().id()).containsExactly("a", "b", "c", "d", "e");
    assertThat(results.get(0).record().result().outcome()).isEqualTo(Outcome.PASSED);
    assertExecutionError(results.get(1), FAILED_LINE);
    assertThat(results.get(2).record().value()).isEqualTo(integer("5"));
    assertExecutionError(results.get(3), FAILED_LINE);
    assertThat(results.get(4).record().result().outcome()).isEqualTo(Outcome.PASSED);
  }

  // ------------------------------------------------------------------ parallelism (AC-13)

  @Test
  void parallelRunsRespectTheLimitAndGiveTheSameRecords() throws IOException {
    AtomicInteger running = new AtomicInteger();
    AtomicInteger maximum = new AtomicInteger();
    TestCheck slow =
        new TestCheck(
            "urn:test:slow",
            "1",
            c -> {
              int now = running.incrementAndGet();
              maximum.accumulateAndGet(now, Math::max);
              try {
                Thread.sleep(60);
              } finally {
                running.decrementAndGet();
              }
              return CheckResult.completed(
                      integer(c.parameters().get("layer").isPresent() ? "7" : "0"))
                  .withDetails(countDetails());
            },
            M1);
    TestCheck crashing = MisbehavingChecks.crashing(T2);
    List<CheckStatement> statements = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      statements.add(statement("s" + i, i % 3 == 0 ? T2 : M1));
    }
    statements.add(statement("none", T1));
    CheckRegistry registry = registry(slow, crashing);
    List<AssertionRecord> parallel =
        executor(registry, 3, Duration.ofSeconds(30))
            .execute(CheckSnapshot.file(temp.resolve("x")), statements, work())
            .value()
            .stream()
            .map(StatementResult::record)
            .toList();
    assertThat(maximum.get()).isBetween(1, 3);
    maximum.set(0);
    List<AssertionRecord> sequential =
        executor(registry, 1, Duration.ofSeconds(30))
            .execute(CheckSnapshot.file(temp.resolve("x")), statements, work())
            .value()
            .stream()
            .map(StatementResult::record)
            .toList();
    assertThat(maximum.get()).isEqualTo(1);
    assertThat(parallel).isEqualTo(sequential);
  }

  @Test
  void anOutputDirectoryThatCannotBeCreatedIsAnEngineError() throws IOException {
    TestCheck good = new TestCheck("urn:test:good", "1", c -> CheckResult.test(Outcome.PASSED), T1);
    Path notADirectory = Files.writeString(temp.resolve("plain-file"), "x");
    assertThatThrownBy(() ->
            executor(good)
                .execute(
                    CheckSnapshot.file(temp.resolve("x")),
                    List.of(statement("t", T1)),
                    notADirectory))
        .isInstanceOf(UncheckedIOException.class);
  }

  // ------------------------------------------------------------------ settings

  @Test
  void settingsHaveDefaultsAndAreValidated() {
    ExecutionSettings defaults = ExecutionSettings.defaults();
    assertThat(defaults.parallelism()).isGreaterThanOrEqualTo(1);
    assertThat(defaults.timeout()).isEqualTo(Duration.ofMinutes(10));
    assertThatThrownBy(() -> new ExecutionSettings(0, Duration.ofSeconds(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExecutionSettings(1, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ExecutionSettings(1, Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void settingsAreReadFromTheConfiguration() {
    EffectiveConfig empty = new EffectiveConfig(null, Map.of());
    assertThat(ExecutionSettings.from(empty).value()).isEqualTo(ExecutionSettings.defaults());
    EffectiveConfig set =
        new EffectiveConfig(
            null,
            Map.of(
                ConfigKey.CHECK_PARALLELISM,
                new Setting(ConfigKey.CHECK_PARALLELISM, "4", "option --check-parallelism"),
                ConfigKey.CHECK_TIMEOUT,
                new Setting(ConfigKey.CHECK_TIMEOUT, "PT30S", "environment OFE_CHECK_TIMEOUT")));
    assertThat(ExecutionSettings.from(set).value())
        .isEqualTo(new ExecutionSettings(4, Duration.ofSeconds(30)));
    EffectiveConfig invalid =
        new EffectiveConfig(
            null,
            Map.of(
                ConfigKey.CHECK_PARALLELISM,
                new Setting(ConfigKey.CHECK_PARALLELISM, "many", "option --check-parallelism"),
                ConfigKey.CHECK_TIMEOUT,
                new Setting(ConfigKey.CHECK_TIMEOUT, "-PT1S", "environment OFE_CHECK_TIMEOUT")));
    assertThat(ExecutionSettings.from(invalid).problems())
        .extracting(p -> p.code().name() + " " + p.source())
        .containsExactlyInAnyOrder(
            "INVALID_CONFIG option --check-parallelism",
            "INVALID_CONFIG environment OFE_CHECK_TIMEOUT");
    EffectiveConfig badSyntax =
        new EffectiveConfig(
            null,
            Map.of(
                ConfigKey.CHECK_PARALLELISM,
                new Setting(ConfigKey.CHECK_PARALLELISM, "0", "file x"),
                ConfigKey.CHECK_TIMEOUT,
                new Setting(ConfigKey.CHECK_TIMEOUT, "ten minutes", "file x")));
    assertThat(ExecutionSettings.from(badSyntax).problems()).hasSize(2);
  }
}
