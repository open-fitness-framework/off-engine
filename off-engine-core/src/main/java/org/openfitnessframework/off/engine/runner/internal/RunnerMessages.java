package org.openfitnessframework.off.engine.runner.internal;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Assessment;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;

/**
 * Writes and strictly reads the six messages of the runner protocol (PROJ-14 AC-4, PROJ-19 AC-10).
 */
public final class RunnerMessages {

  /** A job id: a UUID in its canonical form. */
  private static final Pattern JOB_ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

  private static final Set<String> HELLO =
      Set.of("protocol", "type", "registryDigest", "checkConfigurationDigest");

  /** The member of a runner's {@code hello} with its {@code checkParallelism} (v5). */
  public static final String CHECK_PARALLELISM = "checkParallelism";

  /** The member of a runner's {@code hello} with its {@code checkTimeout} (v5). */
  public static final String CHECK_TIMEOUT = "checkTimeout";

  private static final Set<String> RUNNER_HELLO =
      Set.of(
          "protocol",
          "type",
          "registryDigest",
          "checkConfigurationDigest",
          CHECK_PARALLELISM,
          CHECK_TIMEOUT);
  private static final Set<String> PING = Set.of("protocol", "type");
  private static final Set<String> RUN =
      Set.of("protocol", "type", "jobId", "requestId", "deadline", "snapshot", "statements");
  private static final Set<String> SNAPSHOT = Set.of("root", "files");
  private static final Set<String> STATEMENT =
      Set.of("id", "definition", "parameters", "configuration", "outputDir");
  private static final Set<String> RESULT = Set.of("protocol", "type", "jobId", "statements");
  private static final Set<String> VALIDATE =
      Set.of("protocol", "type", "jobId", "subject", "assessment", "evidence", "records");
  private static final Set<String> VALIDATED = Set.of("protocol", "type", "jobId", "records");
  private static final Set<String> ACCEPTED = Set.of("id", "verdict");
  private static final Set<String> REJECTED = Set.of("id", "verdict", "violations");

  /** The codes a {@code validated} answer may name: off-core's and DEFINITION_PLUGIN_FAILED. */
  private static final Set<String> VIOLATION_CODES = violationCodes();

  private static final Set<String> STATUSES =
      Set.of(RunnerProtocol.CRASHED, RunnerProtocol.TIMED_OUT, RunnerProtocol.NO_RESULT);

  /** The member of a {@code result} entry with the statement's run time (v2). */
  public static final String RUN_TIME = "runTimeMs";

  private RunnerMessages() {}

  /**
   * One statement of a {@code run}.
   *
   * @param id the record id
   * @param definition the definition reference
   * @param parameters the parameters
   * @param configuration the check configuration entry, or {@code null}
   * @param outputDir the output directory, relative to the job volume
   */
  public record RunStatement(
      String id,
      ArtifactRef definition,
      JsonObject parameters,
      @Nullable JsonObject configuration,
      String outputDir) {}

  /**
   * A {@code run} message: one job.
   *
   * @param jobId the job id
   * @param requestId the request id of the job (PROJ-15 AC-5), for the runner's log lines
   * @param deadline the job's deadline
   * @param snapshotRoot the snapshot root, relative to the job volume
   * @param files the snapshot's files (empty for a single file)
   * @param statements the statements
   */
  public record Run(
      String jobId,
      String requestId,
      Instant deadline,
      String snapshotRoot,
      List<String> files,
      List<RunStatement> statements) {

    /** Copies the lists. */
    public Run {
      files = List.copyOf(files);
      statements = List.copyOf(statements);
    }
  }

