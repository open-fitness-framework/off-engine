package org.openfitnessframework.off.engine.runner.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.runner.ExternalCheck;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.LaunchSettings;
import org.openfitnessframework.off.engine.spi.CheckContext;

/**
 * Starts one external check process for one statement under every control of protocol v1 (PROJ-11
 * AC-2 to AC-6, AC-9, AC-13 to AC-16, EC-1 to EC-3) or v2 (PROJ-24), one launcher for both.
 *
 * <ul>
 *   <li>For a v2 check with {@code artifactParameters}, the matched artifacts are resolved through
 *       the statement's artifact access and copied read-only into the private directory before the
 *       process starts ({@link ArtifactCopies}); if a copy cannot be created, the process does not
 *       start and the outcome is a failure ({@code CHECK_FAILED}, PROJ-24 AC-9).
 *   <li>The command runs as an argument list, never through a shell. On Linux it is wrapped in
 *       {@code setsid} (a new session, so that the whole tree can be found) and {@code prlimit}
 *       (address space, CPU seconds, file size, processes), both given as argument lists too.
 *   <li>The environment is exactly {@code PATH}, {@code LANG}, {@code TZ}, {@code HOME} and {@code
 *       TMPDIR}; working directory, {@code HOME} and {@code TMPDIR} are the private directory,
 *       deleted afterwards. The JDK closes every other descriptor in the child.
 *   <li>The request is written on its own thread and stdin closed; stdout is read up to 1 MiB
 *       (more: the tree is killed, invalid output); stderr up to 64 KiB goes to the log, the rest
 *       is drained.
 *   <li>At the deadline every process of the tree gets {@code SIGTERM}, after 5 seconds {@code
 *       SIGKILL}; after a normal exit whatever is left of the tree is ended the same way.
 * </ul>
 */
public final class Launcher {

  /** The largest part of stderr that goes to the log: 64 KiB. */
  public static final int MAX_STDERR_BYTES = 64 << 10;

  private static final Duration READER_WAIT = Duration.ofSeconds(2);
  private static final AtomicBoolean WARNED = new AtomicBoolean();

  private Launcher() {}

  /**
   * Runs the check.
   *
   * @param check the check
   * @param context the statement's input
   * @param timeout how long the process may run
   * @param privateDirectory a directory that does not exist yet
   * @return what happened
   */
  public static LaunchOutcome launch(
      ExternalCheck check, CheckContext context, Duration timeout, Path privateDirectory) {
    return launch(check, context, timeout, privateDirectory, ArtifactCopies.FILES);
  }

  static LaunchOutcome launch(
      ExternalCheck check,
      CheckContext context,
      Duration timeout,
      Path privateDirectory,
      ArtifactCopies.CopyWriter copies) {
    boolean linux = Commands.isLinux();
    if (!linux && WARNED.compareAndSet(false, true)) {
      OfeEvent.EXTERNAL_CHECK_LIMITS_UNAVAILABLE.log();
    }
    Path home = privateDirectory.toAbsolutePath();
    try {
      createPrivate(home);
    } catch (IOException e) {
      return new LaunchOutcome.Failed(
          "private directory not created (" + e.getClass().getSimpleName() + ")");
    }
    try {
      List<ArtifactCopies.Entry> artifacts = null;
      if (!check.artifactParameters().isEmpty()) {
        try {
          artifacts =
              ArtifactCopies.prepare(
                  home,
                  ArtifactPointers.of(check.artifactParameters()),
                  context.parameters(),
                  context.artifacts(),
                  copies);
        } catch (IOException | RuntimeException e) {
          OfeEvent.EXTERNAL_CHECK_ARTIFACT_COPY_FAILED
              .line()
              .with("check", check.id())
              .exception(e)
              .log();
          return new LaunchOutcome.Failed(
              "artifact copy not created (" + e.getClass().getSimpleName() + ")");
        }
      }
      return run(check, context, timeout, home, linux, artifacts);
    } finally {
      deleteTree(home);
    }
  }

  private static LaunchOutcome run(
      ExternalCheck check,
      CheckContext context,
      Duration timeout,
      Path home,
      boolean linux,
      @org.jspecify.annotations.Nullable List<ArtifactCopies.Entry> artifacts) {
    byte[] request = Requests.bytes(check, context, artifacts);
    List<String> command = commandLine(check, timeout, linux);
    ProcessBuilder builder = new ProcessBuilder(command).directory(home.toFile());
    Map<String, String> environment = builder.environment();
    environment.clear();
    environment.put("PATH", Commands.PATH);
    environment.put("LANG", "C.UTF-8");
    environment.put("TZ", "UTC");
    environment.put("HOME", home.toString());
    environment.put("TMPDIR", home.toString());
    Process process;
    try {
      process = builder.start();
    } catch (IOException | RuntimeException e) {
      return new LaunchOutcome.Failed("not started (" + e.getClass().getSimpleName() + ")");
    }
    ProcessTree tree = new ProcessTree(process.toHandle(), linux);
    CompletableFuture<Void> overflow = new CompletableFuture<>();
    Thread writer = daemon("ofe-external-stdin", () -> write(process.getOutputStream(), request));
    StreamReader stdout =
        new StreamReader(
            process.getInputStream(), Responses.MAX_BYTES, () -> overflow.complete(null));
    StreamReader stderr = new StreamReader(process.getErrorStream(), MAX_STDERR_BYTES, null);
    Thread stdoutThread = daemon("ofe-external-stdout", stdout);
    Thread stderrThread = daemon("ofe-external-stderr", stderr);
    writer.start();
    stdoutThread.start();
    stderrThread.start();

    boolean timedOut = false;
    try {
      CompletableFuture.anyOf(process.onExit(), overflow)
          .get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      timedOut = true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      timedOut = true;
    } catch (ExecutionException e) {
      // onExit and overflow never complete exceptionally
    }
    boolean overflowed = overflow.isDone();
    // ends the check at its deadline or after overflow, and daemons it left behind (EC-3)
    tree.end(ProcessTree.GRACE);
    join(stdoutThread);
    join(stderrThread);
    closeQuietly(process.getInputStream());
    closeQuietly(process.getErrorStream());
    writer.interrupt();
    logStderr(check, stderr);

    if (overflowed) {
      OfeEvent.EXTERNAL_CHECK_OUTPUT_TOO_LARGE.line().with("check", check.id()).log();
      return new LaunchOutcome.OutputInvalid(
          List.of(org.openfitnessframework.off.core.ViolationCode.RESOURCE_LIMIT.name()));
    }
    if (timedOut) {
      return new LaunchOutcome.TimedOut();
    }
    int exit;
    try {
      exit = process.waitFor();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new LaunchOutcome.Failed("interrupted");
    }
    if (exit != 0) {
      return new LaunchOutcome.Failed("exit code " + exit);
    }
    return Responses.read(stdout.bytes(), check.protocol().id());
  }

