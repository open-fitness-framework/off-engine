package org.openfitnessframework.off.engine.execution;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.model.TestResult;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.internal.EvidenceFiles;
import org.openfitnessframework.off.engine.execution.internal.GenericChecks;
import org.openfitnessframework.off.engine.execution.internal.Limitations;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.TimedOutcome;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * The execution API: turns statements into validated records, one per statement, in statement order
 * (OFF 0.3 §6.3).
 *
 * <p>Before any check runs, every statement is checked: its record id must be a local id and unique
 * in the call ({@code INVALID_LOCAL_ID}, {@code DUPLICATE_LOCAL_ID} at {@code /<i>/id}), its
 * parameters must be valid JSON for a record and, with a registered check, satisfy the definition's
 * {@code parameterSchema} ({@code SCHEMA_VIOLATION} at {@code /<i>/parameters…}). Any violation
 * rejects the whole call; pointers start with the statement index.
 *
 * <p>Then the statements run in parallel up to the configured limit. Each check gets a new, empty
 * output directory {@code <work directory>/statement-<i>} and a deadline of now plus the configured
 * timeout (from the injected clock). A valid result becomes the record as returned. Every failure
 * becomes an inconclusive record ({@code earl:cantTell} with reason {@code EXECUTION_ERROR} or
 * {@code executionStatus: error}) with a fixed limitation, and none of the check's output is kept:
 * {@code CHECK_FAILED} (thrown, also errors such as {@code OutOfMemoryError}, or no result), {@code
 * CHECK_TIMEOUT} (deadline exceeded; the thread is interrupted and abandoned, the late result
 * ignored), {@code CHECK_OUTPUT_INVALID} (wrong kind, invalid record, a generic record check
 * failed, or an invalid evidence file). A statement without a registered check becomes {@code
 * earl:untested} or {@code executionStatus: notExecuted} with {@code NO_CHECK}. {@code earl:failed}
 * is never produced in place of a result. The log records the cause (exception class, violation
 * codes), never record contents or messages.
 *
 * <p>An external check (PROJ-11) runs as a separate process through its launcher instead of a
 * thread; its deadline is the smaller of its declared {@code timeoutSeconds} and the configured
 * timeout. The launcher kills the process tree at the deadline ({@code CHECK_TIMEOUT}); another
 * exit code than 0 is {@code CHECK_FAILED}; an empty, non-JSON or invalid response is {@code
 * CHECK_OUTPUT_INVALID}; a valid response is validated like the result of a Java check. The private
 * directory of the process is {@code <work directory>/external-<i>}.
 *
 * <p>A result from the check runner carries sealed evidence (runner protocol v4, PROJ-20 AC-20): an
 * evidence file without a seal, or whose bytes no longer match the SHA-256 the runner took when the
 * statement reported, is {@code CHECK_OUTPUT_INVALID} with {@code DIGEST_MISMATCH}.
 *
 * <p>The records never depend on the parallelism. A check that ignores its deadline keeps running
 * on its abandoned daemon thread; it no longer counts against the limit.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3, §6.4</a>
 */
public final class CheckExecutor {

  private final CheckRegistry registry;
  private final CheckRunner runner;
  private final Duration timeout;

  /**
   * Creates the executor without artifact access: every artifact a check asks for is not available.
   *
   * @param registry the registered checks
   * @param settings parallelism and timeout
   * @param clock the clock for deadlines
   */
  public CheckExecutor(CheckRegistry registry, ExecutionSettings settings, Clock clock) {
    this(registry, settings, clock, ArtifactAccess.none());
  }

  /**
   * Creates the executor that runs checks in this process ({@link LocalChecks}).
   *
   * @param registry the registered checks
   * @param settings parallelism and timeout
   * @param clock the clock for deadlines
   * @param artifacts the read-only artifact access every check gets in its context (PROJ-6 AC-24),
   *     usually {@code ArtifactDirectories.artifactAccess()}
   */
  public CheckExecutor(
      CheckRegistry registry, ExecutionSettings settings, Clock clock, ArtifactAccess artifacts) {
    this(registry, settings, new LocalChecks(registry, settings, clock, artifacts));
  }

