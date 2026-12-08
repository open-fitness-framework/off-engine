package org.openfitnessframework.off.engine.runner.worker;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.CheckTask;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.CheckSource;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.runner.JobVolume;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.runner.RunnerServer;
import org.openfitnessframework.off.engine.runner.TimedOutcome;
import org.openfitnessframework.off.engine.runner.internal.EvidenceSeals;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/**
 * One job of the check runner with its workers (PROJ-20 AC-1, AC-2, AC-5, AC-10 to AC-13, AC-16).
 *
 * <p>The statements are grouped by the source of their check: the built-in checks, each plug-in
 * JAR, external checks. One worker per Java source is started, all at once; each gets its own
 * private directory, a one-time token and, for a plug-in, a copy of the registered JAR bytes. The
 * runner waits until every worker is connected over the job's socket and has presented its token;
 * only then is the socket deleted and {@code load} sent, so no plug-in code of the job runs before
 * every worker's channel is authenticated. A worker that does not get there, or is not loaded,
 * within the ready limit fails the job.
 *
 * <p>Statements then run with one global limit of {@code checkParallelism}; a statement's timeout
 * starts when it is handed to its ready worker. Each answer is accepted only on the connection of
 * the worker it was sent to, and its evidence is sealed at once. A worker that dies costs only its
 * own open statements ({@code crashed}); a statement past its deadline is {@code timedOut} and
 * abandoned in its worker, which goes on.
 */
final class WorkerJob {

  /** How far the job deadline is moved by the time its workers took to start. */
  static final Duration MAX_DEADLINE_SHIFT = Duration.ofSeconds(20);

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String SOCKET_FILE = "w.sock";

  private final String jobId;
  private final CheckRegistry registry;
  private final PluginBytes jars;
  private final WorkerSettings settings;
  private final ExecutionSettings execution;
  private final LocalChecks external;
  private final Clock clock;
  private final List<Path> artifactDirectories;
  private final Path root;
  private final String mode;
  private final Map<String, WorkerProcess> workers = new LinkedHashMap<>();
  private final Map<String, List<Problem>> loadProblems = new ConcurrentHashMap<>();
  private final List<RunnerMessages.WorkerStart> starts =
      java.util.Collections.synchronizedList(new ArrayList<>());
  private final Map<String, String> failures = new ConcurrentHashMap<>();
  private final Set<String> reported = ConcurrentHashMap.newKeySet();

  WorkerJob(
      String jobId,
      CheckRegistry registry,
      PluginBytes jars,
      WorkerSettings settings,
      ExecutionSettings execution,
      LocalChecks external,
      Clock clock,
      List<Path> artifactDirectories,
      Path root,
      String mode) {
    this.mode = mode;
    this.jobId = jobId;
    this.registry = registry;
    this.jars = jars;
    this.settings = settings;
    this.execution = execution;
    this.external = external;
    this.clock = clock;
    this.artifactDirectories = List.copyOf(artifactDirectories);
    this.root = root;
  }

  /** The source of a statement's check: {@code built-in}, {@code plug-in <file>} or null. */
  @Nullable String sourceOf(ArtifactRef definition) {
    RegisteredCheck check = registry.find(definition).orElse(null);
    if (check == null) {
      return null;
    }
    return sourceOf(check.source());
  }

  static @Nullable String sourceOf(CheckSource source) {
    if (source.isExternal()) {
      return null;
    }
    return source.toString();
  }

  // --------------------------------------------------------------------------------- start

  /**
   * Starts one worker per Java source of the tasks and waits until all are ready.
   *
   * @param tasks the job's tasks
   * @param snapshot the job's snapshot
   * @return the longest start duration
   * @throws IOException if a worker cannot be started or is not ready in time (AC-12)
   */
  Duration start(List<CheckTask> tasks, CheckSnapshot snapshot) throws IOException {
    List<String> sources = new ArrayList<>();
    for (CheckTask task : tasks) {
      String source = sourceOf(task.statement().definition());
      if (source != null && !sources.contains(source)) {
        sources.add(source);
      }
    }
    return startSources(sources, snapshot);
  }