  /** The argument list: on Linux wrapped in setsid and prlimit. */
  static List<String> commandLine(ExternalCheck check, Duration timeout, boolean linux) {
    List<String> command = new ArrayList<>();
    if (linux) {
      LaunchSettings settings = check.settings();
      long cpuSeconds = Math.max(1, (timeout.toMillis() + 999) / 1000);
      Limits hard = Limits.current();
      long processes = Limits.tasksOfCurrentUser() + settings.maxProcesses();
      command.add(Commands.onPath("setsid").map(Path::toString).orElse("setsid"));
      command.add(Commands.onPath("prlimit").map(Path::toString).orElse("prlimit"));
      command.add("--as=" + cap(settings.maxMemoryBytes(), hard.addressSpace()));
      command.add("--cpu=" + cap(cpuSeconds, hard.cpuSeconds()));
      command.add("--fsize=" + cap(settings.maxFileBytes(), hard.fileSize()));
      command.add("--nproc=" + cap(processes, hard.processes()));
      command.add("--");
    }
    command.addAll(check.command());
    return command;
  }

  private static long cap(long wanted, OptionalLong hard) {
    return hard.isPresent() ? Math.min(wanted, hard.getAsLong()) : wanted;
  }

  private static void createPrivate(Path home) throws IOException {
    if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
      Files.createDirectory(
          home, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } else {
      Files.createDirectory(home);
    }
  }

  /** Deletes the private directory with everything in it, best effort. */
  static void deleteTree(Path root) {
    if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    makeWritable(root);
    try (Stream<Path> paths = Files.walk(root)) {
      List<Path> all = paths.sorted(Comparator.reverseOrder()).toList();
      for (Path path : all) {
        try {
          Files.deleteIfExists(path);
        } catch (IOException e) {
          // left for the deletion of the job directory
        }
      }
    } catch (IOException | RuntimeException e) {
      OfeEvent.EXTERNAL_CHECK_CLEANUP_FAILED.line().exception(e).log();
    }
  }

  /** Gives the owner access to every directory a check may have locked. */
  private static void makeWritable(Path directory) {
    if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    directory.toFile().setWritable(true, true);
    directory.toFile().setReadable(true, true);
    directory.toFile().setExecutable(true, true);
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
      for (Path entry : entries) {
        makeWritable(entry);
      }
    } catch (IOException e) {
      // best effort
    }
  }

  private static void write(OutputStream stdin, byte[] request) {
    try (OutputStream out = stdin) {
      out.write(request);
    } catch (IOException e) {
      // the check closed stdin or ended; its exit code decides
    }
  }

  private static void logStderr(ExternalCheck check, StreamReader stderr) {
    byte[] bytes = stderr.bytes();
    if (bytes.length == 0) {
      return;
    }
    OfeEvent.EXTERNAL_CHECK_STDERR
        .line()
        .with("check", check.id())
        .with("bytes", stderr.total())
        .with("loggedBytes", bytes.length)
        .with("stderr", escape(new String(bytes, StandardCharsets.UTF_8)))
        .log();
  }

  /** Escapes line breaks and other control characters, so a check cannot forge log lines. */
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

  private static Thread daemon(String name, Runnable runnable) {
    Thread thread = new Thread(LogContext.wrap(runnable), name);
    thread.setDaemon(true);
    return thread;
  }

  private static void join(Thread thread) {
    try {
      thread.join(READER_WAIT.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void closeQuietly(InputStream stream) {
    try {
      stream.close();
    } catch (IOException e) {
      // nothing to keep
    }
  }

  /** Reads a stream up to a limit and drains the rest. */
  static final class StreamReader implements Runnable {
    private final InputStream in;
    private final int limit;
    private final @org.jspecify.annotations.Nullable Runnable onOverflow;
    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
    private long total;

    StreamReader(
        InputStream in, int limit, @org.jspecify.annotations.Nullable Runnable onOverflow) {
      this.in = in;
      this.limit = limit;
      this.onOverflow = onOverflow;
    }

    @Override
    public void run() {
      byte[] buffer = new byte[8192];
      try {
        int n;
        while ((n = in.read(buffer)) >= 0) {
          synchronized (this) {
            int room = (int) Math.max(0, Math.min(n, (long) limit - kept.size()));
            kept.write(buffer, 0, room);
            total += n;
            if (total > limit && onOverflow != null) {
              onOverflow.run();
              return;
            }
          }
        }
      } catch (IOException e) {
        // the stream was closed after the tree ended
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
