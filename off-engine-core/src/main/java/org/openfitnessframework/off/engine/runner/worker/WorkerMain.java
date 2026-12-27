package org.openfitnessframework.off.engine.runner.worker;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.execution.DefinitionPluginPass;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.registry.internal.ManifestCheck;
import org.openfitnessframework.off.engine.registry.internal.PluginDirectory;
import org.openfitnessframework.off.engine.registry.internal.PluginJars;
import org.openfitnessframework.off.engine.registry.internal.PluginManifests;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;
import org.openfitnessframework.off.engine.runner.internal.Responses;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * The main class of a check worker process (PROJ-20), started by the check runner with the same
 * class path: {@code java … WorkerMain}. Everything it needs comes on standard input (one JSON
 * line, then closed); its standard output is never read.
 *
 * <p>Before any untrusted code runs it reads its plug-in JAR into memory and checks the bytes
 * against the SHA-256 the runner registered, reads the JAR's manifest, connects to the runner's
 * socket and presents its token. Only on {@code load} (sent once every worker of the job is
 * connected) are the check classes loaded: the built-in checks from the engine's class path, a
 * plug-in's classes from the verified bytes in memory, compared with the manifest exactly as at
 * startup. Then it runs statements, each on its own daemon thread, and judges {@code validate}
 * records with its {@code DefinitionPlugin}s, until the runner closes the connection.
 */
public final class WorkerMain {

  /** The largest startup line: 1 MiB. */
  private static final int MAX_STARTUP_BYTES = 1 << 20;

  private final JsonObject startup;
  private final String mode;
  private final ArtifactAccess artifacts;
  private final Map<String, Thread> running = new ConcurrentHashMap<>();
  private final Set<String> cancelled = ConcurrentHashMap.newKeySet();
  private byte @Nullable [] jarBytes;
  private @Nullable String jarProblem;
  private PluginManifests.@Nullable Read manifest;
  private @Nullable CheckRegistry registry;
  private @Nullable MessageChannel channel;
  private Path snapshotRoot = Path.of(".");
  private List<String> snapshotFiles = List.of();

  private WorkerMain(JsonObject startup, String mode, ArtifactAccess artifacts) {
    this.startup = startup;
    this.mode = mode;
    this.artifacts = artifacts;
  }

  /**
   * Runs the worker; the process ends when the runner closes the connection.
   *
   * @param args ignored
   */
  public static void main(String[] args) {
    int code;
    try {
      code = run(System.in);
    } catch (RuntimeException | Error e) {
      System.err.println("worker failed: " + e.getClass().getName());
      code = 3;
    }
    // no shutdown hook of plug-in code may delay the end of the worker
    Runtime.getRuntime().halt(code);
  }

  /**
   * Runs the worker until the runner closes the connection.
   *
   * @param stdin where the startup line comes from
   * @return the exit code
   */
  static int run(InputStream stdin) {
    JsonObject startup;
    String mode;
    ArtifactAccess artifacts;
    try {
      startup = readStartup(stdin);
      mode = WorkerMessages.string(startup, "mode");
      List<Path> directories = new ArrayList<>();
      for (String dir : WorkerMessages.stringArray(startup, "artifactDirectories")) {
        directories.add(Path.of(dir));
      }
      if (directories.isEmpty()) {
        artifacts = ArtifactAccess.none();
      } else {
        Checked<ArtifactDirectories> opened =
            ArtifactDirectories.open(directories, "artifact directories");
        artifacts = opened.isOk() ? opened.value().artifactAccess() : ArtifactAccess.none();
      }
    } catch (IOException e) {
      System.err.println("worker startup unreadable: " + e.getClass().getName());
      return 2;
    }
    WorkerMain worker = new WorkerMain(startup, mode, artifacts);
    try {
      worker.prepare();
      worker.connect();
      worker.serve();
      return 0;
    } catch (EOFException e) {
      return 0; // the runner closed the connection: the job is over
    } catch (IOException e) {
      System.err.println("worker connection failed: " + e.getClass().getName());
      return 2;
    }
  }