  /**
   * One statement of a {@code result}: exactly one of {@code response} and {@code status}, and the
   * statement's run time (v2).
   *
   * @param id the record id
   * @param response the raw check result, or {@code null}
   * @param status {@code crashed}, {@code timedOut} or {@code noResult}, or {@code null}
   * @param runTimeMs the run time in milliseconds as the runner reported it; {@code null} when it
   *     is missing or not a whole number from 0 to {@value #MAX_RUN_TIME_MS}
   * @param evidenceSha256 (v4) the SHA-256 (lowercase hex) of each evidence file by the path the
   *     response gives, taken by the runner when the statement reported; {@code null} without seals
   */
  public record ResultEntry(
      String id,
      @Nullable JsonValue response,
      @Nullable String status,
      @Nullable Long runTimeMs,
      @Nullable Map<String, String> evidenceSha256) {

    /** Copies the seals. */
    public ResultEntry {
      evidenceSha256 = evidenceSha256 == null ? null : Map.copyOf(evidenceSha256);
    }

    /**
     * An entry without sealed evidence.
     *
     * @param id the record id
     * @param response the raw check result, or {@code null}
     * @param status the status, or {@code null}
     * @param runTimeMs the run time in milliseconds, or {@code null}
     */
    public ResultEntry(
        String id,
        @Nullable JsonValue response,
        @Nullable String status,
        @Nullable Long runTimeMs) {
      this(id, response, status, runTimeMs, null);
    }
  }

  /** The member of a {@code result} entry with the sealed evidence digests (v4). */
  public static final String EVIDENCE_SHA256 = "evidenceSha256";

  private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

  /** The largest run time read from a {@code result} entry: about 31 years in milliseconds. */
  public static final long MAX_RUN_TIME_MS = 1L << 50;

  /**
   * A {@code result} message.
   *
   * @param jobId the job id
   * @param statements one entry per statement
   * @param workerStarts the starts of the job's check workers (v4); empty when there were none
   */
  public record Result(String jobId, List<ResultEntry> statements, List<WorkerStart> workerStarts) {

    /** Copies the lists. */
    public Result {
      statements = List.copyOf(statements);
      workerStarts = List.copyOf(workerStarts);
    }

    /**
     * A result without worker starts.
     *
     * @param jobId the job id
     * @param statements one entry per statement
     */
    public Result(String jobId, List<ResultEntry> statements) {
      this(jobId, statements, List.of());
    }
  }

  /**
   * The start of one check worker of the job (v4, PROJ-20 AC-16): its source and the time from the
   * process start until it was connected and loaded.
   *
   * @param source {@code built-in} or {@code plug-in <file>}
   * @param durationMs the start time in milliseconds
   */
  public record WorkerStart(String source, long durationMs) {}

  /** The optional member of a {@code result} with the worker starts (v4). */
  public static final String WORKER_STARTS = "workerStarts";

  private static final Set<String> RESULT_ALLOWED =
      Set.of("protocol", "type", "jobId", "statements", WORKER_STARTS);

  /** The longest source read from a {@code workerStarts} entry. */
  private static final int MAX_SOURCE = 300;

  /**
   * A {@code validate} message (v3): the records to judge and the report context.
   *
   * @param jobId the job id
   * @param context the report's subject, assessment and evidence items
   * @param records the records, in report order
   */
  public record Validate(String jobId, ReportContext context, List<AssertionRecord> records) {

    /** Copies the list. */
    public Validate {
      records = List.copyOf(records);
    }
  }

  /**
   * One record of a {@code validated} answer.
   *
   * @param id the record id
   * @param violations the violation codes; empty when the record is accepted
   */
  public record Verdict(String id, List<String> violations) {

    /** Copies the list. */
    public Verdict {
      violations = List.copyOf(violations);
    }
  }

  /**
   * A {@code validated} message (v3).
   *
   * @param jobId the job id
   * @param records one verdict per record
   */
  public record Validated(String jobId, List<Verdict> records) {

    /** Copies the list. */
    public Validated {
      records = List.copyOf(records);
    }
  }

  // ------------------------------------------------------------------------------------- writing

  /**
   * A {@code hello}.
   *
   * @param hello the values
   * @return the message
   */
  public static JsonObject hello(RunnerHello hello) {
    Map<String, JsonValue> m = header(RunnerProtocol.HELLO, hello.protocol());
    m.put("registryDigest", new JsonString(hello.registryDigest()));
    m.put("checkConfigurationDigest", new JsonString(hello.checkConfigurationDigest()));
    ExecutionSettings settings = hello.settings();
    if (settings != null) {
      // v5: only the runner's hello announces its execution settings
      m.put(CHECK_PARALLELISM, new JsonNumber(Integer.toString(settings.parallelism())));
      m.put(CHECK_TIMEOUT, new JsonString(settings.timeout().toString()));
    }
    return new JsonObject(m);
  }

