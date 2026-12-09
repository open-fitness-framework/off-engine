package org.openfitnessframework.off.engine.server.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.publish.Publication;
import org.openfitnessframework.off.engine.publish.PublicationRecords;
import org.openfitnessframework.off.engine.publish.Publisher;
import org.openfitnessframework.off.engine.publish.ReportParts;

/**
 * The background publisher of {@code serve} (PROJ-17 AC-10 to AC-13): every report a job issues
 * while publishing is configured is recorded as pending in the data directory and published with
 * its evidence; at most {@code ofc.parallelism} attempts run at once, a transient failure waits
 * (without holding a slot) and repeats until {@code ofc.retryFor} after the job's success. Records
 * found at startup are resumed. Jobs never wait for a publication.
 */
public final class Publications implements AutoCloseable {

  /** How long {@link #close()} waits for running attempts after interrupting them. */
  static final Duration CLOSE_WAIT = Duration.ofSeconds(2);

  /** The status of a publication. */
  public enum Status {
    /** Waiting or running. */
    PENDING,
    /** Every part accepted. */
    PUBLISHED,
    /** Refused, or unavailable until the deadline. */
    FAILED;

    String json() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** The state of one publication, shown in the job resource. Thread-safe. */
  public static final class State {
    private final String reportDigest;
    private final String jobId;
    private final Instant succeededAt;
    private volatile Status status = Status.PENDING;
    private volatile @Nullable String url;
    private volatile @Nullable String code;

    State(String reportDigest, String jobId, Instant succeededAt) {
      this.reportDigest = reportDigest;
      this.jobId = jobId;
      this.succeededAt = succeededAt;
    }

    /**
     * The status.
     *
     * @return the status
     */
    public Status status() {
      return status;
    }

    /**
     * The view for the job resource.
     *
     * @return the view
     */
    public JobView.Publication view() {
      Status s = status;
      return new JobView.Publication(
          s.json(), s == Status.PUBLISHED ? url : null, s == Status.FAILED ? code : null);
    }

    synchronized void end(Publication.Outcome outcome) {
      if (outcome.status() == Publication.Status.PUBLISHED) {
        url = outcome.url();
        status = Status.PUBLISHED;
      } else {
        code = outcome.code();
        status = Status.FAILED;
      }
    }
  }

  private final Publisher publisher;
  private final PublicationRecords records;
  private final Path reports;
  private final Path evidence;
  private final Clock clock;
  private final ExecutorService pool;
  private final ScheduledExecutorService scheduler;
  private final AtomicInteger pending = new AtomicInteger();
  private final AtomicLong failed = new AtomicLong();
  private volatile boolean closed;

  /**
   * Creates the publisher service; nothing runs until {@link #start(State)} or {@link #resume()}.
   *
   * @param publisher the publisher with the settings
   * @param dataDirectory the data directory ({@code reports/}, {@code evidence/}, {@code
   *     publications/})
   * @param clock the clock
   */
  public Publications(Publisher publisher, Path dataDirectory, Clock clock) {
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.records = new PublicationRecords(dataDirectory);
    this.reports = dataDirectory.resolve(ReportStore.FOLDER);
    this.evidence = EvidenceStore.inDataDirectory(dataDirectory).directory();
    this.clock = Objects.requireNonNull(clock, "clock");
    this.pool =
        Executors.newFixedThreadPool(
            publisher.settings().parallelism(),
            Thread.ofVirtual().name("ofe-publish-", 0).factory());
    ScheduledThreadPoolExecutor timer =
        new ScheduledThreadPoolExecutor(
            1,
            r -> {
              Thread t = new Thread(r, "ofe-publish-timer");
              t.setDaemon(true);
              return t;
            });
    timer.setRemoveOnCancelPolicy(true);
    this.scheduler = timer;
  }

  /**
   * The publisher.
   *
   * @return the publisher
   */
  public Publisher publisher() {
    return publisher;
  }

  /**
   * Records a report as pending (AC-13), before its job is shown as succeeded. A record that cannot
   * be written is logged; the publication still runs, but would not survive a restart.
   *
   * @param jobId the job id
   * @param reportDigest the SHA-256 hex of the stored report
   * @param succeededAt when the job succeeded
   * @return the state, pending
   */
  public State register(String jobId, String reportDigest, Instant succeededAt) {
    State state = new State(reportDigest, jobId, succeededAt);
    try {
      records.write(new PublicationRecords.Entry(reportDigest, jobId, succeededAt));
    } catch (IOException | RuntimeException e) {
      OfeEvent.PUBLISH_RECORD_FAILED.line().with("reportDigest", reportDigest).exception(e).log();
    }
    pending.incrementAndGet();
    return state;
  }

