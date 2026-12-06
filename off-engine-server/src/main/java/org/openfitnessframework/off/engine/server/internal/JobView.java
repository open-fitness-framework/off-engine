package org.openfitnessframework.off.engine.server.internal;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.EngineViolation;

/**
 * An immutable view of a job for responses. The owner is never part of a response.
 *
 * @param id the job id (UUIDv4)
 * @param status the status
 * @param createdAt when it was accepted
 * @param startedAt when it started, or {@code null}
 * @param finishedAt when it finished, or {@code null}
 * @param report the report of a succeeded job, or {@code null}
 * @param problem the problem of a failed job, or {@code null}
 * @param publication the publication of a succeeded job's report to the OFC (PROJ-17), or {@code
 *     null} without publishing configured
 */
public record JobView(
    UUID id,
    JobStatus status,
    Instant createdAt,
    @Nullable Instant startedAt,
    @Nullable Instant finishedAt,
    @Nullable ReportSummary report,
    @Nullable JobProblem problem,
    @Nullable Publication publication) {

  /**
   * A view without a publication.
   *
   * @param id the job id
   * @param status the status
   * @param createdAt when it was accepted
   * @param startedAt when it started, or {@code null}
   * @param finishedAt when it finished, or {@code null}
   * @param report the report, or {@code null}
   * @param problem the problem, or {@code null}
   */
  public JobView(
      UUID id,
      JobStatus status,
      Instant createdAt,
      @Nullable Instant startedAt,
      @Nullable Instant finishedAt,
      @Nullable ReportSummary report,
      @Nullable JobProblem problem) {
    this(id, status, createdAt, startedAt, finishedAt, report, problem, null);
  }

  /**
   * The state of a publication to the OFC (PROJ-17 AC-10).
   *
   * @param status {@code pending}, {@code published} or {@code failed}
   * @param url the report's URL at the OFC (when published), or {@code null}
   * @param code the failure code (when failed), or {@code null}
   */
  public record Publication(String status, @Nullable String url, @Nullable String code) {
    /** Checks the status. */
    public Publication {
      Objects.requireNonNull(status, "status");
    }
  }

  /**
   * The signed report of a succeeded job (the JWS itself is in the report store).
   *
   * @param reportId the report id
   * @param digest the SHA-256 of the JWS bytes
   * @param counts the number of records per outcome and per execution status
   */
  public record ReportSummary(String reportId, Digest digest, Map<String, Integer> counts) {
    /** Copies the counts. */
    public ReportSummary {
      Objects.requireNonNull(reportId, "reportId");
      Objects.requireNonNull(digest, "digest");
      counts = Map.copyOf(counts);
    }
  }

  /**
   * Why a job failed.
   *
   * @param code the problem code (e.g. {@code ASSESSMENT_REJECTED}, {@code REPORT_TOO_LARGE},
   *     {@code INTERNAL_ERROR})
   * @param detail the detail for the client
   * @param violations the violations of the order (e.g. {@code BINDING_MISMATCH} per path)
   */
  public record JobProblem(String code, String detail, List<EngineViolation> violations) {
    /** Copies the violations. */
    public JobProblem {
      violations = List.copyOf(violations);
    }
  }
}