  /**
   * A {@code ping}.
   *
   * @return the message
   */
  public static JsonObject ping() {
    return new JsonObject(header(RunnerProtocol.PING, RunnerProtocol.ID));
  }

  /**
   * A {@code run}.
   *
   * @param run the job
   * @return the message
   */
  public static JsonObject run(Run run) {
    Map<String, JsonValue> m = header(RunnerProtocol.RUN, RunnerProtocol.ID);
    m.put("jobId", new JsonString(run.jobId()));
    m.put("requestId", new JsonString(run.requestId()));
    m.put("deadline", new JsonString(DateTimeFormatter.ISO_INSTANT.format(run.deadline())));
    Map<String, JsonValue> snapshot = new LinkedHashMap<>();
    snapshot.put("root", new JsonString(run.snapshotRoot()));
    snapshot.put("files", strings(run.files()));
    m.put("snapshot", new JsonObject(snapshot));
    List<JsonValue> statements = new ArrayList<>();
    for (RunStatement s : run.statements()) {
      Map<String, JsonValue> st = new LinkedHashMap<>();
      st.put("id", new JsonString(s.id()));
      st.put("definition", s.definition().toJson());
      st.put("parameters", s.parameters());
      JsonObject configuration = s.configuration();
      if (configuration != null) {
        st.put("configuration", configuration);
      }
      st.put("outputDir", new JsonString(s.outputDir()));
      statements.add(new JsonObject(st));
    }
    m.put("statements", new JsonArray(statements));
    return new JsonObject(m);
  }

  /**
   * A {@code result}.
   *
   * @param result the raw results
   * @return the message
   */
  public static JsonObject result(Result result) {
    Map<String, JsonValue> m = header(RunnerProtocol.RESULT, RunnerProtocol.ID);
    m.put("jobId", new JsonString(result.jobId()));
    List<JsonValue> statements = new ArrayList<>();
    for (ResultEntry e : result.statements()) {
      Map<String, JsonValue> st = new LinkedHashMap<>();
      st.put("id", new JsonString(e.id()));
      JsonValue response = e.response();
      String status = e.status();
      if (response != null) {
        st.put("response", response);
      } else {
        st.put("status", new JsonString(Objects.requireNonNull(status, "status")));
      }
      Long runTime = e.runTimeMs();
      if (runTime != null) {
        st.put(RUN_TIME, new JsonNumber(Long.toString(runTime)));
      }
      Map<String, String> seals = e.evidenceSha256();
      if (response != null && seals != null) {
        Map<String, JsonValue> sealed = new java.util.TreeMap<>();
        seals.forEach((path, hex) -> sealed.put(path, new JsonString(hex)));
        st.put(EVIDENCE_SHA256, new JsonObject(sealed));
      }
      statements.add(new JsonObject(st));
    }
    m.put("statements", new JsonArray(statements));
    if (!result.workerStarts().isEmpty()) {
      List<JsonValue> starts = new ArrayList<>();
      for (WorkerStart start : result.workerStarts()) {
        Map<String, JsonValue> w = new LinkedHashMap<>();
        w.put("source", new JsonString(start.source()));
        w.put("durationMs", new JsonNumber(Long.toString(start.durationMs())));
        starts.add(new JsonObject(w));
      }
      m.put(WORKER_STARTS, new JsonArray(starts));
    }
    return new JsonObject(m);
  }

  /**
   * A {@code validate}.
   *
   * @param validate the records and the context
   * @return the message
   */
  public static JsonObject validate(Validate validate) {
    Map<String, JsonValue> m = header(RunnerProtocol.VALIDATE, RunnerProtocol.ID);
    m.put("jobId", new JsonString(validate.jobId()));
    m.put("subject", validate.context().subject().toJson());
    m.put("assessment", validate.context().assessment().toJson());
    m.put(
        "evidence",
        new JsonArray(
            validate.context().evidence().stream().map(e -> (JsonValue) e.toJson()).toList()));
    m.put(
        "records",
        new JsonArray(validate.records().stream().map(r -> (JsonValue) r.toJson()).toList()));
    return new JsonObject(m);
  }