  /**
   * Forgets a registered publication that will not run (its job was cancelled while the report was
   * signed).
   *
   * @param state the state from {@link #register}
   */
  public void discard(State state) {
    deleteRecord(state.reportDigest);
    pending.decrementAndGet();
  }

  /**
   * Starts publishing a registered report in the background.
   *
   * @param state the state from {@link #register}
   */
  public void start(State state) {
    Instant deadline = state.succeededAt.plus(publisher.settings().retryFor());
    Publication publication =
        new Publication(
            publisher,
            () -> load(state.reportDigest),
            state.reportDigest,
            state.jobId,
            deadline,
            clock);
    submit(new Task(state, publication));
  }

  /**
   * Resumes every recorded publication (AC-13), with its retry period still counted from its job's
   * success; a record whose period has passed gets one more attempt.
   *
   * @return the number of resumed publications
   */
  public int resume() {
    int n = 0;
    for (PublicationRecords.Entry entry : records.list()) {
      State state = new State(entry.reportDigest(), entry.jobId(), entry.succeededAt());
      pending.incrementAndGet();
      start(state);
      n++;
    }
    return n;
  }

  /**
   * The number of publications waiting or running now.
   *
   * @return the count
   */
  public int pending() {
    return Math.max(0, pending.get());
  }

  /**
   * The number of publications that failed since startup.
   *
   * @return the count
   */
  public long failed() {
    return failed.get();
  }

  /**
   * The extra numbers of the {@code ofc} health entry (AC-14).
   *
   * @return {@code pending} and {@code failed}
   */
  public Map<String, Object> healthDetails() {
    return Map.of("pending", (long) pending(), "failed", failed());
  }

  /**
   * Stops publishing (EC-5): running attempts are interrupted and get at most {@link #CLOSE_WAIT};
   * their records stay, so they resume after the next start.
   */
  @Override
  public void close() {
    closed = true;
    scheduler.shutdownNow();
    pool.shutdownNow();
    try {
      pool.awaitTermination(CLOSE_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    publisher.close();
  }

  private Checked<ReportParts> load(String reportDigest) {
    Path file = reports.resolve(reportDigest + ".jws");
    byte[] bytes;
    try {
      if (!Files.isRegularFile(file)) {
        return missing(reportDigest);
      }
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      return missing(reportDigest);
    }
    Checked<ReportParts> parts = ReportParts.read(bytes, evidence);
    return parts.isOk() && parts.value().digest().equals(reportDigest)
        ? parts
        : missing(reportDigest);
  }

  private static Checked<ReportParts> missing(String reportDigest) {
    return Checked.failed(
        OfeCode.PUBLICATION_INPUT_MISSING,
        "report sha-256 " + reportDigest,
        "the stored report is missing or unreadable");
  }

  private void submit(Task task) {
    if (closed) {
      return;
    }
    try {
      pool.execute(task);
    } catch (RejectedExecutionException e) {
      // closing: the record stays and is resumed after the next start
    }
  }

  private void deleteRecord(String reportDigest) {
    try {
      records.delete(reportDigest);
    } catch (IOException | RuntimeException e) {
      OfeEvent.PUBLISH_RECORD_FAILED.line().with("reportDigest", reportDigest).exception(e).log();
    }
  }

  /** One publication's next attempt. */
  private final class Task implements Runnable {
    private final State state;
    private final Publication publication;

    Task(State state, Publication publication) {
      this.state = state;
      this.publication = publication;
    }

    @Override
    public void run() {
      if (closed) {
        return;
      }
      LogContext.within(null, state.jobId, this::step);
    }

    private void step() {
      try {
        Publication.Step step = publication.step();
        if (step instanceof Publication.Retry retry) {
          schedule(retry.delay());
        } else if (step instanceof Publication.Done done) {
          finish(done.outcome());
        }
      } catch (InterruptedException e) {
        // shutdown: the record stays and is resumed after the next start
        Thread.currentThread().interrupt();
      }
    }

    private void schedule(Duration delay) {
      if (closed) {
        return;
      }
      try {
        var unused =
            scheduler.schedule(() -> submit(this), delay.toMillis(), TimeUnit.MILLISECONDS);
      } catch (RejectedExecutionException e) {
        // closing: the record stays
      }
    }

    /**
     * Ends the publication. The record and the counters change before the outcome becomes visible
     * in the job resource: whoever sees the job's publication as published or failed also finds no
     * record, the publication no longer pending and a failure counted ({@code ofc} health entry,
     * metrics). {@code failed} grows before {@code pending} shrinks, so their sum never drops.
     */
    private void finish(Publication.Outcome outcome) {
      deleteRecord(state.reportDigest);
      if (outcome.status() != Publication.Status.PUBLISHED) {
        failed.incrementAndGet();
      }
      pending.decrementAndGet();
      state.end(outcome);
    }
  }
}
