package org.openfitnessframework.off.engine.runner.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * The processes of one external check and how they end (PROJ-11 AC-15, EC-3): the main process, its
 * descendants and, on Linux, every process of its session (the launcher starts the check in a new
 * session, so a daemon that its parent left behind is still found).
 */
public final class ProcessTree {

  /** The time between {@code SIGTERM} and {@code SIGKILL}. */
  public static final Duration GRACE = Duration.ofSeconds(5);

  private static final Path PROC = Path.of("/proc");
  private static final java.util.regex.Pattern SPLIT = java.util.regex.Pattern.compile(" ");
  private static final long POLL_MILLIS = 20;
  private static final Duration KILL_WAIT = Duration.ofSeconds(5);

  private final ProcessHandle main;
  private final long session;
  private final boolean linux;

  /**
   * The tree of a started process.
   *
   * @param main the main process (the session leader on Linux)
   * @param linux whether sessions are read from {@code /proc}
   */
  public ProcessTree(ProcessHandle main, boolean linux) {
    this.main = main;
    this.session = main.pid();
    this.linux = linux && Files.isDirectory(PROC);
  }

  /**
   * Every live process of the tree: the main process if alive, its descendants, and the processes
   * of its session.
   *
   * @return the processes by pid
   */
  public Map<Long, ProcessHandle> members() {
    Map<Long, ProcessHandle> members = new LinkedHashMap<>();
    if (main.isAlive()) {
      members.put(main.pid(), main);
    }
    main.descendants().filter(ProcessHandle::isAlive).forEach(p -> members.put(p.pid(), p));
    if (linux) {
      long self = ProcessHandle.current().pid();
      try (DirectoryStream<Path> entries = Files.newDirectoryStream(PROC)) {
        for (Path entry : entries) {
          String name = entry.getFileName().toString();
          if (name.isEmpty() || !name.chars().allMatch(Character::isDigit)) {
            continue;
          }
          long pid = Long.parseLong(name);
          if (pid == self || members.containsKey(pid)) {
            continue;
          }
          if (sessionOf(entry) == session) {
            ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .ifPresent(p -> members.put(pid, p));
          }
        }
      } catch (IOException | NumberFormatException e) {
        // the descendants found above are still ended
      }
    }
    return members;
  }

  /** The session id from {@code /proc/<pid>/stat}, or -1. */
  static long sessionOf(Path procEntry) {
    try {
      String stat = Files.readString(procEntry.resolve("stat"), StandardCharsets.UTF_8);
      int close = stat.lastIndexOf(')');
      if (close < 0) {
        return -1;
      }
      String[] fields = SPLIT.split(stat.substring(close + 2), -1);
      // state ppid pgrp session …
      return fields.length > 3 ? Long.parseLong(fields[3]) : -1;
    } catch (IOException | RuntimeException e) {
      return -1;
    }
  }

  /**
   * Ends the tree: {@code SIGTERM} to every member, {@code SIGKILL} to whatever is left after the
   * grace period, and waits until no member is alive any more (bounded).
   *
   * @param grace the time between the signals
   * @return whether any process was still alive when this method was called
   */
  public boolean end(Duration grace) {
    Map<Long, ProcessHandle> members = members();
    if (members.isEmpty()) {
      return false;
    }
    members.values().forEach(ProcessHandle::destroy);
    long until = System.nanoTime() + grace.toNanos();
    while (System.nanoTime() < until) {
      // new children of a dying process are found and asked to stop as well
      Map<Long, ProcessHandle> left = members();
      if (left.isEmpty()) {
        return true;
      }
      left.values()
          .forEach(p -> {
            if (!members.containsKey(p.pid())) {
              members.put(p.pid(), p);
              p.destroy();
            }
          });
      sleep();
    }
    long killUntil = System.nanoTime() + KILL_WAIT.toNanos();
    Map<Long, ProcessHandle> left = members();
    while (!left.isEmpty() && System.nanoTime() < killUntil) {
      left.values().forEach(ProcessHandle::destroyForcibly);
      sleep();
      left = members();
    }
    return true;
  }

  /**
   * Waits for the main process to exit.
   *
   * @param process the process
   * @param timeout the longest wait
   * @return its exit code, or empty if it is still running
   */
  static Optional<Integer> waitFor(Process process, Duration timeout) {
    try {
      if (process.waitFor(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
        return Optional.of(process.exitValue());
      }
      return Optional.empty();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  private static void sleep() {
    try {
      Thread.sleep(POLL_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