  /**
   * A {@code validated}.
   *
   * @param validated the verdicts
   * @return the message
   */
  public static JsonObject validated(Validated validated) {
    Map<String, JsonValue> m = header(RunnerProtocol.VALIDATED, RunnerProtocol.ID);
    m.put("jobId", new JsonString(validated.jobId()));
    List<JsonValue> records = new ArrayList<>();
    for (Verdict verdict : validated.records()) {
      Map<String, JsonValue> r = new LinkedHashMap<>();
      r.put("id", new JsonString(verdict.id()));
      if (verdict.violations().isEmpty()) {
        r.put("verdict", new JsonString(RunnerProtocol.ACCEPTED));
      } else {
        r.put("verdict", new JsonString(RunnerProtocol.REJECTED));
        r.put("violations", strings(verdict.violations()));
      }
      records.add(new JsonObject(r));
    }
    m.put("records", new JsonArray(records));
    return new JsonObject(m);
  }

  private static Map<String, JsonValue> header(String type, String protocol) {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("protocol", new JsonString(protocol));
    m.put("type", new JsonString(type));
    return m;
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().map(v -> (JsonValue) new JsonString(v)).toList());
  }

  // ------------------------------------------------------------------------------------- reading

  /**
   * The type of a message of this protocol version. A {@code hello} may name another protocol (it
   * is answered and compared); every other message must name {@value RunnerProtocol#ID}.
   *
   * @param message the message
   * @return {@code hello}, {@code run}, {@code result} or {@code ping}
   * @throws ProtocolException if the type is missing or unknown, or the protocol differs
   */
  public static String type(JsonObject message) throws ProtocolException {
    String type = string(message, "type");
    String protocol = string(message, "protocol");
    if (!type.equals(RunnerProtocol.HELLO) && !protocol.equals(RunnerProtocol.ID)) {
      throw new ProtocolException("another protocol");
    }
    return switch (type) {
      case RunnerProtocol.HELLO,
          RunnerProtocol.RUN,
          RunnerProtocol.RESULT,
          RunnerProtocol.PING,
          RunnerProtocol.VALIDATE,
          RunnerProtocol.VALIDATED ->
          type;
      default -> throw new ProtocolException("unknown message type");
    };
  }

  /**
   * Reads the OFE's {@code hello} (read by the runner): exactly the members of v4, without
   * execution settings.
   *
   * @param message the message
   * @return the values
   * @throws ProtocolException if it is not a well-formed hello
   */
  public static RunnerHello readHello(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.HELLO, HELLO);
    return new RunnerHello(
        string(message, "protocol"),
        string(message, "registryDigest"),
        string(message, "checkConfigurationDigest"));
  }

  /**
   * Reads a runner's {@code hello} (read by the OFE, PROJ-27 AC-1 to AC-3). The protocol id is read
   * first: a {@code hello} of this version must carry {@code checkParallelism} (a whole number from
   * 1 to {@value ExecutionSettings#MAX_PARALLELISM}) and {@code checkTimeout} (a positive ISO 8601
   * duration); a {@code hello} of another version is read without them (it is a mismatch anyway).
   *
   * @param message the message
   * @return the values, with the runner's execution settings for this protocol version
   * @throws ProtocolException if it is not a well-formed hello; the reason names a bad member
   */
  public static RunnerHello readRunnerHello(JsonObject message) throws ProtocolException {
    if (!RunnerProtocol.HELLO.equals(type(message))) {
      throw new ProtocolException("unexpected message type");
    }
    String protocol = string(message, "protocol");
    boolean current = protocol.equals(RunnerProtocol.ID);
    members(message, HELLO, RUNNER_HELLO);
    RunnerHello hello =
        new RunnerHello(
            protocol,
            string(message, "registryDigest"),
            string(message, "checkConfigurationDigest"));
    if (!current) {
      return hello;
    }
    return hello.withSettings(new ExecutionSettings(parallelism(message), checkTimeout(message)));
  }

  private static int parallelism(JsonObject message) throws ProtocolException {
    JsonValue value = message.members().get(CHECK_PARALLELISM);
    if (value instanceof JsonNumber number && number.isPlainInteger()) {
      java.math.BigInteger n = number.bigDecimalValue().toBigIntegerExact();
      if (n.signum() > 0
          && n.compareTo(java.math.BigInteger.valueOf(ExecutionSettings.MAX_PARALLELISM)) <= 0) {
        return n.intValueExact();
      }
    }
    throw new ProtocolException(
        CHECK_PARALLELISM
            + " is missing or not a whole number from 1 to "
            + ExecutionSettings.MAX_PARALLELISM);
  }

  private static java.time.Duration checkTimeout(JsonObject message) throws ProtocolException {
    if (message.members().get(CHECK_TIMEOUT) instanceof JsonString text) {
      try {
        java.time.Duration timeout = java.time.Duration.parse(text.value());
        if (!timeout.isNegative() && !timeout.isZero()) {
          return timeout;
        }
      } catch (DateTimeParseException e) {
        // reported below
      }
    }
    throw new ProtocolException(CHECK_TIMEOUT + " is missing or not a positive ISO 8601 duration");
  }

  /**
   * Checks a {@code ping}.
   *
   * @param message the message
   * @throws ProtocolException if it is not a well-formed ping
   */
  public static void readPing(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.PING, PING);
  }

  /**
   * Reads a {@code run}.
   *
   * @param message the message
   * @return the job
   * @throws ProtocolException if it is not a well-formed run
   */
  public static Run readRun(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.RUN, RUN);
    String jobId = jobId(message);
    String requestId = string(message, "requestId");
    if (!LogContext.isValidRequestId(requestId)) {
      throw new ProtocolException("requestId is not a valid request id");
    }
    Instant deadline;
    try {
      deadline = Instant.parse(string(message, "deadline"));
    } catch (DateTimeParseException e) {
      throw new ProtocolException("deadline is not an RFC 3339 time");
    }
    JsonObject snapshot = object(message, "snapshot");
    members(snapshot, SNAPSHOT, SNAPSHOT);
    String root = string(snapshot, "root");
    List<String> files = new ArrayList<>();
    for (JsonValue v : array(snapshot, "files")) {
      files.add(asString(v));
    }
    List<RunStatement> statements = new ArrayList<>();
    for (JsonValue v : array(message, "statements")) {
      if (!(v instanceof JsonObject st)) {
        throw new ProtocolException("a statement is not an object");
      }
      members(st, Set.of("id", "definition", "parameters", "outputDir"), STATEMENT);
      Validation<ArtifactRef> definition =
          ArtifactRef.read(Objects.requireNonNull(st.members().get("definition")));
      if (!definition.isValid()) {
        throw new ProtocolException("a statement's definition is not an ArtifactRef");
      }
      JsonValue configuration = st.members().get("configuration");
      if (configuration != null && !(configuration instanceof JsonObject)) {
        throw new ProtocolException("a statement's configuration is not an object");
      }
      statements.add(
          new RunStatement(
              string(st, "id"),
              definition.value(),
              object(st, "parameters"),
              (JsonObject) configuration,
              string(st, "outputDir")));
    }
    return new Run(jobId, requestId, deadline, root, files, statements);
  }

  /**
   * Reads a {@code result}. Only the message's frame is checked strictly; an entry that has neither
   * or both of {@code response} and {@code status}, an unknown status or an unknown member comes
   * back as status {@code noResult}, so the statement is judged like a check without a result. A
   * {@code runTimeMs} that is missing or not a whole number from 0 to {@value #MAX_RUN_TIME_MS}
   * comes back as {@code null} (PROJ-15 EC-5); the entry is read as before. Entries of the optional
   * {@code workerStarts} (v4) that are not well-formed are left out.
   *
   * @param message the message
   * @return the raw results
   * @throws ProtocolException if it is not a well-formed result
   */
  public static Result readResult(JsonObject message) throws ProtocolException {
    if (!RunnerProtocol.RESULT.equals(type(message))) {
      throw new ProtocolException("unexpected message type");
    }
    members(message, RESULT, RESULT_ALLOWED);
    String jobId = jobId(message);
    List<ResultEntry> entries = new ArrayList<>();
    for (JsonValue v : array(message, "statements")) {
      if (!(v instanceof JsonObject st)) {
        throw new ProtocolException("a result entry is not an object");
      }
      String id = string(st, "id");
      JsonValue response = st.members().get("response");
      JsonValue status = st.members().get("status");
      String known =
          status instanceof JsonString s && STATUSES.contains(s.value()) ? s.value() : null;
      boolean hasRunTime = st.members().containsKey(RUN_TIME);
      Long runTime = runTime(st.members().get(RUN_TIME));
      JsonValue sealValue = st.members().get(EVIDENCE_SHA256);
      Map<String, String> seals = sealValue == null ? null : seals(sealValue);
      int size = st.members().size() - (hasRunTime ? 1 : 0) - (sealValue != null ? 1 : 0);
      boolean wellFormed =
          size == 2
              && (response != null || known != null)
              && (sealValue == null || (response != null && seals != null));
      if (!wellFormed) {
        entries.add(new ResultEntry(id, null, RunnerProtocol.NO_RESULT, runTime));
      } else if (response != null) {
        entries.add(new ResultEntry(id, response, null, runTime, seals == null ? Map.of() : seals));
      } else {
        entries.add(new ResultEntry(id, null, known, runTime));
      }
    }
    return new Result(jobId, entries, workerStarts(message.members().get(WORKER_STARTS)));
  }

  /** Reads {@code workerStarts} leniently: entries that are not well-formed are left out. */
  private static List<WorkerStart> workerStarts(@Nullable JsonValue value) {
    if (!(value instanceof JsonArray array)) {
      return List.of();
    }
    List<WorkerStart> starts = new ArrayList<>();
    for (JsonValue v : array.elements()) {
      if (v instanceof JsonObject o
          && o.members().size() == 2
          && o.members().get("source") instanceof JsonString source
          && !source.value().isEmpty()
          && source.value().length() <= MAX_SOURCE) {
        Long duration = runTime(o.members().get("durationMs"));
        if (duration != null) {
          starts.add(new WorkerStart(source.value(), duration));
        }
      }
    }
    return List.copyOf(starts);
  }

  /**
   * Reads a {@code validate} (v3) strictly: the subject, the assessment, the evidence items and the
   * records must each be valid off-core objects.
   *
   * @param message the message
   * @return the records and the context
   * @throws ProtocolException if it is not a well-formed validate
   */
  public static Validate readValidate(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.VALIDATE, VALIDATE);
    String jobId = jobId(message);
    Validation<AssetBinding> subject =
        AssetBinding.read(Objects.requireNonNull(message.members().get("subject")));
    Validation<Assessment> assessment =
        Assessment.read(Objects.requireNonNull(message.members().get("assessment")));
    if (!subject.isValid() || !assessment.isValid()) {
      throw new ProtocolException("subject or assessment is invalid");
    }
    List<EvidenceItem> evidence = new ArrayList<>();
    for (JsonValue v : array(message, "evidence")) {
      Validation<EvidenceItem> item = EvidenceItem.read(v);
      if (!item.isValid()) {
        throw new ProtocolException("an evidence item is invalid");
      }
      evidence.add(item.value());
    }
    List<AssertionRecord> records = new ArrayList<>();
    Set<String> ids = new java.util.HashSet<>();
    for (JsonValue v : array(message, "records")) {
      Validation<AssertionRecord> record = AssertionRecord.read(v);
      if (!record.isValid()) {
        throw new ProtocolException("a record is invalid");
      }
      if (!ids.add(record.value().id())) {
        throw new ProtocolException("a record is listed twice");
      }
      records.add(record.value());
    }
    if (records.isEmpty()) {
      throw new ProtocolException("validate without records");
    }
    return new Validate(
        jobId, new ReportContext(subject.value(), assessment.value(), evidence), records);
  }

  /**
   * Reads a {@code validated} (v3) strictly: every record has exactly {@code id} and {@code
   * verdict} {@value RunnerProtocol#ACCEPTED}, or {@code id}, {@code verdict} {@value
   * RunnerProtocol#REJECTED} and a non-empty list of distinct known violation codes; no record is
   * listed twice. Whether the records are those the OFE sent is checked by the caller.
   *
   * @param message the message
   * @return the verdicts
   * @throws ProtocolException if it is not a well-formed validated
   */
  public static Validated readValidated(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.VALIDATED, VALIDATED);
    String jobId = jobId(message);
    List<Verdict> verdicts = new ArrayList<>();
    Set<String> ids = new java.util.HashSet<>();
    for (JsonValue v : array(message, "records")) {
      if (!(v instanceof JsonObject record)) {
        throw new ProtocolException("a validated record is not an object");
      }
      String id = string(record, "id");
      if (!ids.add(id)) {
        throw new ProtocolException("a validated record is listed twice");
      }
      String verdict = string(record, "verdict");
      if (verdict.equals(RunnerProtocol.ACCEPTED)) {
        members(record, ACCEPTED, ACCEPTED);
        verdicts.add(new Verdict(id, List.of()));
      } else if (verdict.equals(RunnerProtocol.REJECTED)) {
        members(record, REJECTED, REJECTED);
        List<String> codes = new ArrayList<>();
        for (JsonValue c : array(record, "violations")) {
          String code = asString(c);
          if (!VIOLATION_CODES.contains(code)) {
            throw new ProtocolException("an unknown violation code");
          }
          if (codes.contains(code)) {
            throw new ProtocolException("a violation code is listed twice");
          }
          codes.add(code);
        }
        if (codes.isEmpty()) {
          throw new ProtocolException("a rejected record without violations");
        }
        verdicts.add(new Verdict(id, codes));
      } else {
        throw new ProtocolException("an unknown verdict");
      }
    }
    return new Validated(jobId, verdicts);
  }

  private static Set<String> violationCodes() {
    Set<String> codes = new java.util.HashSet<>();
    for (ViolationCode code : ViolationCode.values()) {
      codes.add(code.name());
    }
    codes.add(OfeCode.DEFINITION_PLUGIN_FAILED.name());
    return Set.copyOf(codes);
  }

  /** The seals of an entry, or {@code null} if they are not an object of SHA-256 hex strings. */
  private static @Nullable Map<String, String> seals(JsonValue value) {
    if (!(value instanceof JsonObject object)) {
      return null;
    }
    Map<String, String> seals = new LinkedHashMap<>();
    for (Map.Entry<String, JsonValue> e : object.members().entrySet()) {
      if (!(e.getValue() instanceof JsonString hex) || !SHA256_HEX.matcher(hex.value()).matches()) {
        return null;
      }
      seals.put(e.getKey(), hex.value());
    }
    return seals;
  }

  /** The run time of an entry, or {@code null} if it is missing or not plausible (EC-5). */
  private static @Nullable Long runTime(@Nullable JsonValue value) {
    if (!(value instanceof JsonNumber number) || !number.isPlainInteger()) {
      return null;
    }
    java.math.BigInteger ms = number.bigDecimalValue().toBigIntegerExact();
    if (ms.signum() < 0 || ms.compareTo(java.math.BigInteger.valueOf(MAX_RUN_TIME_MS)) > 0) {
      return null;
    }
    return ms.longValueExact();
  }

  private static void expect(JsonObject message, String type, Set<String> allowed)
      throws ProtocolException {
    if (!type.equals(type(message))) {
      throw new ProtocolException("unexpected message type");
    }
    members(message, allowed, allowed);
  }

  private static void members(JsonObject object, Set<String> required, Set<String> allowed)
      throws ProtocolException {
    for (String name : object.members().keySet()) {
      if (!allowed.contains(name)) {
        throw new ProtocolException("unknown member");
      }
    }
    for (String name : required) {
      if (!object.members().containsKey(name)) {
        throw new ProtocolException("missing member");
      }
    }
  }

  private static String jobId(JsonObject message) throws ProtocolException {
    String jobId = string(message, "jobId");
    if (!JOB_ID.matcher(jobId).matches()) {
      throw new ProtocolException("jobId is not a UUID");
    }
    return jobId;
  }

  private static String string(JsonObject object, String name) throws ProtocolException {
    JsonValue value = object.members().get(name);
    if (value == null) {
      throw new ProtocolException("missing member");
    }
    return asString(value);
  }

  private static String asString(JsonValue value) throws ProtocolException {
    if (!(value instanceof JsonString s)) {
      throw new ProtocolException("a member is not a string");
    }
    return s.value();
  }

  private static JsonObject object(JsonObject object, String name) throws ProtocolException {
    if (!(object.members().get(name) instanceof JsonObject o)) {
      throw new ProtocolException("a member is not an object");
    }
    return o;
  }

  private static List<JsonValue> array(JsonObject object, String name) throws ProtocolException {
    if (!(object.members().get(name) instanceof JsonArray a)) {
      throw new ProtocolException("a member is not an array");
    }
    return a.elements();
  }
}
