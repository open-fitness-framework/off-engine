package org.openfitnessframework.off.engine.server.internal;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.order.Order;

/**
 * One job in memory. Mutable; every change happens under the lock of {@link JobService}.
 *
 * <p>The owner is the {@code sub} of the token that created the job, compared exactly; it is never
 * part of a response.
 */
public final class Job {

  private final UUID id;
  private final String owner;
  private final Instant createdAt;
  private final String requestId;
  private final int statements;
  private final CountDownLatch done = new CountDownLatch(1);
  private @Nullable Order order;
  private JobStatus status = JobStatus.QUEUED;
  private @Nullable Instant startedAt;
  private @Nullable Instant finishedAt;
  private @Nullable Thread worker;
  private JobView.@Nullable ReportSummary report;
  private JobView.@Nullable JobProblem problem;
  private Publications.@Nullable State publication;

  /**
   * Creates a queued job.
   *
   * @param id the id
   * @param owner the owner's subject
   * @param order the order
   * @param createdAt when it was accepted
   * @param requestId the id of the request that created it (PROJ-15 AC-5)
   */
  public Job(UUID id, String owner, Order order, Instant createdAt, String requestId) {
    this.id = Objects.requireNonNull(id, "id");
    this.owner = Objects.requireNonNull(owner, "owner");
    this.order = Objects.requireNonNull(order, "order");
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    this.requestId = Objects.requireNonNull(requestId, "requestId");
    this.statements = order.statements().size();
  }

  /**
   * The id of the request that created the job.
   *
   * @return the request id
   */
  public String requestId() {
    return requestId;
  }

  /**
   * The number of statements of the order.
   *
   * @return the count
   */
  public int statements() {
    return statements;
  }

  /**
   * When a worker started the job, or {@code null}.
   *
   * @return the time
   */
  public @Nullable Instant startedAt() {
    return startedAt;
  }

  /**
   * The problem of a failed job, or {@code null}.
   *
   * @return the problem
   */
  public JobView.@Nullable JobProblem problem() {
    return problem;
  }

  /**
   * The report of a succeeded job, or {@code null}.
   *
   * @return the summary
   */
  public JobView.@Nullable ReportSummary report() {
    return report;
  }

  /**
   * The id.
   *
   * @return the id
   */
  public UUID id() {
    return id;
  }

  /**
   * The owner's subject.
   *
   * @return the subject
   */
  public String owner() {
    return owner;
  }

  /**
   * When the job was accepted.
   *
   * @return the time
   */
  public Instant createdAt() {
    return createdAt;
  }

  /**
   * The status.
   *
   * @return the status
   */
  public JobStatus status() {
    return status;
  }

  /**
   * When the job finished, or {@code null}.
   *
   * @return the time
   */
  public @Nullable Instant finishedAt() {
    return finishedAt;
  }

  /**
   * An immutable view for responses.
   *
   * @return the view
   */
  public JobView view() {
    Publications.State p = publication;
    return new JobView(
        id, status, createdAt, startedAt, finishedAt, report, problem, p == null ? null : p.view());
  }

  CountDownLatch done() {
    return done;
  }

  @Nullable Order order() {
    return order;
  }

  @Nullable Thread worker() {
    return worker;
  }

  void start(Instant now, Thread thread) {
    status = JobStatus.RUNNING;
    startedAt = now;
    worker = thread;
  }

  void finish(JobStatus end, Instant now) {
    status = end;
    if (finishedAt == null) {
      finishedAt = now;
    }
    order = null;
  }

  void succeeded(JobView.ReportSummary summary, Instant now) {
    report = summary;
    finish(JobStatus.SUCCEEDED, now);
  }

  void publication(Publications.@Nullable State state) {
    publication = state;
  }

  void failed(JobView.JobProblem why, Instant now) {
    problem = why;
    finish(JobStatus.FAILED, now);
  }

  void workerDone() {
    worker = null;
    done.countDown();
  }
}