  /**
   * Starts one worker per source and waits until all are ready.
   *
   * @param sources the sources ({@code built-in}, {@code plug-in <file>})
   * @param snapshot the job's snapshot, or {@code null} for verification workers
   * @return the longest start duration
   * @throws IOException if a worker cannot be started or is not ready in time
   */
  Duration startSources(List<String> sources, @Nullable CheckSnapshot snapshot) throws IOException {
    if (sources.isEmpty()) {
      return Duration.ZERO; // EC-1: only external checks, no worker
    }
    createPrivate(root);
    Path socket = root.resolve(SOCKET_FILE);
    Map<String, WorkerProcess> byToken = new ConcurrentHashMap<>();
    try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      server.bind(UnixDomainSocketAddress.of(socket));
      int n = 0;
      for (String source : sources) {
        n++;
        Path home = root.resolve("w" + n);
        createPrivate(home);
        String token = HexFormat.of().formatHex(bytes(32));
        WorkerProcess worker;
        try {
          worker =
              WorkerProcess.start(settings, source, home, startup(source, home, socket, token));
        } catch (IOException | RuntimeException e) {
          notReady(source, "not_started");
          throw new IOException("a worker could not be started", e);
        }
        workers.put(source, worker);
        byToken.put(token, worker);
      }
      acceptAll(server, byToken);
    } finally {
      Files.deleteIfExists(socket);
    }
    // every worker of the job is connected: only now may plug-in code run (AC-8)
    Map<String, JsonValue> load = new LinkedHashMap<>();
    if (snapshot != null) {
      Map<String, JsonValue> snap = new LinkedHashMap<>();
      snap.put("root", new JsonString(snapshot.root().toAbsolutePath().toString()));
      snap.put("files", WorkerMessages.strings(snapshot.files()));
      load.put("snapshot", new JsonObject(snap));
    }
    for (WorkerProcess worker : workers.values()) {
      try {
        worker.load(load);
      } catch (IOException e) {
        // the worker died after it connected: AC-10 when its answer is missing below
      }
    }
    Duration longest = Duration.ZERO;
    for (WorkerProcess worker : workers.values()) {
      Duration left = settings.readyLimit().minus(worker.age());
      JsonObject loaded;
      try {
        loaded = worker.loaded().get(Math.max(1, left.toNanos()), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        notReady(worker.source(), "not_ready");
        throw new IOException("a worker was not ready within " + settings.readyLimit());
      } catch (ExecutionException e) {
        failed(worker.source(), "died_while_loading");
        continue;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while the workers started", e);
      }
      List<Problem> problems = WorkerMessages.readProblems(loaded);
      Duration took = worker.age();
      longest = took.compareTo(longest) > 0 ? took : longest;
      loadProblems.put(worker.source(), problems);
      if (WorkerMessages.VERIFY.equals(mode)) {
        continue;
      }
      if (!problems.isEmpty()) {
        failed(
            worker.source(),
            "load_failed: "
                + String.join(
                    ", ", problems.stream().map(p -> p.code().name()).distinct().toList()));
        continue;
      }
      OfeEvent.RUNNER_WORKER_STARTED
          .line()
          .with("source", worker.source())
          .with("durationMs", took.toMillis())
          .log();
      starts.add(new RunnerMessages.WorkerStart(worker.source(), took.toMillis()));
    }
    return longest;
  }

