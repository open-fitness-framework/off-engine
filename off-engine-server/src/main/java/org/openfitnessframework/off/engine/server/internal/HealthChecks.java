package org.openfitnessframework.off.engine.server.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the health components (PROJ-3) for {@code /readyz} (critical ones only) and {@code /health}
 * (all of them).
 *
 * <ul>
 *   <li>The components run in parallel; each one counts as down with the error {@value
 *       #TIMEOUT_ERROR} when it has not answered {@link #TIMEOUT} after the request started (AC-9).
 *   <li>A result is reused for {@link #CACHE_FOR}, and a check that is running is shared by every
 *       request that comes meanwhile, so a component is never checked several times in parallel
 *       (EC-3). A check that hangs keeps running in the background and is waited for again instead
 *       of being started a second time.
 *   <li>A change between up and down is logged with the component's name and its fixed error text.
 * </ul>
 */
public final class HealthChecks {

  /** How long a component may take before it counts as down. */
  public static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** How long a result is reused. */
  public static final Duration CACHE_FOR = Duration.ofSeconds(2);

  /** The error of a component that did not answer in time. */
  public static final String TIMEOUT_ERROR = "timeout";

  /** The error of a check that threw. */
  public static final String FAILED_ERROR = "check failed";

  private static final Logger LOG = LoggerFactory.getLogger(HealthChecks.class);

  /** The overall status of {@code /health}. */
  public enum Status {
    /** Every component is up. */
    UP("up"),
    /** Only non-critical components are down. */
    DEGRADED("degraded"),
    /** A critical component is down. */
    DOWN("down");

    private final String text;

    Status(String text) {
      this.text = text;
    }

    /**
     * The status as written in {@code /health}.
     *
     * @return {@code up}, {@code degraded} or {@code down}
     */
    public String text() {
      return text;
    }
  }

  /**
   * The result of one component.
   *
   * @param name the component
   * @param critical whether it is critical
   * @param up whether it is up
   * @param latencyMs how long the check took, in milliseconds (when up)
   * @param error the fixed error text (when down)
   */
  public record Result(
      String name, boolean critical, boolean up, long latencyMs, @Nullable String error) {}

  private final List<Entry> entries;
  private final Duration timeout;
  private final Duration cacheFor;

  /**
   * Creates the checks with {@link #TIMEOUT} and {@link #CACHE_FOR}.
   *
   * @param components the configured components, in the order they are reported
   */
  public HealthChecks(List<HealthComponent> components) {
    this(components, TIMEOUT, CACHE_FOR);
  }

  /**
   * Creates the checks (for tests).
   *
   * @param components the configured components
   * @param timeout how long a component may take
   * @param cacheFor how long a result is reused
   */
  public HealthChecks(List<HealthComponent> components, Duration timeout, Duration cacheFor) {
    this.entries = components.stream().map(Entry::new).toList();
    this.timeout = Objects.requireNonNull(timeout, "timeout");
    this.cacheFor = Objects.requireNonNull(cacheFor, "cacheFor");
  }

  /**
   * Checks the components; returns at most {@code timeout} after the call (plus scheduling).
   *
   * @param criticalOnly {@code true} for {@code /readyz}: only the critical components
   * @return one result per checked component, in the configured order
   */
  public List<Result> check(boolean criticalOnly) {
    long deadline = System.nanoTime() + timeout.toNanos();
    List<Entry> selected =
        entries.stream().filter(e -> !criticalOnly || e.component.critical()).toList();
    List<CompletableFuture<Result>> running = new ArrayList<>();
    for (Entry entry : selected) {
      running.add(entry.current());
    }
    List<Result> results = new ArrayList<>();
    for (int i = 0; i < selected.size(); i++) {
      Entry entry = selected.get(i);
      long left = Math.max(0, deadline - System.nanoTime());
      Result result;
      try {
        result = running.get(i).get(left, TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        result = entry.timedOut();
      } catch (ExecutionException e) {
        result = entry.down(FAILED_ERROR);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        result = entry.down(TIMEOUT_ERROR);
      }
      results.add(result);
    }
    return results;
  }

  /**
   * The overall status of results.
   *
   * @param results the results
   * @return {@link Status#DOWN} if a critical component is down, {@link Status#DEGRADED} if only
   *     non-critical ones are, otherwise {@link Status#UP}
   */
  public static Status status(List<Result> results) {
    Status status = Status.UP;
    for (Result result : results) {
      if (!result.up()) {
        if (result.critical()) {
          return Status.DOWN;
        }
        status = Status.DEGRADED;
      }
    }
    return status;
  }

  /** One component with its cached result and its running check. */
  private final class Entry {

    final HealthComponent component;
    private @Nullable Result last;
    private long lastAt;
    private @Nullable CompletableFuture<Result> running;
    private @Nullable Boolean reportedUp;

    Entry(HealthComponent component) {
      this.component = component;
    }

    synchronized CompletableFuture<Result> current() {
      Result cached = last;
      if (cached != null && System.nanoTime() - lastAt < cacheFor.toNanos()) {
        return CompletableFuture.completedFuture(cached);
      }
      CompletableFuture<Result> inFlight = running;
      if (inFlight != null) {
        return inFlight;
      }
      CompletableFuture<Result> future = new CompletableFuture<>();
      running = future;
      Thread.ofVirtual().name("ofe-health-" + component.name()).start(() -> run(future));
      return future;
    }

    private void run(CompletableFuture<Result> future) {
      long started = System.nanoTime();
      String error = FAILED_ERROR;
      try {
        error = component.check().run();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (Exception e) {
        LOG.warn(
            "health.check_failed: component {} ({})", component.name(), e.getClass().getName());
      } finally {
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        Result result =
            new Result(component.name(), component.critical(), error == null, millis, error);
        synchronized (this) {
          record(result);
          running = null;
        }
        future.complete(result);
      }
    }

    synchronized Result timedOut() {
      Result result = new Result(component.name(), component.critical(), false, 0, TIMEOUT_ERROR);
      // A later request within the cache time gets the timeout too, without waiting again.
      record(result);
      return result;
    }

    synchronized Result down(String error) {
      return new Result(component.name(), component.critical(), false, 0, error);
    }

    private void record(Result result) {
      last = result;
      lastAt = System.nanoTime();
      Boolean before = reportedUp;
      if (before == null || before != result.up()) {
        reportedUp = result.up();
        if (result.up()) {
          if (before != null) {
            LOG.info("health.up: component {} is up again", component.name());
          }
        } else {
          LOG.warn(
              "health.down: component {} is down ({}){}",
              component.name(),
              result.error(),
              component.critical() ? ", /readyz answers 503" : ", not critical");
        }
      }
    }
  }
}