  /**
   * Creates the executor with the given check runner (PROJ-14), e.g. the check runner of the HTTP
   * service. Whatever the runner reports is judged exactly like the result of a local check.
   *
   * @param registry the registered checks (the same the runner has)
   * @param settings parallelism and timeout (the timeout only appears in log lines)
   * @param runner where the checks run
   */
  public CheckExecutor(CheckRegistry registry, ExecutionSettings settings, CheckRunner runner) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.timeout = Objects.requireNonNull(settings, "settings").timeout();
    this.runner = Objects.requireNonNull(runner, "runner");
  }

  /**
   * Executes the statements.
   *
   * @param snapshot the snapshot the checks read
   * @param statements the statements; an empty list gives an empty result without running anything
   * @param workDirectory an existing directory for the output directories of this call (deleted by
   *     the caller afterwards, together with evidence files it no longer needs)
   * @return one result per statement in statement order, or the violations of the statements (then
   *     no check ran)
   * @throws UncheckedIOException if an output directory cannot be created
   */
  public Validation<List<StatementResult>> execute(
      CheckSnapshot snapshot, List<CheckStatement> statements, Path workDirectory) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(workDirectory, "workDirectory");
    List<CheckStatement> copy = List.copyOf(statements);
    if (copy.isEmpty()) {
      return Validation.valid(List.of());
    }
    List<Violation> violations = validate(copy);
    if (!violations.isEmpty()) {
      return Validation.invalid(violations);
    }
    List<@Nullable StatementResult> results = new ArrayList<>();
    List<CheckTask> tasks = new ArrayList<>();
    for (int i = 0; i < copy.size(); i++) {
      CheckStatement statement = copy.get(i);
      results.add(null);
      if (registry.find(statement.definition()).isEmpty()) {
        OfeEvent.CHECK_MISSING
            .line()
            .with("statement", i)
            .with("definition", statement.definition().id())
            .log();
        results.set(i, replaced(statement, statement.kind(), OfeCode.NO_CHECK, List.of()));
        continue;
      }
      Path output = runner.outputDirectory(workDirectory, i, statement);
      try {
        Files.createDirectories(output);
      } catch (IOException e) {
        throw new UncheckedIOException("cannot create the output directory of statement " + i, e);
      }
      tasks.add(new CheckTask(i, statement, output));
    }
    if (!tasks.isEmpty()) {
      List<TimedOutcome> outcomes = runner.run(snapshot, tasks, workDirectory);
      if (outcomes.size() != tasks.size()) {
        throw new IllegalStateException("the check runner returned a wrong number of outcomes");
      }
      for (int t = 0; t < tasks.size(); t++) {
        CheckTask task = tasks.get(t);
        TimedOutcome timed = outcomes.get(t);
        Judged judged = judge(task, timed.outcome());
        results.set(task.index(), judged.result());
        finished(task, judged, timed.runTime());
      }
    }
    List<StatementResult> done = new ArrayList<>();
    for (StatementResult result : results) {
      done.add(Objects.requireNonNull(result));
    }
    return Validation.valid(done);
  }

  // ---------------------------------------------------------------------------------- validation

  /**
   * Checks the statements without running anything: the same validation {@link #execute} does
   * before any check runs.
   *
   * @param statements the statements
   * @return the violations (JSON Pointers {@code /<index>/…} into the statement list), empty if the
   *     statements can be executed
   */
  public List<Violation> validateStatements(List<CheckStatement> statements) {
    return validate(List.copyOf(statements));
  }

  private List<Violation> validate(List<CheckStatement> statements) {
    List<Violation> violations = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < statements.size(); i++) {
      CheckStatement statement = statements.get(i);
      String base = "/" + i;
      if (!ids.add(statement.recordId())) {
        violations.add(
            new Violation(
                ViolationCode.DUPLICATE_LOCAL_ID,
                base + "/id",
                "record id " + statement.recordId() + " is used by an earlier statement"));
      }
      RecordKind kind = kindOf(statement);
      AssertionRecord.Builder probe =
          AssertionRecord.builder()
              .id(statement.recordId())
              .kind(kind)
              .definition(statement.definition())
              .parameters(statement.parameters())
              .evidence(List.of())
              .limitations(List.of());
      Validation<AssertionRecord> built =
          (kind == RecordKind.TEST
                  ? probe.result(new TestResult(Outcome.UNTESTED, null))
                  : probe.executionStatus(ExecutionStatus.NOT_EXECUTED))
              .build();
      List<Violation> problems =
          built.isValid()
              ? (registry.find(statement.definition()).isPresent()
                  ? GenericChecks.check(registry.genericDefinitions(), built.value())
                  : List.of())
              : built.violations();
      for (Violation v : problems) {
        violations.add(new Violation(v.code(), base + v.pointer(), v.message()));
      }
    }
    return violations;
  }

  private RecordKind kindOf(CheckStatement statement) {
    return registry
        .definition(statement.definition())
        .map(AssertionDefinition::kind)
        .orElse(statement.kind());
  }

  // ---------------------------------------------------------------------------------- events

  /**
   * {@code check.finished} (PROJ-15): the statement's check, the record's result, whether it was
   * replaced and the check's run time when known.
   */
  private void finished(CheckTask task, Judged judged, @Nullable Duration runTime) {
    RegisteredCheck check = registry.find(task.statement().definition()).orElseThrow();
    AssertionRecord record = judged.result().record();
    String outcome =
        record.result() != null
            ? record.result().outcome().specName()
            : Objects.requireNonNull(record.executionStatus()).specName();
    OfeEvent.CHECK_FINISHED
        .line()
        .with("statement", task.index())
        .with("check", check.id())
        .with("result", outcome)
        .with("replaced", judged.replaced())
        .withNumber("durationMs", runTime == null ? null : runTime.toMillis())
        .log();
  }

  /** {@code replaced} of a record that is the check's own result. */
  public static final String NOT_REPLACED = "none";

  /**
   * A judged statement.
   *
   * @param result the statement's record
   * @param replaced the code of the replacement ({@code CHECK_FAILED}, …) or {@value #NOT_REPLACED}
   */
  private record Judged(StatementResult result, String replaced) {

    static Judged accepted(StatementResult result) {
      return new Judged(result, NOT_REPLACED);
    }

    static Judged replacedBy(OfeCode code, StatementResult result) {
      return new Judged(result, code.name());
    }
  }

  // ---------------------------------------------------------------------------------- judging

  /** Turns a raw outcome into the statement's record (PROJ-6 failure mapping, AC-8 of PROJ-14). */
  private Judged judge(CheckTask task, LaunchOutcome outcome) {
    int index = task.index();
    CheckStatement statement = task.statement();
    RegisteredCheck check = registry.find(statement.definition()).orElseThrow();
    AssertionDefinition definition = registry.definition(statement.definition()).orElseThrow();
    Path output = task.outputDirectory();
    return switch (outcome) {
      case LaunchOutcome.Completed completed ->
          accept(
              index,
              check,
              statement,
              definition,
              output,
              completed.result(),
              completed.evidenceSha256());
      case LaunchOutcome.Failed failed ->
          failed(index, check, statement, definition.kind(), output, failed.cause());
      case LaunchOutcome.TimedOut timedOut -> {
        // remote jobs time out under the runner's checkTimeout, not this process's (PROJ-27)
        Duration remote = timedOut.timeout();
        Duration applied = remote != null ? remote : timeout;
        OfeEvent.CHECK_TIMEOUT
            .line()
            .with("statement", index)
            .with("check", check.id())
            .with("definition", statement.definition().id())
            .with(
                "timeoutSeconds",
                (check.check() instanceof ExternalCheck external
                        ? external.effectiveTimeout(applied)
                        : applied)
                    .toSeconds())
            .log();
        EvidenceFiles.cleanUp(output, Set.of());
        yield Judged.replacedBy(
            OfeCode.CHECK_TIMEOUT,
            replaced(statement, definition.kind(), OfeCode.CHECK_TIMEOUT, List.of()));
      }
      case LaunchOutcome.OutputInvalid invalid -> {
        OfeEvent.CHECK_OUTPUT_INVALID
            .line()
            .with("statement", index)
            .with("check", check.id())
            .with("definition", statement.definition().id())
            .with("violations", invalid.violationCodes())
            .log();
        EvidenceFiles.cleanUp(output, Set.of());
        yield Judged.replacedBy(
            OfeCode.CHECK_OUTPUT_INVALID,
            replaced(
                statement,
                definition.kind(),
                OfeCode.CHECK_OUTPUT_INVALID,
                invalid.violationCodes()));
      }
    };
  }

  private Judged failed(
      int index,
      RegisteredCheck check,
      CheckStatement statement,
      RecordKind kind,
      Path output,
      String cause) {
    OfeEvent.CHECK_FAILED
        .line()
        .with("statement", index)
        .with("check", check.id())
        .with("definition", statement.definition().id())
        .with("cause", cause)
        .log();
    EvidenceFiles.cleanUp(output, Set.of());
    return Judged.replacedBy(
        OfeCode.CHECK_FAILED, replaced(statement, kind, OfeCode.CHECK_FAILED, List.of()));
  }

  private Judged accept(
      int index,
      RegisteredCheck check,
      CheckStatement statement,
      AssertionDefinition definition,
      Path output,
      CheckResult result,
      @Nullable Map<String, String> seals) {
    List<Violation> problems = new ArrayList<>();
    List<AcceptedEvidence> evidence = List.of();
    Validation<List<AcceptedEvidence>> files =
        EvidenceFiles.accept(output, statement.recordId(), result.evidence());
    if (files.isValid()) {
      evidence = files.value();
      if (seals != null) {
        Validation<List<AcceptedEvidence>> sealed = EvidenceFiles.checkSeals(evidence, seals);
        if (sealed.isValid()) {
          evidence = sealed.value();
        } else {
          problems.addAll(sealed.violations());
        }
      }
    } else {
      problems.addAll(files.violations());
    }
    AssertionRecord record = null;
    if (problems.isEmpty()) {
      Validation<AssertionRecord> built = toRecord(statement, definition, result, evidence);
      if (built.isValid()) {
        record = built.value();
        problems.addAll(GenericChecks.check(registry.genericDefinitions(), record));
      } else {
        problems.addAll(built.violations());
      }
    }
    if (record == null || !problems.isEmpty()) {
      List<String> codes = problems.stream().map(v -> v.code().name()).distinct().sorted().toList();
      OfeEvent.CHECK_OUTPUT_INVALID
          .line()
          .with("statement", index)
          .with("check", check.id())
          .with("definition", statement.definition().id())
          .with("violations", codes)
          .log();
      EvidenceFiles.cleanUp(output, Set.of());
      return Judged.replacedBy(
          OfeCode.CHECK_OUTPUT_INVALID,
          replaced(statement, definition.kind(), OfeCode.CHECK_OUTPUT_INVALID, codes));
    }
    Set<Path> keep = new HashSet<>();
    evidence.forEach(e -> keep.add(e.file()));
    EvidenceFiles.cleanUp(output, keep);
    return Judged.accepted(new StatementResult(record, evidence));
  }

  private static Validation<AssertionRecord> toRecord(
      CheckStatement statement,
      AssertionDefinition definition,
      CheckResult result,
      List<AcceptedEvidence> evidence) {
    AssertionRecord.Builder builder =
        AssertionRecord.builder()
            .id(statement.recordId())
            .kind(definition.kind())
            .definition(statement.definition())
            .parameters(statement.parameters())
            .details(result.details())
            .evidence(evidence.stream().map(AcceptedEvidence::id).toList())
            .limitations(result.limitations());
    switch (result) {
      case CheckResult.Test test -> {
        if (definition.kind() != RecordKind.TEST) {
          return kindMismatch(definition);
        }
        Validation<TestResult> testResult = TestResult.of(test.outcome(), test.reason());
        if (!testResult.isValid()) {
          return Validation.invalid(testResult.violations());
        }
        builder.result(testResult.value());
      }
      case CheckResult.Measurement measurement -> {
        if (definition.kind() != RecordKind.MEASUREMENT) {
          return kindMismatch(definition);
        }
        builder.executionStatus(measurement.status()).value(measurement.value());
      }
    }
    return builder.build();
  }

  private static Validation<AssertionRecord> kindMismatch(AssertionDefinition definition) {
    return Validation.invalid(
        new Violation(
            ViolationCode.KIND_MISMATCH,
            "/kind",
            "the result does not fit a " + definition.kind().specName() + " definition"));
  }

  /** A record in place of the check's result; never {@code earl:failed}, never check output. */
  private static StatementResult replaced(
      CheckStatement statement, RecordKind kind, OfeCode code, List<String> violationCodes) {
    AssertionRecord.Builder builder =
        AssertionRecord.builder()
            .id(statement.recordId())
            .kind(kind)
            .definition(statement.definition())
            .parameters(statement.parameters())
            .evidence(List.of())
            .limitations(List.of(Limitations.line(code, violationCodes)));
    boolean notRun = code == OfeCode.NO_CHECK;
    if (kind == RecordKind.TEST) {
      builder.result(
          notRun
              ? new TestResult(Outcome.UNTESTED, null)
              : new TestResult(Outcome.CANT_TELL, ResultReason.EXECUTION_ERROR));
    } else {
      builder.executionStatus(notRun ? ExecutionStatus.NOT_EXECUTED : ExecutionStatus.ERROR);
    }
    Validation<AssertionRecord> built = builder.build();
    if (!built.isValid()) {
      // the statement passed validation before any check ran, so this cannot happen
      throw new IllegalStateException("replacement record is invalid: " + built.violations());
    }
    return new StatementResult(built.value(), List.of());
  }
}
