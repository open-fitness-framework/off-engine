package org.openfitnessframework.off.engine.runner.worker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.runner.internal.Commands;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.ProcessTree;

/**
 * The runner's side of one worker process (PROJ-20): starts it, owns its authenticated connection
 * once the job accepted it, matches answers to open requests, notices its death and ends it with
 * every process it started.
 *
 * <p>The worker runs {@code java} with the runner's own class path, at most {@code
 * checkWorkerMaxHeap} heap, without the JVM attach mechanism and perf data files, as the leader of
 * a new session on Linux ({@code setsid}), with its private directory as working directory, {@code
 * HOME}, {@code TMPDIR} and {@code java.io.tmpdir}, and an environment of exactly {@code PATH},
 * {@code LANG}, {@code TZ}, {@code HOME} and {@code TMPDIR}. Its standard output is discarded; its
 * standard input carries the startup line and is closed; up to 64 KiB of its standard error go to
 * the log ({@code runner.worker_stderr}), escaped.
 */
final class WorkerProcess {

  /** The largest part of stderr that goes to the log: 64 KiB (AC-14). */
  static final int MAX_STDERR_BYTES = 64 << 10;

  private final String source;
  private final Path home;
  private final Process process;
  private final ProcessTree tree;
  private final long startedNanos;
  private final StderrReader stderr;
  private final Thread stderrThread;
  private final Map<String, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
  private final CompletableFuture<JsonObject> loaded = new CompletableFuture<>();
  private final CompletableFuture<String> gone = new CompletableFuture<>();
  private final AtomicLong ids = new AtomicLong();
  private final AtomicBoolean stopped = new AtomicBoolean();
  private volatile @Nullable MessageChannel channel;

  private WorkerProcess(String source, Path home, Process process, long startedNanos) {
    this.source = source;
    this.home = home;
    this.process = process;
    this.startedNanos = startedNanos;
    this.tree = new ProcessTree(process.toHandle(), Commands.isLinux());
    this.stderr = new StderrReader(process.getErrorStream());
    this.stderrThread = Thread.ofPlatform().daemon().name("ofe-worker-stderr").start(stderr);
    CompletableFuture<Void> unused = process.onExit().thenRun(() -> gone.complete("exited"));
  }

  /**
   * Starts a worker.
   *
   * @param settings how workers are started
   * @param source the source it runs, for the log ({@code built-in} or {@code plug-in <file>})
   * @param home its private directory (exists, {@code 0700})
   * @param startup the startup line
   * @return the started worker
   * @throws IOException if the process cannot be started
   */
  static WorkerProcess start(WorkerSettings settings, String source, Path home, JsonObject startup)
      throws IOException {
    List<String> command = commandLine(settings, home);
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(home.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD);
    Map<String, String> environment = builder.environment();
    environment.clear();
    environment.put("PATH", Commands.PATH);
    environment.put("LANG", "C.UTF-8");
    environment.put("TZ", "UTC");
    environment.put("HOME", home.toString());
    environment.put("TMPDIR", home.toString());
    long started = System.nanoTime();
    Process process = builder.start();
    WorkerProcess worker = new WorkerProcess(source, home, process, started);
    Validation<byte[]> line = Jcs.write(startup);
    try (OutputStream stdin = process.getOutputStream()) {
      stdin.write(line.isValid() ? line.value() : new byte[0]);
      stdin.write('\n');
    } catch (IOException e) {
      // the worker died at once; its exit is noticed
    }
    return worker;
  }

  /** The command line of a worker. */
  static List<String> commandLine(WorkerSettings settings, Path home) {
    List<String> command = new ArrayList<>();
    if (Commands.isLinux()) {
      command.add(Commands.onPath("setsid").map(Path::toString).orElse("setsid"));
    }
    command.add(settings.java().toString());
    command.add("-Xmx" + settings.maxHeapBytes());
    command.add("-XX:+UseSerialGC");
    command.add("-XX:TieredStopAtLevel=1");
    command.add("-Xss1m");
    command.add("-XX:+DisableAttachMechanism");
    command.add("-XX:-UsePerfData");
    command.add("-XX:+ExitOnOutOfMemoryError");
    command.add("-Djava.io.tmpdir=" + home);
    command.add("-Duser.home=" + home);
    command.add("-Dslf4j.provider=org.slf4j.helpers.NOP_FallbackServiceProvider");
    command.add("-Dslf4j.internal.verbosity=WARN");
    command.addAll(settings.jvmOptions());
    command.add("-cp");
    command.add(settings.classPath());
    command.add(settings.mainClass());
    return command;
  }

  String source() {
    return source;
  }

  Path home() {
    return home;
  }

  long pid() {
    return process.pid();
  }

  /** How long ago the process was started. */
  Duration age() {
    return Duration.ofNanos(System.nanoTime() - startedNanos);
  }

  /** Completes with a reason once the process exited or its connection ended. */
  CompletableFuture<String> gone() {
    return gone;
  }

  /** Completes with the worker's {@code loaded} answer. */
  CompletableFuture<JsonObject> loaded() {
    return loaded;
  }

  boolean isGone() {
    return gone.isDone();
  }

  /**
   * Takes over the worker's authenticated connection and starts reading its answers.
   *
   * @param connection the connection whose {@code hello} carried this worker's token
   */
  void attach(MessageChannel connection) {
    channel = connection;
    Thread.ofPlatform()
        .daemon()
        .name("ofe-worker-reader")
        .start(LogContext.wrap(() -> read(connection)));
  }

