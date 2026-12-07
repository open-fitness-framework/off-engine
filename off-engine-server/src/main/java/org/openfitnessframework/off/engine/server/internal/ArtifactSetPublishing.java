package org.openfitnessframework.off.engine.server.internal;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.ArtifactPublication;
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.Publisher;

/**
 * Publishes the OFE's own artifact set once per start of {@code serve}, in the background (PROJ-18
 * AC-7 to AC-9): one daemon thread, transient failures repeated until {@code ofc.retryFor} after
 * startup, collisions and permanent failures left for the next start. Nothing waits for it.
 */
public final class ArtifactSetPublishing implements AutoCloseable {

  /** The state of the set as shown in {@code /health}. */
  public enum Status {
    /** Not finished yet (also while waiting for a retry). */
    PENDING("pending"),
    /** Every artifact is held or stored. */
    PUBLISHED("published"),
    /** A collision, a permanent failure, or the retry period passed. */
    FAILED("failed");

    private final String text;

    Status(String text) {
      this.text = text;
    }

    /**
     * The status as shown.
     *
     * @return {@code pending}, {@code published} or {@code failed}
     */
    public String text() {
      return text;
    }
  }

  /**
   * The state.
   *
   * @param status the status
   * @param code the failure code, or {@code null}
   * @param collisions the colliding ids (only for a collision)
   */
  public record State(Status status, @Nullable String code, List<String> collisions) {
    /** Copies the ids. */
    public State {
      Objects.requireNonNull(status, "status");
      collisions = List.copyOf(collisions);
    }
  }

  private final Publisher publisher;
  private final ArtifactSet set;
  private final Clock clock;
  private volatile State state = new State(Status.PENDING, null, List.of());
  private @Nullable Thread thread;

  /**
   * Creates the publishing; {@link #start()} begins it.
   *
   * @param publisher the publisher (shared with report publishing, not closed here)
   * @param set the artifact set
   * @param clock the clock
   */
  public ArtifactSetPublishing(Publisher publisher, ArtifactSet set, Clock clock) {
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.set = Objects.requireNonNull(set, "set");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** Starts publishing in the background; the retry period counts from now. */
  public synchronized void start() {
    if (thread != null) {
      return;
    }
    ArtifactPublication publication =
        new ArtifactPublication(
            publisher, set, clock.instant().plus(publisher.settings().retryFor()), clock);
    Thread t =
        Thread.ofPlatform()
            .name("ofe-artifacts")
            .daemon(true)
            .unstarted(() -> {
              try {
                run(publication);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              } catch (RuntimeException e) {
                OfeEvent.ARTIFACTS_FAILED.line().with("code", "INTERNAL_ERROR").log();
                state = new State(Status.FAILED, "INTERNAL_ERROR", List.of());
              }
            });
    thread = t;
    t.start();
  }

  private void run(ArtifactPublication publication) throws InterruptedException {
    ArtifactPublication.Step step = publication.step();
    while (step instanceof ArtifactPublication.Retry retry) {
      Thread.sleep(Math.max(1, retry.delay().toMillis()));
      step = publication.step();
    }
    ArtifactPublication.Outcome outcome = ((ArtifactPublication.Done) step).outcome();
    state =
        outcome.status() == ArtifactPublication.Status.PUBLISHED
            ? new State(Status.PUBLISHED, null, List.of())
            : new State(Status.FAILED, outcome.code(), outcome.collisions());
  }

  /**
   * The current state.
   *
   * @return the state
   */
  public State state() {
    return state;
  }

  /**
   * The {@code artifacts} member of the {@code ofc} health entry.
   *
   * @return {@code status}, and on {@code failed} {@code code} and maybe {@code collisions}
   */
  public Map<String, Object> healthMember() {
    State s = state;
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("status", s.status().text());
    if (s.code() != null) {
      out.put("code", s.code());
    }
    if (!s.collisions().isEmpty()) {
      out.put("collisions", s.collisions());
    }
    return out;
  }

  /** Stops publishing; an unfinished set is tried again at the next start. */
  @Override
  public synchronized void close() {
    Thread t = thread;
    if (t != null) {
      t.interrupt();
    }
  }
}
