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
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;

/** Writes and strictly reads the four messages of the runner protocol (PROJ-14 AC-4). */
public final class RunnerMessages {

  /** A job id: a UUID in its canonical form. */
  private static final Pattern JOB_ID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

  private static final Set<String> HELLO =
      Set.of("protocol", "type", "registryDigest", "checkConfigurationDigest");
  private static final Set<String> PING = Set.of("protocol", "type");
  private static final Set<String> RUN =
      Set.of("protocol", "type", "jobId", "deadline", "snapshot", "statements");
  private static final Set<String> SNAPSHOT = Set.of("root", "files");
  private static final Set<String> STATEMENT =
      Set.of("id", "definition", "parameters", "configuration", "outputDir");
  private static final Set<String> RESULT = Set.of("protocol", "type", "jobId", "statements");
  private static final Set<String> STATUSES =
      Set.of(RunnerProtocol.CRASHED, RunnerProtocol.TIMED_OUT, RunnerProtocol.NO_RESULT);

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
   * @param deadline the job's deadline
   * @param snapshotRoot the snapshot root, relative to the job volume
   * @param files the snapshot's files (empty for a single file)
   * @param statements the statements
   */
  public record Run(
      String jobId,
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
   * One statement of a {@code result}: exactly one of {@code response} and {@code status}.
   *
   * @param id the record id
   * @param response the raw check result, or {@code null}
   * @param status {@code crashed}, {@code timedOut} or {@code noResult}, or {@code null}
   */
  public record ResultEntry(String id, @Nullable JsonValue response, @Nullable String status) {}

  /**
   * A {@code result} message.
   *
   * @param jobId the job id
   * @param statements one entry per statement
   */
  public record Result(String jobId, List<ResultEntry> statements) {

    /** Copies the list. */
    public Result {
      statements = List.copyOf(statements);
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
      statements.add(new JsonObject(st));
    }
    m.put("statements", new JsonArray(statements));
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
      case RunnerProtocol.HELLO, RunnerProtocol.RUN, RunnerProtocol.RESULT, RunnerProtocol.PING ->
          type;
      default -> throw new ProtocolException("unknown message type");
    };
  }

  /**
   * Reads a {@code hello}.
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
    return new Run(jobId, deadline, root, files, statements);
  }

  /**
   * Reads a {@code result}. Only the message's frame is checked strictly; an entry that has neither
   * or both of {@code response} and {@code status}, or an unknown status, comes back as status
   * {@code noResult}, so the statement is judged like a check without a result.
   *
   * @param message the message
   * @return the raw results
   * @throws ProtocolException if it is not a well-formed result
   */
  public static Result readResult(JsonObject message) throws ProtocolException {
    expect(message, RunnerProtocol.RESULT, RESULT);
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
      boolean wellFormed = st.members().size() == 2 && (response != null || known != null);
      if (!wellFormed) {
        entries.add(new ResultEntry(id, null, RunnerProtocol.NO_RESULT));
      } else if (response != null) {
        entries.add(new ResultEntry(id, response, null));
      } else {
        entries.add(new ResultEntry(id, null, known));
      }
    }
    return new Result(jobId, entries);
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