  private void read(MessageChannel connection) {
    try {
      while (true) {
        JsonObject message = connection.read();
        String type = WorkerMessages.type(message);
        if (type.equals(WorkerMessages.LOADED)) {
          loaded.complete(message);
          continue;
        }
        if (!type.equals(WorkerMessages.RESULT) && !type.equals(WorkerMessages.VALIDATED)) {
          throw new MessageChannel.ProtocolException("unexpected message type from a worker");
        }
        // only an answer to an open request of this worker is accepted (AC-8)
        CompletableFuture<JsonObject> waiting =
            pending.remove(WorkerMessages.string(message, "id"));
        if (waiting != null) {
          waiting.complete(message);
        }
      }
    } catch (IOException | RuntimeException e) {
      connection.close();
      gone.complete("disconnected");
      IOException lost = new IOException("the worker is gone");
      loaded.completeExceptionally(lost);
      pending.values().forEach(f -> f.completeExceptionally(lost));
      pending.clear();
    }
  }

  /**
   * Sends {@code load}.
   *
   * @param members the members of the message
   * @throws IOException if it cannot be sent
   */
  void load(Map<String, JsonValue> members) throws IOException {
    Objects.requireNonNull(channel, "channel")
        .send(WorkerMessages.message(WorkerMessages.LOAD, members));
  }

  /**
   * Sends a request and returns its answer.
   *
   * @param type {@code execute} or {@code validate}
   * @param members the members besides {@code type} and {@code id}
   * @return the request id and the future answer; it completes exceptionally when the worker goes
   */
  Request request(String type, Map<String, JsonValue> members) {
    String id = Long.toString(ids.incrementAndGet());
    CompletableFuture<JsonObject> answer = new CompletableFuture<>();
    MessageChannel ch = channel;
    if (ch == null || gone.isDone()) {
      answer.completeExceptionally(new IOException("the worker is gone"));
      return new Request(id, answer);
    }
    pending.put(id, answer);
    Map<String, JsonValue> m = new java.util.LinkedHashMap<>();
    m.put("id", new JsonString(id));
    m.putAll(members);
    try {
      ch.send(WorkerMessages.message(type, m));
    } catch (IOException e) {
      pending.remove(id);
      answer.completeExceptionally(e);
    }
    if (gone.isDone() && pending.remove(id) != null) {
      answer.completeExceptionally(new IOException("the worker is gone"));
    }
    return new Request(id, answer);
  }

  /**
   * Tells the worker to abandon a statement (its deadline passed); a late answer is dropped.
   *
   * @param id the request id
   */
  void cancel(String id) {
    pending.remove(id);
    MessageChannel ch = channel;
    if (ch == null) {
      return;
    }
    Map<String, JsonValue> m = new java.util.LinkedHashMap<>();
    m.put("id", new JsonString(id));
    try {
      ch.send(WorkerMessages.message(WorkerMessages.CANCEL, m));
    } catch (IOException e) {
      // the worker is gone; nothing to abandon
    }
  }

  /**
   * Ends the worker: closes its connection, ends its whole process tree (SIGTERM, SIGKILL after 5
   * seconds) and logs its standard error once. Its private directory is deleted by the job.
   */
  void stop() {
    if (!stopped.compareAndSet(false, true)) {
      return;
    }
    MessageChannel ch = channel;
    if (ch != null) {
      ch.close();
    }
    if (process.isAlive()) {
      try {
        // a cooperative worker ends at once when its connection closes
        process.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    tree.end(ProcessTree.GRACE);
    try {
      stderrThread.join(Duration.ofSeconds(2));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    closeQuietly(process.getErrorStream());
    logStderr();
  }

  private void logStderr() {
    byte[] bytes = stderr.bytes();
    if (bytes.length == 0) {
      return;
    }
    OfeEvent.RUNNER_WORKER_STDERR
        .line()
        .with("source", source)
        .with("bytes", stderr.total())
        .with("loggedBytes", bytes.length)
        .with("stderr", escape(new String(bytes, StandardCharsets.UTF_8)))
        .log();
  }

  /** Escapes line breaks and other control characters, so a worker cannot forge log lines. */
  static String escape(String text) {
    StringBuilder escaped = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '\n' -> escaped.append("\\n");
        case '\r' -> escaped.append("\\r");
        case '\t' -> escaped.append("\\t");
        case '\\' -> escaped.append("\\\\");
        default -> {
          if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
            escaped.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
          } else {
            escaped.append(c);
          }
        }
      }
    }
    return escaped.toString();
  }

  private static void closeQuietly(InputStream stream) {
    try {
      stream.close();
    } catch (IOException e) {
      // nothing to keep
    }
  }

  /**
   * An open request.
   *
   * @param id the request id
   * @param answer the answer
   */
  record Request(String id, CompletableFuture<JsonObject> answer) {}

  /** Reads stderr up to 64 KiB and drains the rest (EC-4). */
  private static final class StderrReader implements Runnable {
    private final InputStream in;
    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
    private long total;

    StderrReader(InputStream in) {
      this.in = in;
    }

    @Override
    public void run() {
      byte[] buffer = new byte[8192];
      try {
        int n;
        while ((n = in.read(buffer)) >= 0) {
          synchronized (this) {
            int room = (int) Math.max(0, Math.min(n, (long) MAX_STDERR_BYTES - kept.size()));
            kept.write(buffer, 0, room);
            total += n;
          }
        }
      } catch (IOException e) {
        // closed after the worker ended
      }
    }

    synchronized byte[] bytes() {
      return kept.toByteArray();
    }

    synchronized long total() {
      return total;
    }
  }
}
