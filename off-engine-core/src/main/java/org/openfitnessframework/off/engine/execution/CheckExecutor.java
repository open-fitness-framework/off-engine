package org.openfitnessframework.off.engine.execution;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.model.TestResult;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.execution.internal.EvidenceFiles;
import org.openfitnessframework.off.engine.execution.internal.GenericChecks;
import org.openfitnessframework.off.engine.execution.internal.Limitations;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * <p>The records never depend on the parallelism. A check that ignores its deadline keeps running
 * on its abandoned daemon thread; it no longer counts against the limit.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3, §6.4</a>
 */
public final class CheckExecutor {

  private static final Logger LOG = LoggerFactory.getLogger(CheckExecutor.class);

  private final CheckRegistry registry;
  private final ExecutionSettings settings;
  private final Clock clock;
  private final ArtifactAccess artifacts;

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
   * Creates the executor.
   *
   * @param registry the registered checks
   * @param settings parallelism and timeout
   * @param clock the clock for deadlines
   * @param artifacts the read-only artifact access every check gets in its context (PROJ-6 AC-24),
   *     usually {@code ArtifactDirectories.artifactAccess()}
   */
  public CheckExecutor(
      CheckRegistry registry, ExecutionSettings settings, Clock clock, ArtifactAccess artifacts) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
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
    int threads = Math.min(settings.parallelism(), copy.size());
    AtomicInteger counter = new AtomicInteger();
    ExecutorService supervisors =
        Executors.newFixedThreadPool(
            threads,
            runnable -> {
              Thread thread =
                  new Thread(runnable, "ofe-check-supervisor-" + counter.incrementAndGet());
              thread.setDaemon(true);
              return thread;
            });
    try {
      List<Future<StatementResult>> futures = new ArrayList<>();
      for (int i = 0; i < copy.size(); i++) {
        int index = i;
        CheckStatement statement = copy.get(i);
        futures.add(supervisors.submit(() -> run(index, statement, snapshot, workDirectory)));
      }
      List<StatementResult> results = new ArrayList<>();
      for (Future<StatementResult> future : futures) {
        results.add(await(future));
      }
      return Validation.valid(results);
    } finally {
      supervisors.shutdownNow();
    }
  }

  private static StatementResult await(Future<StatementResult> future) {
    try {
      return future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while executing checks", e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof UncheckedIOException io) {
        throw io;
      }
      throw new IllegalStateException("check supervisor failed", e.getCause());
    }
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

  // ---------------------------------------------------------------------------------- execution

  private StatementResult run(
      int index, CheckStatement statement, CheckSnapshot snapshot, Path workDirectory) {
    ArtifactRef ref = statement.definition();
    RegisteredCheck check = registry.find(ref).orElse(null);
    if (check == null) {
      LOG.info("check.missing: statement {}, definition {}", index, ref.id());
      return replaced(statement, statement.kind(), OfeCode.NO_CHECK, List.of());
    }
    AssertionDefinition definition = registry.definition(ref).orElseThrow();
    RecordKind kind = definition.kind();
    Path output = workDirectory.resolve("statement-" + index);
    try {
      Files.createDirectory(output);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot create the output directory of statement " + index, e);
    }
    Duration timeout =
        check.check() instanceof ExternalCheck external
            ? external.effectiveTimeout(settings.timeout())
            : settings.timeout();
    Instant deadline = clock.instant().plus(timeout);
    CheckContext context =
        new CheckContext(
            snapshot.root(),
            snapshot.files(),
            statement.parameters(),
            ref,
            definition,
            statement.configuration(),
            output,
            deadline,
            artifacts);
    if (check.check() instanceof ExternalCheck external) {
      return runExternal(
          index, check, external, statement, definition, context, timeout, workDirectory);
    }
    CompletableFuture<@Nullable CheckResult> outcome = new CompletableFuture<>();
    CheckResult result;
    Thread worker = null;
    try {
      worker =
          new Thread(
              () -> {
                try {
                  outcome.complete(check.check().execute(context));
                } catch (Throwable t) {
                  outcome.completeExceptionally(t);
                }
              },
              "ofe-check-" + index);
      worker.setDaemon(true);
      worker.start();
      try {
        result = outcome.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        worker.interrupt();
        LOG.warn(
            "check.timeout: statement {}, check {}, definition {}, timeout {}",
            index,
            check.id(),
            ref.id(),
            timeout);
        EvidenceFiles.cleanUp(output, Set.of());
        return replaced(statement, kind, OfeCode.CHECK_TIMEOUT, List.of());
      }
    } catch (ExecutionException e) {
      Throwable cause = e.getCause() == null ? e : e.getCause();
      return failed(index, check, statement, kind, output, cause.getClass().getName());
    } catch (InterruptedException e) {
      // the assessment is cancelled (e.g. a job of the HTTP service): stop the check as well
      if (worker != null) {
        worker.interrupt();
      }
      Thread.currentThread().interrupt();
      return failed(index, check, statement, kind, output, e.getClass().getName());
    } catch (RuntimeException | OutOfMemoryError e) {
      // the worker thread could not be started
      return failed(index, check, statement, kind, output, e.getClass().getName());
    }
    if (result == null) {
      return failed(index, check, statement, kind, output, "no result");
    }
    return accept(index, check, statement, definition, output, result);
  }

  /** An external check: the launcher owns the deadline and kills the process tree (PROJ-11). */
  private StatementResult runExternal(
      int index,
      RegisteredCheck check,
      ExternalCheck external,
      CheckStatement statement,
      AssertionDefinition definition,
      CheckContext context,
      Duration timeout,
      Path workDirectory) {
    Path output = context.outputDirectory();
    LaunchOutcome outcome =
        external.launch(context, timeout, workDirectory.resolve("external-" + index));
    return switch (outcome) {
      case LaunchOutcome.Completed completed ->
          accept(index, check, statement, definition, output, completed.result());
      case LaunchOutcome.Failed failed ->
          failed(index, check, statement, definition.kind(), output, failed.cause());
      case LaunchOutcome.TimedOut timedOut -> {
        LOG.warn(
            "check.timeout: statement {}, check {}, definition {}, timeout {}",
            index,
            check.id(),
            statement.definition().id(),
            timeout);
        EvidenceFiles.cleanUp(output, Set.of());
        yield replaced(statement, definition.kind(), OfeCode.CHECK_TIMEOUT, List.of());
      }
      case LaunchOutcome.OutputInvalid invalid -> {
        LOG.warn(
            "check.output_invalid: statement {}, check {}, definition {}, violations {}",
            index,
            check.id(),
            statement.definition().id(),
            invalid.violationCodes());
        EvidenceFiles.cleanUp(output, Set.of());
        yield replaced(
            statement, definition.kind(), OfeCode.CHECK_OUTPUT_INVALID, invalid.violationCodes());
      }
    };
  }

  private StatementResult failed(
      int index,
      RegisteredCheck check,
      CheckStatement statement,
      RecordKind kind,
      Path output,
      String cause) {
    LOG.warn(
        "check.failed: statement {}, check {}, definition {}, cause {}",
        index,
        check.id(),
        statement.definition().id(),
        cause);
    EvidenceFiles.cleanUp(output, Set.of());
    return replaced(statement, kind, OfeCode.CHECK_FAILED, List.of());
  }

  private StatementResult accept(
      int index,
      RegisteredCheck check,
      CheckStatement statement,
      AssertionDefinition definition,
      Path output,
      CheckResult result) {
    List<Violation> problems = new ArrayList<>();
    List<AcceptedEvidence> evidence = List.of();
    Validation<List<AcceptedEvidence>> files =
        EvidenceFiles.accept(output, statement.recordId(), result.evidence());
    if (files.isValid()) {
      evidence = files.value();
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
      LOG.warn(
          "check.output_invalid: statement {}, check {}, definition {}, violations {}",
          index,
          check.id(),
          statement.definition().id(),
          codes);
      EvidenceFiles.cleanUp(output, Set.of());
      return replaced(statement, definition.kind(), OfeCode.CHECK_OUTPUT_INVALID, codes);
    }
    Set<Path> keep = new HashSet<>();
    evidence.forEach(e -> keep.add(e.file()));
    EvidenceFiles.cleanUp(output, keep);
    return new StatementResult(record, evidence);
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