  private static JsonObject readStartup(InputStream stdin) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    int b;
    while ((b = stdin.read()) != -1 && b != '\n') {
      if (line.size() >= MAX_STARTUP_BYTES) {
        throw new ProtocolException("startup too large");
      }
      line.write(b);
    }
    stdin.close();
    Validation<JsonValue> parsed =
        OffJson.parse(
            line.toByteArray(), JsonLimits.DEFAULTS.withMaxDocumentBytes(MAX_STARTUP_BYTES));
    if (!parsed.isValid() || !(parsed.value() instanceof JsonObject object)) {
      throw new ProtocolException("startup is not a JSON object");
    }
    return object;
  }

  // ------------------------------------------------------------------------- trusted phase

  /**
   * Reads and verifies the plug-in JAR before anything untrusted runs anywhere in the job: the
   * bytes become the only source of the plug-in's classes (AC-4).
   */
  private void prepare() throws ProtocolException {
    if (!(startup.members().get("jar") instanceof JsonObject jar)) {
      return;
    }
    String fileName = WorkerMessages.string(jar, "fileName");
    Path path = Path.of(WorkerMessages.string(jar, "path"));
    String expected = WorkerMessages.string(jar, "sha256");
    try {
      byte[] bytes = Files.readAllBytes(path);
      if (!expected.equals(sha256(bytes))) {
        jarProblem = "the JAR bytes differ from the bytes registered at startup";
        return;
      }
      jarBytes = bytes;
      PluginManifests.Read read = PluginManifests.read(path, fileName);
      if (read.sha256() == null || !expected.equals(read.sha256().value())) {
        jarProblem = "the JAR changed while its manifest was read";
        return;
      }
      manifest = read;
    } catch (IOException e) {
      jarProblem = "the JAR cannot be read (" + e.getClass().getSimpleName() + ")";
    }
  }

  private void connect() throws IOException {
    String socket = WorkerMessages.string(startup, "socket");
    java.nio.channels.SocketChannel connection =
        java.nio.channels.SocketChannel.open(StandardProtocolFamily.UNIX);
    try {
      connection.connect(UnixDomainSocketAddress.of(socket));
    } catch (IOException e) {
      connection.close();
      throw e;
    }
    MessageChannel opened = new MessageChannel(connection);
    channel = opened;
    Map<String, JsonValue> hello = new LinkedHashMap<>();
    hello.put("token", new JsonString(WorkerMessages.string(startup, "token")));
    opened.send(WorkerMessages.message(WorkerMessages.HELLO, hello));
  }

  // ------------------------------------------------------------------------------- serving

  private void serve() throws IOException {
    MessageChannel ch = java.util.Objects.requireNonNull(channel);
    while (true) {
      JsonObject message = ch.read();
      switch (WorkerMessages.type(message)) {
        case WorkerMessages.LOAD -> {
          List<Problem> problems = load(message);
          Map<String, JsonValue> m = new LinkedHashMap<>();
          m.put("problems", WorkerMessages.problems(problems));
          ch.send(WorkerMessages.message(WorkerMessages.LOADED, m));
        }
        case WorkerMessages.EXECUTE -> execute(message);
        case WorkerMessages.CANCEL -> cancel(WorkerMessages.string(message, "id"));
        case WorkerMessages.VALIDATE -> validate(message);
        default -> throw new ProtocolException("unexpected message type");
      }
    }
  }

  // ------------------------------------------------------------------------------- loading

  private List<Problem> load(JsonObject message) throws ProtocolException {
    if (message.members().get("snapshot") instanceof JsonObject snapshot) {
      snapshotRoot = Path.of(WorkerMessages.string(snapshot, "root"));
      snapshotFiles = WorkerMessages.stringArray(snapshot, "files");
    }
    List<Problem> problems = new ArrayList<>();
    List<Check> checks;
    if (startup.members().get("jar") instanceof JsonObject jar) {
      checks = loadPlugin(WorkerMessages.string(jar, "fileName"), problems);
    } else {
      checks =
          loadBuiltIn(
              WorkerMessages.stringArray(startup, WorkerMessages.BUILT_IN_CLASSES), problems);
    }
    if (!problems.isEmpty() || checks == null) {
      return List.copyOf(problems);
    }
    Checked<CheckRegistry> loaded = CheckRegistry.load(checks, null);
    if (!loaded.isOk()) {
      return loaded.problems();
    }
    if (!WorkerMessages.VERIFY.equals(mode)) {
      registry = loaded.value();
    }
    return List.of();
  }

  private @Nullable List<Check> loadPlugin(String fileName, List<Problem> problems) {
    String source = "plug-in " + fileName;
    byte[] bytes = jarBytes;
    PluginManifests.Read read = manifest;
    if (bytes == null || read == null) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              jarProblem == null ? "the JAR was not read" : jarProblem));
      return null;
    }
    if (!read.problems().isEmpty() || read.sha256() == null) {
      problems.addAll(read.problems());
      return null;
    }
    MemoryJarLoader loader;
    List<String> listed;
    try {
      loader = MemoryJarLoader.of(fileName, bytes, WorkerMain.class.getClassLoader());
      byte[] service = loader.entry(PluginJars.SERVICE_FILE);
      listed =
          service == null
              ? List.of()
              : PluginJars.listedProviders(new ByteArrayInputStream(service));
    } catch (IOException | RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "the JAR cannot be read (" + e.getClass().getSimpleName() + ")"));
      return null;
    }
    List<Check> classes = PluginJars.loadClasses(fileName, listed, loader, problems);
    if (classes == null || !problems.isEmpty()) {
      return null;
    }
    List<ManifestCheck> matched =
        PluginDirectory.match(
            read, java.util.Objects.requireNonNull(read.sha256()), classes, problems);
    if (matched == null || !problems.isEmpty()) {
      return null;
    }
    return List.copyOf(matched);
  }

  /** The built-in checks the runner registered, by class name, from the engine's class path. */
  private static @Nullable List<Check> loadBuiltIn(
      List<String> classNames, List<Problem> problems) {
    Map<String, Check> found = new LinkedHashMap<>();
    try {
      for (ServiceLoader.Provider<Check> provider :
          ServiceLoader.load(Check.class, WorkerMain.class.getClassLoader()).stream().toList()) {
        String name = provider.type().getName();
        if (classNames.contains(name) && !found.containsKey(name)) {
          found.put(name, provider.get());
        }
      }
      for (String name : classNames) {
        if (!found.containsKey(name)) {
          Class<?> type = Class.forName(name, true, WorkerMain.class.getClassLoader());
          found.put(name, (Check) type.getConstructor().newInstance());
        }
      }
    } catch (ReflectiveOperationException
        | ServiceConfigurationError
        | LinkageError
        | RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              "built-in checks",
              "a built-in check cannot be loaded (" + e.getClass().getSimpleName() + ")"));
      return null;
    }
    List<Check> checks = new ArrayList<>();
    for (String name : classNames) {
      checks.add(java.util.Objects.requireNonNull(found.get(name)));
    }
    return checks;
  }

  // ----------------------------------------------------------------------------- statements

  private void execute(JsonObject message) throws ProtocolException {
    String id = WorkerMessages.string(message, "id");
    JsonObject statement = WorkerMessages.object(message, "statement");
    JsonValue definitionRef = statement.members().get("definition");
    Validation<ArtifactRef> ref = definitionRef == null ? null : ArtifactRef.read(definitionRef);
    if (ref == null || !ref.isValid()) {
      throw new ProtocolException("a statement's definition is not an ArtifactRef");
    }
    JsonObject parameters = WorkerMessages.object(statement, "parameters");
    JsonObject configuration =
        statement.members().get("configuration") instanceof JsonObject c ? c : null;
    Path output = Path.of(WorkerMessages.string(message, "outputDir"));
    Instant deadline;
    try {
      deadline = Instant.parse(WorkerMessages.string(message, "deadline"));
    } catch (DateTimeParseException e) {
      throw new ProtocolException("deadline is not an RFC 3339 time");
    }
    CheckRegistry loaded = registry;
    Optional<RegisteredCheck> check = loaded == null ? Optional.empty() : loaded.find(ref.value());
    Optional<AssertionDefinition> definition =
        loaded == null ? Optional.empty() : loaded.definition(ref.value());
    if (check.isEmpty() || definition.isEmpty()) {
      answer(id, null, "crashed", "no check for the definition");
      return;
    }
    CheckContext context =
        new CheckContext(
            snapshotRoot,
            snapshotFiles,
            parameters,
            ref.value(),
            definition.get(),
            configuration,
            output,
            deadline,
            artifacts);
    Check target = check.get().check();
    Thread thread =
        new Thread(
            () -> {
              try {
                CheckResult result = target.execute(context);
                if (result == null) {
                  answer(id, null, "noResult", "no result");
                } else {
                  answer(id, Responses.write(result), null, null);
                }
              } catch (Throwable t) {
                answer(id, null, "crashed", t.getClass().getName());
              } finally {
                running.remove(id);
              }
            },
            "ofe-check-" + id);
    thread.setDaemon(true);
    running.put(id, thread);
    thread.start();
  }

  private void cancel(String id) {
    cancelled.add(id);
    Thread thread = running.remove(id);
    if (thread != null) {
      thread.interrupt();
    }
  }

  private void answer(
      String id, @Nullable JsonObject response, @Nullable String status, @Nullable String cause) {
    if (cancelled.contains(id)) {
      return; // abandoned at its deadline: the late result is ignored
    }
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("id", new JsonString(id));
    if (response != null) {
      m.put("response", response);
    } else {
      m.put("status", new JsonString(status == null ? "crashed" : status));
      m.put("cause", new JsonString(cause == null ? "unknown" : cause));
    }
    MessageChannel ch = java.util.Objects.requireNonNull(channel);
    try {
      ch.send(WorkerMessages.message(WorkerMessages.RESULT, m));
    } catch (ProtocolException e) {
      // the result is larger than a message may be
      Map<String, JsonValue> failed = new LinkedHashMap<>();
      failed.put("id", new JsonString(id));
      failed.put("status", new JsonString("crashed"));
      failed.put("cause", new JsonString("result too large"));
      try {
        ch.send(WorkerMessages.message(WorkerMessages.RESULT, failed));
      } catch (IOException again) {
        ch.close();
      }
    } catch (IOException e) {
      ch.close(); // the runner is gone; the reading loop ends
    }
  }

  // ------------------------------------------------------------------------------- validate

  private void validate(JsonObject message) throws IOException {
    String id = WorkerMessages.string(message, "id");
    RunnerMessages.Validate validate =
        RunnerMessages.readValidate(WorkerMessages.object(message, "body"));
    CheckRegistry loaded = registry;
    List<JsonValue> verdicts = new ArrayList<>();
    for (AssertionRecord record : validate.records()) {
      List<String> codes;
      List<String> failure = null;
      if (loaded == null) {
        codes = List.of(OfeCode.DEFINITION_PLUGIN_FAILED.name());
      } else {
        DefinitionPluginPass.Judgement judgement =
            DefinitionPluginPass.judgeQuietly(
                loaded.definitionsWithPlugins(), record, validate.context());
        codes = judgement.codes();
        failure = judgement.failure();
      }
      Map<String, JsonValue> r = new LinkedHashMap<>();
      r.put("id", new JsonString(record.id()));
      r.put("violations", WorkerMessages.strings(codes));
      if (failure != null) {
        r.put("failure", WorkerMessages.strings(failure));
      }
      verdicts.add(new JsonObject(r));
    }
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("id", new JsonString(id));
    m.put("records", new JsonArray(verdicts));
    java.util.Objects.requireNonNull(channel)
        .send(WorkerMessages.message(WorkerMessages.VALIDATED, m));
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is missing from the JDK", e);
    }
  }
}
