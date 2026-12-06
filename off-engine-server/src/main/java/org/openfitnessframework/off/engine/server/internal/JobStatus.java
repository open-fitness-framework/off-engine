package org.openfitnessframework.off.engine.server.internal;

/** The status of a job. */
public enum JobStatus {
  /** Waiting for a worker. */
  QUEUED("queued"),
  /** Running. */
  RUNNING("running"),
  /** Finished with a signed report. */
  SUCCEEDED("succeeded"),
  /** Finished without a report. */
  FAILED("failed"),
  /** Cancelled by its owner or by the shutdown. */
  CANCELLED("cancelled");

  private final String json;

  JobStatus(String json) {
    this.json = json;
  }

  /**
   * The name in the API.
   *
   * @return e.g. {@code queued}
   */
  public String json() {
    return json;
  }

  /**
   * Whether the job is queued or running.
   *
   * @return {@code true} for {@link #QUEUED} and {@link #RUNNING}
   */
  public boolean isActive() {
    return this == QUEUED || this == RUNNING;
  }
}
