package org.openfitnessframework.off.engine.publish;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.OfeEvent;

/**
 * One publication of a report and its evidence, repeated after transient failures until a deadline
 * (PROJ-17 AC-6 to AC-11, AC-17). Each {@link #step()} makes one whole attempt and says whether to
 * stop or when to try again; the caller does the waiting (the CLI sleeps, {@code serve} schedules).
 * Writes {@code publish.finished}, {@code publish.retrying}, {@code publish.failed} and {@code
 * publish.equivocation}.
 */
public final class Publication {

  /** Supplies the report and its evidence for an attempt. */
  @FunctionalInterface
  public interface Source {
    /**
     * Loads the parts.
     *
     * @return the parts, or the problem that ends the publication (e.g. {@link
     *     OfeCode#PUBLICATION_INPUT_MISSING})
     */
    Checked<ReportParts> load();
  }

  /** How a publication ended. */
  public enum Status {
    /** Every part was accepted. */
    PUBLISHED,
    /** A permanent failure (refused by the OFC, or the input is missing or corrupt). */
    REFUSED,
    /** Transient failures until the deadline. */
    UNAVAILABLE
  }

  /**
   * The end of a publication.
   *
   * @param status published, refused or unavailable
   * @param code the failure code, or {@code null} when published
   * @param parts the parts of the last attempt that got an answer
   * @param url the report's URL at the OFC, or {@code null}
   */
  public record Outcome(
      Status status, @Nullable String code, List<Publisher.Part> parts, @Nullable String url) {
    /** Copies the parts. */
    public Outcome {
      Objects.requireNonNull(status, "status");
      parts = List.copyOf(parts);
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
  private final Source source;
  private final String reportDigest;
  private final @Nullable String jobId;
  private final Instant deadline;
  private final Clock clock;
  private int attempts;
  private @Nullable Instant started;

  /**
   * Creates the publication.
   *
   * @param publisher the publisher
   * @param source the report and its evidence
   * @param reportDigest the SHA-256 hex of the report (for the log)
   * @param jobId the job that issued the report, or {@code null} ({@code ofe publish})
   * @param deadline the end of the retry period; the first step always makes an attempt
   * @param clock the clock
   */
  public Publication(
      Publisher publisher,
      Source source,
      String reportDigest,
      @Nullable String jobId,
      Instant deadline,
      Clock clock) {
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.source = Objects.requireNonNull(source, "source");
    this.reportDigest = Objects.requireNonNull(reportDigest, "reportDigest");
    this.jobId = jobId;
    this.deadline = Objects.requireNonNull(deadline, "deadline");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * The SHA-256 hex of the report.
   *
   * @return the digest
   */
  public String reportDigest() {
    return reportDigest;
  }

  /**
   * The number of attempts made so far.
   *
   * @return the count
   */
  public int attempts() {
    return attempts;
  }

  /**
   * Makes one attempt.
   *
   * @return {@link Done} or {@link Retry}
   * @throws InterruptedException if interrupted; the publication can be stepped again later
   */
  public Step step() throws InterruptedException {
    Instant now = clock.instant();
    if (started == null) {
      started = now;
    }
    Checked<ReportParts> parts = source.load();
    if (!parts.isOk()) {
      return failed(Status.REFUSED, parts.problems().get(0).code().name(), List.of());
    }
    Publisher.Attempt attempt = publisher.attempt(parts.value());
    attempts++;
    return switch (attempt.kind()) {
      case PUBLISHED -> published(parts.value(), attempt);
      case PERMANENT -> failed(Status.REFUSED, code(attempt), attempt.parts());
      case TRANSIENT -> retryOrFail(attempt);
    };
  }

  private Step retryOrFail(Publisher.Attempt attempt) {
    String code = code(attempt);
    Duration wait = RetryPolicy.next(attempts, attempt.retryAfter(), clock.instant(), deadline);
    if (wait == null) {
      return failed(Status.UNAVAILABLE, code, attempt.parts());
    }
    OfeEvent.PUBLISH_RETRYING
        .line()
        .with("reportDigest", reportDigest)
        .with("jobId", jobId)
        .with("attempt", attempts)
        .with("code", code)
        .with("waitMs", wait.toMillis())
        .log();
    return new Retry(wait, code);
  }

  private Step published(ReportParts parts, Publisher.Attempt attempt) {
    long stored = 0;
    long unchanged = 0;
    for (Publisher.Part part : attempt.parts()) {
      if (part.type().equals(Publisher.EVIDENCE)) {
        if (part.result() == Publisher.Result.STORED) {
          stored++;
        } else {
          unchanged++;
        }
      }
    }
    String url = attempt.url();
    if (attempt.equivocation()) {
      OfeEvent.PUBLISH_EQUIVOCATION
          .line()
          .with("reportDigest", reportDigest)
          .with("reportId", parts.reportId())
          .log();
    }
    Instant begin = started;
    long duration = begin == null ? 0 : Duration.between(begin, clock.instant()).toMillis();
    OfeEvent.PUBLISH_FINISHED
        .line()
        .with("reportDigest", reportDigest)
        .with("jobId", jobId)
        .with("evidenceStored", stored)
        .with("evidenceUnchanged", unchanged)
        .with("url", url == null ? "(none)" : LogUrls.of(url))
        .with("durationMs", Math.max(0, duration))
        .log();
    return new Done(new Outcome(Status.PUBLISHED, null, attempt.parts(), url));
  }

  private Step failed(Status status, String code, List<Publisher.Part> parts) {
    OfeEvent.PUBLISH_FAILED
        .line()
        .with("reportDigest", reportDigest)
        .with("jobId", jobId)
        .with("code", code)
        .log();
    return new Done(new Outcome(status, code, parts, null));
  }

  private static String code(Publisher.Attempt attempt) {
    String code = attempt.code();
    return code == null ? "OFC_UNKNOWN" : code;
  }
}
