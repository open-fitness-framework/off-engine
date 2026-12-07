package org.openfitnessframework.off.engine.publish;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.OfeEvent;

/**
 * Publishing the OFE's artifact set, repeated after transient failures until a deadline (PROJ-18
 * AC-3 to AC-8). Each {@link #step()} makes one whole attempt (lookup and upload) and says whether
 * to stop or when to try again; the caller does the waiting. Writes {@code artifacts.published},
 * {@code artifacts.retrying}, {@code artifacts.collision} and {@code artifacts.failed}; never a
 * token or a document's content.
 */
public final class ArtifactPublication {

  /** The message of {@code artifacts.collision} without a check configuration among the ids. */
  public static final String COLLISION_MESSAGE =
      "the OFC holds other documents under these ids; nothing of the artifact set was sent";

  /** The message of {@code artifacts.collision} when the check configuration's id collides. */
  public static final String CONFIGURATION_COLLISION_MESSAGE =
      COLLISION_MESSAGE
          + "; a changed check configuration needs a new id (the id in the check configuration"
          + " file)";

  /** How a publication of the set ended. */
  public enum Status {
    /** Every artifact is held or stored. */
    PUBLISHED,
    /** A collision or a permanent refusal. */
    REFUSED,
    /** Transient failures until the deadline. */
    UNAVAILABLE
  }

  /**
   * The end of the publication.
   *
   * @param status published, refused or unavailable
   * @param code the failure code, or {@code null} when published
   * @param artifacts every artifact with its result in the last attempt
   * @param collisions the colliding ids
   * @param message the message for a collision, or {@code null}
   */
  public record Outcome(
      Status status,
      @Nullable String code,
      List<Publisher.ArtifactPart> artifacts,
      List<String> collisions,
      @Nullable String message) {
    /** Copies the lists. */
    public Outcome {
      Objects.requireNonNull(status, "status");
      artifacts = List.copyOf(artifacts);
      collisions = List.copyOf(collisions);
    }
  }

  /** The result of one step. */
  public sealed interface Step permits Done, Retry {}

  /**
   * The publication has ended.
   *
   * @param outcome how it ended
   */
  public record Done(Outcome outcome) implements Step {}

  /**
   * Try again after a wait.
   *
   * @param delay the wait
   * @param code the code of the transient failure
   */
  public record Retry(Duration delay, String code) implements Step {}

  private final Publisher publisher;
  private final ArtifactSet set;
  private final Instant deadline;
  private final Clock clock;
  private int attempts;
  private @Nullable Instant started;

  /**
   * Creates the publication.
   *
   * @param publisher the publisher
   * @param set the artifact set
   * @param deadline the end of the retry period; the first step always makes an attempt
   * @param clock the clock
   */
  public ArtifactPublication(Publisher publisher, ArtifactSet set, Instant deadline, Clock clock) {
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.set = Objects.requireNonNull(set, "set");
    this.deadline = Objects.requireNonNull(deadline, "deadline");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * The artifact set.
   *
   * @return the set
   */
  public ArtifactSet set() {
    return set;
  }

  /**
   * Makes one attempt.
   *
   * @return {@link Done} or {@link Retry}
   * @throws InterruptedException if interrupted
   */
  public Step step() throws InterruptedException {
    if (started == null) {
      started = clock.instant();
    }
    Publisher.SetAttempt attempt = publisher.attemptArtifacts(set);
    attempts++;
    String code = attempt.code() == null ? "OFC_UNKNOWN" : attempt.code();
    return switch (attempt.kind()) {
      case PUBLISHED -> published(attempt);
      case PERMANENT ->
          attempt.collisions().isEmpty()
              ? failed(Status.REFUSED, code, attempt)
              : collision(attempt);
      case TRANSIENT -> {
        Duration wait = RetryPolicy.next(attempts, attempt.retryAfter(), clock.instant(), deadline);
        if (wait == null) {
          yield failed(Status.UNAVAILABLE, code, attempt);
        }
        OfeEvent.ARTIFACTS_RETRYING
            .line()
            .with("attempt", attempts)
            .with("code", code)
            .with("waitMs", wait.toMillis())
            .log();
        yield new Retry(wait, code);
      }
    };
  }

  private Step published(Publisher.SetAttempt attempt) {
    long held = 0;
    long stored = 0;
    for (Publisher.ArtifactPart part : attempt.artifacts()) {
      if (part.result() == Publisher.ArtifactResult.HELD) {
        held++;
      } else if (part.result() == Publisher.ArtifactResult.STORED) {
        stored++;
      }
    }
    Instant begin = started;
    long duration = begin == null ? 0 : Duration.between(begin, clock.instant()).toMillis();
    OfeEvent.ARTIFACTS_PUBLISHED
        .line()
        .with("held", held)
        .with("stored", stored)
        .with("durationMs", Math.max(0, duration))
        .log();
    return new Done(new Outcome(Status.PUBLISHED, null, attempt.artifacts(), List.of(), null));
  }

  private Step collision(Publisher.SetAttempt attempt) {
    boolean configuration =
        attempt.artifacts().stream()
            .anyMatch(p ->
                p.result() == Publisher.ArtifactResult.COLLISION
                    && p.artifact().kind() == OfeArtifact.Kind.CONFIGURATION);
    String message = configuration ? CONFIGURATION_COLLISION_MESSAGE : COLLISION_MESSAGE;
    OfeEvent.ARTIFACTS_COLLISION
        .line()
        .with("ids", attempt.collisions())
        .with("message", message)
        .log();
    String code = OfeCode.ARTIFACT_ID_COLLISION.name();
    OfeEvent.ARTIFACTS_FAILED.line().with("code", code).log();
    return new Done(
        new Outcome(Status.REFUSED, code, attempt.artifacts(), attempt.collisions(), message));
  }

  private Step failed(Status status, String code, Publisher.SetAttempt attempt) {
    OfeEvent.Line line = OfeEvent.ARTIFACTS_FAILED.line().with("code", code);
    if (!attempt.violations().isEmpty()) {
      // EC-6: the codes of the OFC's violations, never their pointers or messages
      line.with("violations", attempt.violations());
    }
    line.log();
    return new Done(new Outcome(status, code, attempt.artifacts(), List.of(), null));
  }
}
