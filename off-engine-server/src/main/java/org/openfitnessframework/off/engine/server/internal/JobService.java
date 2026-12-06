package org.openfitnessframework.off.engine.server.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.AssessmentFailedException;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.runner.JobVolume;

/**
 * The jobs of the HTTP service (PROJ-13): a bounded queue, a fixed number of workers, a limit per
 * subject, cancellation, retention and a graceful shutdown. Jobs live in memory only.
 *
 * <p>Each running job has its own directory {@code <job directory>/<job id>}, deleted when the job
 * ends or is cancelled. Workers are virtual threads: cancelling interrupts the worker, which ends
 * blocking downloads and checks. A report signed after the job was cancelled is never stored or
 * shown.
 */
public final class JobService {

  /** {@code Retry-After} of {@code 503 QUEUE_FULL}, in seconds. */
  public static final int RETRY_AFTER_SECONDS = 30;

  /** How long a cancel waits for the worker to stop. */
  static final Duration CANCEL_WAIT = Duration.ofSeconds(10);

  private static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);
  private static final Comparator<Job> NEWEST_FIRST =
      Comparator.comparing(Job::createdAt).thenComparing(job -> job.id().toString()).reversed();

  /**
   * The limits.
   *
   * @param queueSize the largest number of queued jobs
   * @param workers the number of jobs running at the same time
   * @param perSubject the largest number of queued or running jobs of one subject
   * @param retention how long finished jobs are kept
   */
  public record Limits(int queueSize, int workers, int perSubject, Duration retention) {
    /** Checks the limits. */
    public Limits {
      Objects.requireNonNull(retention, "retention");
      if (queueSize < 1 || workers < 1 || perSubject < 1) {
        throw new IllegalArgumentException("limits must be >= 1");
      }
    }
  }

  /**
   * One page of a subject's jobs.
   *
   * @param jobs the jobs, newest first
   * @param nextCursor the cursor of the next page, or {@code null} on the last page
   */
  public record Page(List<JobView> jobs, @Nullable String nextCursor) {
    /** Copies the jobs. */
    public Page {
      jobs = List.copyOf(jobs);
    }
  }

  private final JobRunner runner;
  private final ReportStore reports;
  private final Path jobDirectory;
  private final Clock clock;
  private final Supplier<UUID> ids;
  private final Limits limits;
  private final @Nullable Publications publications;
  private final JobStore store = new InMemoryJobStore();
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition queued = lock.newCondition();
  private final Condition idle = lock.newCondition();
  private final Deque<Job> queue = new ArrayDeque<>();
  private final List<Thread> workers = new ArrayList<>();
  private int running;
  private boolean shuttingDown;
  private @Nullable Instant lastSweep;

  /**
   * Creates the service; {@link #start()} starts the workers.
   *
   * @param runner the engine calls
   * @param reports the report store
   * @param jobDirectory the directory below which each job gets its own directory
   * @param clock the clock
   * @param ids the job id generator (random UUIDv4)
   * @param limits the limits
   */
  public JobService(
      JobRunner runner,
      ReportStore reports,
      Path jobDirectory,
      Clock clock,
      Supplier<UUID> ids,
      Limits limits) {
    this(runner, reports, jobDirectory, clock, ids, limits, null);
  }

  /**
   * Creates the service with background publishing of every succeeded job's report (PROJ-17).
   *
   * @param runner the engine calls
   * @param reports the report store
   * @param jobDirectory the directory below which each job gets its own directory
   * @param clock the clock
   * @param ids the job id generator (random UUIDv4)
   * @param limits the limits
   * @param publications the background publisher, or {@code null} without publishing
   */
  public JobService(
      JobRunner runner,
      ReportStore reports,
      Path jobDirectory,
      Clock clock,
      Supplier<UUID> ids,
      Limits limits,
      @Nullable Publications publications) {
    this.publications = publications;
    this.runner = Objects.requireNonNull(runner, "runner");
    this.reports = Objects.requireNonNull(reports, "reports");
    this.jobDirectory = Objects.requireNonNull(jobDirectory, "jobDirectory");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.ids = Objects.requireNonNull(ids, "ids");
    this.limits = Objects.requireNonNull(limits, "limits");
  }

  /**
   * Deletes the job directories an earlier run left behind (PROJ-14 EC-4: the OFE lost those jobs
   * when it stopped) and starts the workers.
   */
  public void start() {
    int leftovers = JobVolume.deleteLeftovers(jobDirectory);
    if (leftovers > 0) {
      OfeEvent.JOBDIR_LEFTOVERS_DELETED.line().with("directories", leftovers).log();
    }
    lock.lock();
    try {
      for (int i = 0; i < limits.workers(); i++) {
        workers.add(Thread.ofVirtual().name("ofe-job-worker-" + i).start(this::work));
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * The number of queued jobs (the gauge {@code ofe_jobs_queued}).
   *
   * @return the count
   */
  public int queued() {
    lock.lock();
    try {
      return queue.size();
    } finally {
      lock.unlock();
    }
  }

  /**
   * The number of running jobs (the gauge {@code ofe_jobs_running}).
   *
   * @return the count
   */
  public int running() {
    lock.lock();
    try {
      return running;
    } finally {
      lock.unlock();
    }
  }

  /**
   * The engine calls.
   *
   * @return the runner
   */
  public JobRunner runner() {
    return runner;
  }

  /**
   * The report store.
   *
   * @return the store
   */
  public ReportStore reports() {
    return reports;
  }

  /**
   * Whether the service is shutting down.
   *
   * @return {@code true} after {@link #shutdown(Duration)} began
   */
  public boolean isShuttingDown() {
    lock.lock();
    try {
      return shuttingDown;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Accepts a validated order as a new queued job.
   *
   * @param owner the caller's subject
   * @param order the order
   * @return the job
   * @throws ApiException {@code 503 SHUTTING_DOWN}, {@code 429 TOO_MANY_JOBS} or {@code 503
   *     QUEUE_FULL}; then nothing was created
   */
  public JobView submit(String owner, Order order) {
    lock.lock();
    try {
      if (shuttingDown) {
        throw new ApiException(ServiceCode.SHUTTING_DOWN, "the service is shutting down");
      }
      Instant now = clock.instant();
      sweep(now);
      long active =
          store.all().stream()
              .filter(j -> j.owner().equals(owner) && j.status().isActive())
              .count();
      if (active >= limits.perSubject()) {
        throw new ApiException(
            ServiceCode.TOO_MANY_JOBS,
            "you have "
                + limits.perSubject()
                + " queued or running jobs; wait until one has finished");
      }
      if (queue.size() >= limits.queueSize()) {
        throw new ApiException(
            ServiceCode.QUEUE_FULL,
            "the job queue is full; try again later",
            List.of(),
            Map.of("Retry-After", Integer.toString(RETRY_AFTER_SECONDS)));
      }
      String requestId = LogContext.requestId();
      Job job =
          new Job(
              ids.get(),
              owner,
              order,
              now,
              requestId == null ? LogContext.newRequestId() : requestId);
      store.add(job);
      queue.addLast(job);
      queued.signal();
      within(
          job,
          () -> {
            OfeEvent.JOB_ACCEPTED
                .line()
                .with("jobId", job.id().toString())
                .with("client", owner)
                .with("statements", job.statements())
                .log();
          });
      return job.view();
    } finally {
      lock.unlock();
    }
  }

  /**
   * Finds a job of the caller.
   *
   * @param id the job id
   * @param owner the caller's subject
   * @return the job, empty if it does not exist, belongs to another subject or has expired
   */
  public Optional<JobView> find(UUID id, String owner) {
    lock.lock();
    try {
      return visible(id, owner, clock.instant()).map(Job::view);
    } finally {
      lock.unlock();
    }
  }

  /**
   * Lists the caller's jobs, newest first.
   *
   * @param owner the caller's subject
   * @param limit the page size, 1 to 100
   * @param cursor the cursor of the previous page, or {@code null}
   * @return the page
   * @throws ApiException {@code 400 INVALID_PARAMETER} for a cursor this service did not issue
   */
  public Page list(String owner, int limit, @Nullable String cursor) {
    Position after = cursor == null ? null : Position.decode(cursor);
    lock.lock();
    try {
      Instant now = clock.instant();
      sweep(now);
      List<Job> mine =
          store.all().stream()
              .filter(j -> j.owner().equals(owner) && !expired(j, now))
              .sorted(NEWEST_FIRST)
              .filter(j -> after == null || after.isBefore(j))
              .toList();
      List<JobView> page = mine.stream().limit(limit).map(Job::view).toList();
      String next = mine.size() > limit ? Position.of(mine.get(limit - 1)).encode() : null;
      return new Page(page, next);
    } finally {
      lock.unlock();
    }
  }

  /**
   * Cancels a queued or running job of the caller: a queued job leaves the queue, a running job is
   * interrupted; its directory is deleted. Waits up to {@link #CANCEL_WAIT} for the worker.
   *
   * @param id the job id
   * @param owner the caller's subject
   * @return the cancelled job
   * @throws ApiException {@code 404 NOT_FOUND} or {@code 409 JOB_FINISHED}
   */
  public JobView cancel(UUID id, String owner) {
    CountDownLatch wait = null;
    Job job;
    lock.lock();
    try {
      job =
          visible(id, owner, clock.instant())
              .orElseThrow(() -> new ApiException(ServiceCode.NOT_FOUND, "no such job"));
      if (!job.status().isActive()) {
        throw new ApiException(
            ServiceCode.JOB_FINISHED, "the job has finished and cannot be cancelled");
      }
      wait = cancelLocked(job);
    } finally {
      lock.unlock();
    }
    awaitWorker(job, wait, CANCEL_WAIT);
    deleteTree(jobDirectory.resolve(job.id().toString()));
    return find(id, owner).orElseGet(job::view);
  }

  /**
   * Shuts the job service down: new jobs are refused ({@code 503 SHUTTING_DOWN}), queued jobs are
   * cancelled, running jobs may finish within the grace period, then the rest are cancelled and
   * their directories deleted.
   *
   * @param grace the grace period
   */
  public void shutdown(Duration grace) {
    List<CountDownLatch> waits = new ArrayList<>();
    List<Job> cancelled = new ArrayList<>();
    lock.lock();
    try {
      if (shuttingDown) {
        return;
      }
      shuttingDown = true;
      Instant now = clock.instant();
      for (Job job : queue) {
        job.finish(JobStatus.CANCELLED, now);
        job.workerDone();
        finished(job);
      }
      OfeEvent.SERVICE_STOPPING
          .line()
          .with("service", "serve")
          .with("queuedCancelled", queue.size())
          .with("running", running)
          .with("graceSeconds", grace.toSeconds())
          .log();
      queue.clear();
      queued.signalAll();
      long nanos = grace.toNanos();
      while (running > 0 && nanos > 0) {
        try {
          nanos = idle.awaitNanos(nanos);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      for (Job job : store.all()) {
        if (job.status() == JobStatus.RUNNING) {
          waits.add(cancelLocked(job));
          cancelled.add(job);
        }
      }
    } finally {
      lock.unlock();
    }
    for (int i = 0; i < waits.size(); i++) {
      awaitWorker(cancelled.get(i), waits.get(i), CANCEL_WAIT);
    }
    for (Job job : cancelled) {
      deleteTree(jobDirectory.resolve(job.id().toString()));
    }
    for (Thread worker : workers) {
      worker.interrupt();
    }
  }

  // ------------------------------------------------------------------------------------ worker

  private void work() {
    while (true) {
      Job job;
      Order order;
      lock.lock();
      try {
        while (queue.isEmpty() && !shuttingDown) {
          try {
            queued.await();
          } catch (InterruptedException e) {
            // a stale cancel interrupt or the shutdown; the loop condition decides
          }
        }
        if (queue.isEmpty()) {
          return;
        }
        job = queue.pollFirst();
        order = Objects.requireNonNull(job.order());
        job.start(clock.instant(), Thread.currentThread());
        running++;
      } finally {
        lock.unlock();
      }
      within(
          job,
          () -> {
            Instant started = job.startedAt();
            OfeEvent.JOB_STARTED
                .line()
                .with("jobId", job.id().toString())
                .with("client", job.owner())
                .with(
                    "queuedMs",
                    started == null ? 0 : Duration.between(job.createdAt(), started).toMillis())
                .log();
            execute(job, order);
          });
      Thread.interrupted(); // a cancel may have interrupted this worker late; clear it
    }
  }

  private void execute(Job job, Order order) {
    Path dir = jobDirectory.resolve(job.id().toString());
    JobRunner.Outcome outcome = null;
    Exception failure = null;
    String stored = null;
    Publications.State publication = null;
    try {
      JobVolume.createClosed(dir);
      outcome = runner.run(order, dir);
      if (outcome instanceof JobRunner.Issued issued && !isCancelled(job)) {
        reports.store(issued.digest().value(), issued.jws());
        stored = issued.digest().value();
        if (publications != null) {
          // recorded before the job is shown as succeeded (PROJ-17 AC-13)
          publication = publications.register(job.id().toString(), stored, clock.instant());
        }
      }
    } catch (IOException | RuntimeException e) {
      failure = e;
    } finally {
      deleteTree(dir);
    }
    boolean publish = false;
    lock.lock();
    try {
      Instant now = clock.instant();
      running--;
      if (job.status() == JobStatus.CANCELLED) {
        discard(stored);
        if (publication != null && publications != null) {
          publications.discard(publication);
        }
      } else if (failure != null) {
        job.failed(problem(job, failure), now);
        finished(job);
      } else if (outcome instanceof JobRunner.Rejected rejected) {
        job.failed(
            new JobView.JobProblem(
                "ASSESSMENT_REJECTED",
                "the order was rejected while it ran; nothing was signed",
                rejected.violations()),
            now);
        finished(job);
      } else if (outcome instanceof JobRunner.Issued issued) {
        job.succeeded(
            new JobView.ReportSummary(issued.reportId(), issued.digest(), issued.counts()), now);
        job.publication(publication);
        publish = publication != null;
        finished(job);
      }
      job.workerDone();
      idle.signalAll();
    } finally {
      lock.unlock();
    }
    if (publish && publications != null && publication != null) {
      // the job is succeeded already; publishing runs in the background (AC-10)
      publications.start(publication);
    }
  }

  private boolean isCancelled(Job job) {
    lock.lock();
    try {
      return job.status() == JobStatus.CANCELLED;
    } finally {
      lock.unlock();
    }
  }

  private void discard(@Nullable String stored) {
    if (stored == null) {
      return;
    }
    try {
      reports.delete(stored);
    } catch (IOException e) {
      OfeEvent.REPORT_DISCARD_FAILED.line().exception(e).log();
    }
  }

  private static JobView.JobProblem problem(Job job, Exception failure) {
    if (failure instanceof AssessmentFailedException assessment) {
      return new JobView.JobProblem(
          assessment.code().name(), "the report could not be issued", List.of());
    }
    OfeEvent.JOB_ERROR
        .line()
        .with("jobId", job.id().toString())
        .with("client", job.owner())
        .exception(failure)
        .log();
    return new JobView.JobProblem(
        ServiceCode.INTERNAL_ERROR.name(), "the job failed with an internal error", List.of());
  }

  // ------------------------------------------------------------------------------------ helpers

  /**
   * Must hold the lock. Writes {@code job.finished} for a job that just reached its end (PROJ-15
   * AC-4), in the job's own log context.
   */
  private void finished(Job job) {
    Instant started = job.startedAt();
    Instant ended = job.finishedAt();
    long duration =
        started == null || ended == null ? 0 : Duration.between(started, ended).toMillis();
    JobView.ReportSummary report = job.report();
    JobView.JobProblem problem = job.problem();
    within(
        job,
        () -> {
          OfeEvent.JOB_FINISHED
              .line()
              .with("jobId", job.id().toString())
              .with("client", job.owner())
              .with("status", job.status().json())
              .with("durationMs", Math.max(0, duration))
              .with("statements", job.statements())
              .with("reportId", report == null ? null : report.reportId())
              .with("code", problem == null ? null : problem.code())
              .log();
        });
  }

  private static void within(Job job, Runnable task) {
    LogContext.within(job.requestId(), job.id().toString(), task);
  }

  /** Must hold the lock. Returns the latch to wait for, or an open latch for a queued job. */
  private CountDownLatch cancelLocked(Job job) {
    Instant now = clock.instant();
    if (job.status() == JobStatus.QUEUED) {
      queue.remove(job);
      job.finish(JobStatus.CANCELLED, now);
      job.workerDone();
      finished(job);
      return job.done();
    }
    job.finish(JobStatus.CANCELLED, now);
    finished(job);
    Thread worker = job.worker();
    if (worker != null) {
      worker.interrupt();
    }
    return job.done();
  }

  private static void awaitWorker(Job job, @Nullable CountDownLatch wait, Duration timeout) {
    if (wait == null) {
      return;
    }
    try {
      if (!wait.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        within(
            job,
            () -> {
              OfeEvent.JOB_CANCEL_SLOW
                  .line()
                  .with("jobId", job.id().toString())
                  .with("client", job.owner())
                  .with("waitSeconds", timeout.toSeconds())
                  .log();
            });
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Must hold the lock. */
  private Optional<Job> visible(UUID id, String owner, Instant now) {
    Optional<Job> job = store.find(id);
    if (job.isPresent() && expired(job.get(), now)) {
      store.remove(id);
      return Optional.empty();
    }
    return job.filter(j -> j.owner().equals(owner));
  }

  private boolean expired(Job job, Instant now) {
    Instant finished = job.finishedAt();
    return finished != null
        && !job.status().isActive()
        && !now.isBefore(finished.plus(limits.retention()));
  }

  /** Must hold the lock: forgets expired jobs, at most once per {@link #SWEEP_INTERVAL}. */
  private void sweep(Instant now) {
    if (lastSweep != null && now.isBefore(lastSweep.plus(SWEEP_INTERVAL))) {
      return;
    }
    lastSweep = now;
    for (Job job : store.all()) {
      if (expired(job, now)) {
        store.remove(job.id());
      }
    }
  }

  static void deleteTree(Path dir) {
    JobVolume.delete(dir);
  }

  /** The position of a job in the listing; the cursor is its opaque encoding. */
  private record Position(Instant createdAt, String id) {

    static Position of(Job job) {
      return new Position(job.createdAt(), job.id().toString());
    }

    String encode() {
      String text = createdAt + "|" + id;
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    static Position decode(String cursor) {
      try {
        String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        int bar = text.indexOf('|');
        if (bar < 0) {
          throw new IllegalArgumentException("no separator");
        }
        Instant created = Instant.parse(text.substring(0, bar));
        String id = UUID.fromString(text.substring(bar + 1)).toString();
        return new Position(created, id);
      } catch (IllegalArgumentException | DateTimeParseException e) {
        throw new ApiException(ServiceCode.INVALID_PARAMETER, "cursor is not a valid cursor");
      }
    }

    /** Whether a job comes after this position in the newest-first order. */
    boolean isBefore(Job job) {
      int byTime = job.createdAt().compareTo(createdAt);
      if (byTime != 0) {
        return byTime < 0;
      }
      return job.id().toString().compareTo(id) < 0;
    }
  }
}
