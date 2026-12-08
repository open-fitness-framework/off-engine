package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.runner.internal.Commands;

/**
 * What the check runner needs from its host (PROJ-20).
 *
 * <ul>
 *   <li>{@link #checkIsolation}: on Linux, whether the kernel stops processes from attaching to
 *       processes other than their descendants (Yama {@code ptrace_scope} 1 or higher, AC-21); if
 *       not, one WARN line {@code runner.isolation_degraded} and the runner runs anyway.
 *   <li>{@link #wipe}: deletes what a job left in the runner's writable locations, so that nothing
 *       written by a check survives into the next job (AC-6, AC-7).
 * </ul>
 */
public final class RunnerHost {

  /** The kernel setting of Yama. */
  public static final Path PTRACE_SCOPE = Path.of("/proc/sys/kernel/yama/ptrace_scope");

  /** The name of the host setting in logs and documentation. */
  public static final String SETTING = "kernel.yama.ptrace_scope";

  /** Shared memory locations a process of the runner's user could leave files in. */
  private static final List<Path> SHARED = List.of(Path.of("/dev/shm"), Path.of("/dev/mqueue"));

  private RunnerHost() {}

  /**
   * Checks the Yama setting and logs {@code runner.isolation_degraded} once if it is missing or
   * below 1. Does nothing on other systems than Linux.
   *
   * @return {@code true} if the memory isolation between workers is guaranteed by the host
   */
  public static boolean checkIsolation() {
    if (!Commands.isLinux()) {
      return true;
    }
    return checkIsolation(PTRACE_SCOPE);
  }

  /**
   * Checks the Yama setting in a given file (tests).
   *
   * @param file the {@code ptrace_scope} file
   * @return {@code true} if it exists and is 1 or higher
   */
  static boolean checkIsolation(Path file) {
    String value = scope(file);
    boolean ok = false;
    if (value != null) {
      try {
        ok = Integer.parseInt(value) >= 1;
      } catch (NumberFormatException e) {
        ok = false;
      }
    }
    if (!ok) {
      OfeEvent.RUNNER_ISOLATION_DEGRADED
          .line()
          .with("setting", SETTING)
          .with("value", value == null ? "missing (no Yama)" : value)
          .log();
    }
    return ok;
  }

  private static @Nullable String scope(Path file) {
    try {
      return Files.readString(file, StandardCharsets.US_ASCII).strip();
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /**
   * Deletes everything a job left in the runner's writable locations: every entry of the runner's
   * state directory except the ones named; and when the runner is the container's first process
   * (PID 1, the image's default, so the container's shared memory and IPC objects are all its own)
   * every entry of {@code /dev/shm} and {@code /dev/mqueue} that belongs to the runner's user and,
   * where {@code ipcrm} exists, every System V IPC object of that user.
   *
   * @param stateDirectory the runner's state directory ({@code run/} on the job volume)
   * @param keep the names in it that stay (the socket and the ready file)
   */
  public static void wipe(Path stateDirectory, Set<String> keep) {
    boolean shared = ProcessHandle.current().pid() == 1 && Commands.isLinux();
    wipe(
        stateDirectory,
        keep,
        shared ? SHARED : List.of(),
        shared ? Commands.onPath("ipcrm") : Optional.empty());
  }

  /**
   * As {@link #wipe(Path, Set)}, with given shared locations and {@code ipcrm} (tests).
   *
   * @param stateDirectory the runner's state directory
   * @param keep the names in it that stay
   * @param shared the shared locations whose entries of the user are deleted
   * @param ipcrm the {@code ipcrm} to run with {@code --all}, if any
   */
  static void wipe(Path stateDirectory, Set<String> keep, List<Path> shared, Optional<Path> ipcrm) {
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(stateDirectory)) {
      for (Path entry : entries) {
        if (!keep.contains(String.valueOf(entry.getFileName()))) {
          JobVolume.delete(entry);
        }
      }
    } catch (IOException e) {
      OfeEvent.JOBDIR_CLEANUP_FAILED.line().exception(e).log();
    }
    UserPrincipal self = owner(stateDirectory);
    for (Path location : shared) {
      if (self == null || !Files.isDirectory(location)) {
        continue;
      }
      try (DirectoryStream<Path> entries = Files.newDirectoryStream(location)) {
        for (Path entry : entries) {
          if (self.equals(owner(entry))) {
            JobVolume.delete(entry);
          }
        }
      } catch (IOException | RuntimeException e) {
        // not listable here: nothing of ours can be in it
      }
    }
    ipcrm.ifPresent(command -> {
      try {
        Process process =
            new ProcessBuilder(command.toString(), "--all")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      } catch (IOException e) {
        // no System V IPC to remove
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
  }

  private static @Nullable UserPrincipal owner(Path path) {
    try {
      return Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }
}
