package org.openfitnessframework.off.engine.server.internal;

/**
 * The stable problem codes of the HTTP API (documented in the OpenAPI document, schema {@code
 * ProblemCode}), each with its HTTP status and title.
 */
public enum ServiceCode {
  /** The request needs a valid gateway token; never says which check failed. */
  UNAUTHORIZED(401, "Unauthorized"),
  /** The token lacks the role for submitting jobs. */
  FORBIDDEN(403, "Forbidden"),
  /** No such resource (also another subject's job, or an id that is not a UUID). */
  NOT_FOUND(404, "Not Found"),
  /** The path exists, but not for this method. */
  METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
  /** The report of a job that has not succeeded. */
  JOB_NOT_SUCCEEDED(409, "Conflict"),
  /** Cancelling a job that has finished. */
  JOB_FINISHED(409, "Conflict"),
  /** The request body is larger than 1 MiB. */
  REQUEST_TOO_LARGE(413, "Content Too Large"),
  /** The request body is not {@code application/json}. */
  UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
  /** An invalid query parameter ({@code limit}, {@code cursor}). */
  INVALID_PARAMETER(400, "Bad Request"),
  /** The order is invalid; the violations say why. */
  ORDER_INVALID(422, "Unprocessable Content"),
  /** The order names a local path; the service accepts only URLs. */
  LOCAL_PATH_NOT_ALLOWED(422, "Unprocessable Content"),
  /** The subject has the largest number of queued or running jobs. */
  TOO_MANY_JOBS(429, "Too Many Requests"),
  /** The job queue is full. */
  QUEUE_FULL(503, "Service Unavailable"),
  /** The service is shutting down. */
  SHUTTING_DOWN(503, "Service Unavailable"),
  /** The gateway's JWKS has not been fetched yet; tokens cannot be checked. */
  GATEWAY_JWKS_UNAVAILABLE(503, "Service Unavailable"),
  /** A stored evidence file no longer matches its digest; it is never served. */
  EVIDENCE_STORE_CORRUPT(500, "Internal Server Error"),
  /** An internal error; the cause is only in the log. */
  INTERNAL_ERROR(500, "Internal Server Error");

  private final int status;
  private final String title;

  ServiceCode(int status, String title) {
    this.status = status;
    this.title = title;
  }

  /**
   * The HTTP status.
   *
   * @return the status
   */
  public int status() {
    return status;
  }

  /**
   * The title of the problem.
   *
   * @return the title
   */
  public String title() {
    return title;
  }
}