  private void acceptAll(ServerSocketChannel server, Map<String, WorkerProcess> byToken)
      throws IOException {
    CompletableFuture<Void> all = new CompletableFuture<>();
    Set<WorkerProcess> waiting = ConcurrentHashMap.newKeySet();
    waiting.addAll(byToken.values());
    for (WorkerProcess worker : List.copyOf(waiting)) {
      CompletableFuture<Void> unused =
          worker
              .gone()
              .thenRun(() -> {
                if (waiting.contains(worker)) {
                  all.completeExceptionally(new IOException("a worker ended before it connected"));
                }
              });
    }
    Thread acceptor =
        Thread.ofPlatform()
            .daemon()
            .name("ofe-worker-acceptor")
            .start(
                LogContext.wrap(() -> {
                  while (!all.isDone()) {
                    SocketChannel connection;
                    try {
                      connection = server.accept();
                    } catch (ClosedChannelException e) {
                      return;
                    } catch (IOException e) {
                      continue;
                    }
                    Thread.ofVirtual().start(() -> greet(connection, byToken, waiting, all));
                  }
                }));
    Duration limit = settings.readyLimit();
    try {
      all.get(limit.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException | ExecutionException e) {
      for (WorkerProcess worker : waiting) {
        notReady(worker.source(), e instanceof TimeoutException ? "not_ready" : "not_started");
      }
      throw new IOException("the workers did not connect", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while the workers started", e);
    } finally {
      all.complete(null);
      server.close();
      acceptor.interrupt();
    }
  }

  /** Reads a connection's {@code hello}; only a known, unused token is accepted. */
  private static void greet(
      SocketChannel connection,
      Map<String, WorkerProcess> byToken,
      Set<WorkerProcess> waiting,
      CompletableFuture<Void> all) {
    MessageChannel channel = new MessageChannel(connection);
    try {
      JsonObject hello = channel.read();
      if (!WorkerMessages.HELLO.equals(WorkerMessages.type(hello))) {
        channel.close();
        return;
      }
      WorkerProcess worker = byToken.remove(WorkerMessages.string(hello, "token"));
      if (worker == null || all.isDone()) {
        channel.close();
        return;
      }
      worker.attach(channel);
      waiting.remove(worker);
      if (waiting.isEmpty()) {
        all.complete(null);
      }
    } catch (IOException | RuntimeException e) {
      channel.close();
    }
  }

  private JsonObject startup(String source, Path home, Path socket, String token)
      throws IOException {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("token", new JsonString(token));
    m.put("socket", new JsonString(socket.toAbsolutePath().toString()));
    m.put("mode", new JsonString(mode));
    m.put(
        "artifactDirectories",
        WorkerMessages.strings(
            artifactDirectories.stream().map(p -> p.toAbsolutePath().toString()).toList()));
    if (source.equals(CheckSource.BUILT_IN.toString())) {
      List<String> classes = new ArrayList<>();
      for (RegisteredCheck check : registry.checks()) {
        if (check.source().isBuiltIn()) {
          classes.add(check.check().getClass().getName());
        }
      }
      m.put(WorkerMessages.BUILT_IN_CLASSES, WorkerMessages.strings(classes));
    } else {
      String fileName = source.substring("plug-in ".length());
      m.put("jar", jars.writeJar(fileName, home));
    }
    return new JsonObject(m);
  }

  // ----------------------------------------------------------------------------- execution

  /**
   * Runs the statements.
   *
   * @param snapshot the snapshot
   * @param tasks the tasks
   * @param privateDirectory the job's private directory (for external checks)
   * @param deadline the job's deadline, moved by the workers' start
   * @return one entry per task, in task order
   */
  List<RunnerMessages.ResultEntry> execute(
      CheckSnapshot snapshot, List<CheckTask> tasks, Path privateDirectory, Instant deadline) {
    int threads = Math.max(1, Math.min(execution.parallelism(), tasks.size()));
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
      List<Future<RunnerMessages.ResultEntry>> futures = new ArrayList<>();
      for (CheckTask task : tasks) {
        futures.add(
            supervisors.submit(
                LogContext.wrap(() -> statement(task, snapshot, privateDirectory, deadline))));
      }
      List<RunnerMessages.ResultEntry> entries = new ArrayList<>();
      for (Future<RunnerMessages.ResultEntry> future : futures) {
        try {
          entries.add(future.get());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("interrupted while executing checks", e);
        } catch (ExecutionException e) {
          throw new IllegalStateException("check supervisor failed", e.getCause());
        }
      }
      return entries;
    } finally {
      supervisors.shutdownNow();
    }
  }

  private RunnerMessages.ResultEntry statement(
      CheckTask task, CheckSnapshot snapshot, Path privateDirectory, Instant callDeadline) {
    CheckStatement statement = task.statement();
    String recordId = statement.recordId();
    String source = sourceOf(statement.definition());
    if (source == null) {
      // an external check (or none): launched by the runner as before (PROJ-11)
      TimedOutcome timed = external.runTask(task, snapshot, privateDirectory, callDeadline);
      return RunnerServer.sealedEntry(recordId, timed, task.outputDirectory());
    }
    WorkerProcess worker = workers.get(source);
    long start = System.nanoTime();
    if (worker == null || failures.containsKey(source)) {
      return status(recordId, RunnerProtocol.CRASHED, start);
    }
    Instant now = clock.instant();
    Instant deadline = now.plus(execution.timeout());
    if (callDeadline.isBefore(deadline)) {
      deadline = callDeadline;
    }
    Duration timeout = Duration.between(now, deadline);
    if (timeout.isNegative() || timeout.isZero()) {
      return status(recordId, RunnerProtocol.TIMED_OUT, start);
    }
    Map<String, JsonValue> m = new LinkedHashMap<>();
    Map<String, JsonValue> st = new LinkedHashMap<>();
    st.put("id", new JsonString(recordId));
    st.put("definition", statement.definition().toJson());
    st.put("parameters", statement.parameters());
    JsonObject configuration = statement.configuration();
    if (configuration != null) {
      st.put("configuration", configuration);
    }
    m.put("statement", new JsonObject(st));
    m.put(
        "outputDir",
        new JsonString(task.outputDirectory().toAbsolutePath().normalize().toString()));
    m.put("deadline", new JsonString(DateTimeFormatter.ISO_INSTANT.format(deadline)));
    WorkerProcess.Request request = worker.request(WorkerMessages.EXECUTE, m);
    JsonObject answer;
    try {
      answer = request.answer().get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      worker.cancel(request.id()); // AC-13: the worker goes on with the source's other statements
      return status(recordId, RunnerProtocol.TIMED_OUT, start);
    } catch (ExecutionException e) {
      failed(source, "died");
      return status(recordId, RunnerProtocol.CRASHED, start);
    } catch (InterruptedException e) {
      worker.cancel(request.id());
      Thread.currentThread().interrupt();
      return status(recordId, RunnerProtocol.CRASHED, start);
    }
    long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
    JsonValue response = answer.members().get("response");
    if (response != null) {
      // sealed now, when the statement reported (AC-20)
      Map<String, String> seals =
          EvidenceSeals.seal(task.outputDirectory(), EvidenceSeals.paths(response));
      return new RunnerMessages.ResultEntry(recordId, response, null, ms, seals);
    }
    String status =
        answer.members().get("status") instanceof JsonString s
                && s.value().equals(RunnerProtocol.NO_RESULT)
            ? RunnerProtocol.NO_RESULT
            : RunnerProtocol.CRASHED;
    return new RunnerMessages.ResultEntry(recordId, null, status, ms);
  }

  private static RunnerMessages.ResultEntry status(String recordId, String status, long start) {
    return new RunnerMessages.ResultEntry(
        recordId, null, status, Duration.ofNanos(System.nanoTime() - start).toMillis());
  }

  // ------------------------------------------------------------------------------ validate

  /**
   * Whether a worker of this job has {@code DefinitionPlugin}s the OFE may ask for.
   *
   * @return {@code true} if a worker must stay until {@code validated}
   */
  boolean hasDefinitionPlugins() {
    return !keptSources().isEmpty();
  }

  private Set<String> keptSources() {
    Set<String> kept = new java.util.HashSet<>();
    for (ArtifactRef ref : registry.remoteDefinitionPlugins()) {
      String source = sourceOf(ref);
      if (source != null && workers.containsKey(source)) {
        kept.add(source);
      }
    }
    return kept;
  }

  /** Stops the workers that no {@code validate} can need. */
  void stopUnneeded() {
    Set<String> kept = keptSources();
    List<WorkerProcess> stop = new ArrayList<>();
    workers.forEach((source, worker) -> {
      if (!kept.contains(source)) {
        stop.add(worker);
      }
    });
    stopAll(stop);
  }

  /**
   * Judges records with the {@code DefinitionPlugin}s of their workers (AC-11).
   *
   * @param records the records
   * @param context the report context
   * @return one verdict per record, in record order
   */
  List<RunnerMessages.Verdict> validate(List<AssertionRecord> records, ReportContext context) {
    Map<String, List<AssertionRecord>> bySource = new LinkedHashMap<>();
    for (AssertionRecord record : records) {
      String source = sourceOf(record.definition());
      bySource.computeIfAbsent(source == null ? "" : source, s -> new ArrayList<>()).add(record);
    }
    Map<String, List<String>> codes = new ConcurrentHashMap<>();
    Map<String, CompletableFuture<JsonObject>> answers = new LinkedHashMap<>();
    bySource.forEach((source, list) -> {
      WorkerProcess worker = workers.get(source);
      if (worker == null || failures.containsKey(source) || worker.isGone()) {
        return;
      }
      Map<String, JsonValue> m = new LinkedHashMap<>();
      m.put("body", RunnerMessages.validate(new RunnerMessages.Validate(jobId, context, list)));
      answers.put(source, worker.request(WorkerMessages.VALIDATE, m).answer());
    });
    long until = System.nanoTime() + execution.timeout().toNanos();
    answers.forEach((source, answer) -> {
      try {
        JsonObject validated =
            answer.get(Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS);
        for (JsonValue v : WorkerMessages.array(validated, "records")) {
          if (v instanceof JsonObject r) {
            String id = WorkerMessages.string(r, "id");
            List<String> violations = WorkerMessages.stringArray(r, "violations");
            if (r.members().get("failure") instanceof JsonArray) {
              OfeEvent.REPORT_PLUGIN_FAILED
                  .line()
                  .with("record", id)
                  .with("check", checkId(id, bySource.get(source)))
                  .with("exception", WorkerMessages.stringArray(r, "failure"))
                  .log();
            }
            codes.putIfAbsent(id, violations);
          }
        }
      } catch (TimeoutException e) {
        failed(source, "validate_timeout");
      } catch (ExecutionException e) {
        failed(source, "died_during_validate");
      } catch (MessageChannel.ProtocolException e) {
        failed(source, "invalid_answer");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
    List<RunnerMessages.Verdict> verdicts = new ArrayList<>();
    Set<String> sent = new java.util.HashSet<>();
    for (AssertionRecord record : records) {
      if (!sent.add(record.id())) {
        continue;
      }
      List<String> answered = codes.get(record.id());
      verdicts.add(
          new RunnerMessages.Verdict(
              record.id(),
              answered != null ? answered : List.of(OfeCode.DEFINITION_PLUGIN_FAILED.name())));
    }
    return verdicts;
  }

  private String checkId(String recordId, @Nullable List<AssertionRecord> records) {
    if (records != null) {
      for (AssertionRecord record : records) {
        if (record.id().equals(recordId)) {
          return registry.find(record.definition()).map(RegisteredCheck::id).orElse("?");
        }
      }
    }
    return "?";
  }

  // ---------------------------------------------------------------------------------- end

  /**
   * The start times of the workers that became ready, in the order they did.
   *
   * @return the starts
   */
  List<RunnerMessages.WorkerStart> starts() {
    synchronized (starts) {
      return List.copyOf(starts);
    }
  }

  /**
   * What a worker reported when it loaded its source.
   *
   * @param source the source
   * @return the problems, empty when it loaded; {@code null} if it never answered
   */
  @Nullable List<Problem> loadProblems(String source) {
    return loadProblems.get(source);
  }

  /** A worker that died or did not load: its open statements fail (AC-10), logged once. */
  private void failed(String source, String reason) {
    failures.putIfAbsent(source, reason);
    if (!WorkerMessages.VERIFY.equals(mode) && reported.add(source)) {
      OfeEvent.RUNNER_WORKER_FAILED.line().with("source", source).with("reason", reason).log();
    }
  }

  private void notReady(String source, String reason) {
    if (!WorkerMessages.VERIFY.equals(mode) && reported.add(source)) {
      OfeEvent.RUNNER_WORKER_NOT_READY.line().with("source", source).with("reason", reason).log();
    }
  }

  /** Stops every worker of the job and deletes their private directories (AC-2). */
  void stop() {
    stopAll(new ArrayList<>(workers.values()));
    JobVolume.delete(root);
  }

  private static void stopAll(List<WorkerProcess> stop) {
    List<Thread> threads = new ArrayList<>();
    for (WorkerProcess worker : stop) {
      threads.add(Thread.ofVirtual().start(worker::stop));
    }
    for (Thread thread : threads) {
      try {
        thread.join();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /** The pids of the job's workers (tests). */
  List<Long> pids() {
    return workers.values().stream().map(WorkerProcess::pid).toList();
  }

  static void createPrivate(Path directory) throws IOException {
    if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
      Files.createDirectories(
          directory,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } else {
      Files.createDirectories(directory);
    }
  }

  private static byte[] bytes(int n) {
    byte[] bytes = new byte[n];
    RANDOM.nextBytes(bytes);
    return bytes;
  }
}
