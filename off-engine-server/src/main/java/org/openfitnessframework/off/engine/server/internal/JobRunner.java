package org.openfitnessframework.off.engine.server.internal;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.order.Order;

/** The engine calls of the job API: synchronous validation and the assessment of one job. */
public interface JobRunner {

  /**
   * Checks an order without downloading or running anything.
   *
   * @param order the order
   * @return the violations, empty if the order can be assessed
   */
  List<EngineViolation> validate(Order order);

  /**
   * Assesses an order in the job's directory. Interrupting the calling thread cancels it.
   *
   * @param order the order
   * @param jobDirectory the existing, empty job directory
   * @return the issued report or the violations
   */
  Outcome run(Order order, Path jobDirectory);

  /** The outcome of one assessment. */
  sealed interface Outcome {}

  /** A signed report. */
  final class Issued implements Outcome {

    private final String reportId;
    private final byte[] jws;
    private final Digest digest;
    private final Map<String, Integer> counts;

    /**
     * Creates the outcome.
     *
     * @param reportId the report id
     * @param jws the compact JWS
     * @param digest the SHA-256 of the JWS bytes
     * @param counts the number of records per outcome ({@code earl:passed}, …) and per execution
     *     status ({@code completed}, …)
     */
    public Issued(String reportId, byte[] jws, Digest digest, Map<String, Integer> counts) {
      this.reportId = Objects.requireNonNull(reportId, "reportId");
      this.jws = jws.clone();
      this.digest = Objects.requireNonNull(digest, "digest");
      this.counts = Map.copyOf(counts);
    }

    /**
     * The report id.
     *
     * @return the id
     */
    public String reportId() {
      return reportId;
    }

    /**
     * The compact JWS.
     *
     * @return a copy of the bytes
     */
    public byte[] jws() {
      return jws.clone();
    }

    /**
     * The SHA-256 of the JWS bytes.
     *
     * @return the digest
     */
    public Digest digest() {
      return digest;
    }

    /**
     * The record counts.
     *
     * @return the counts
     */
    public Map<String, Integer> counts() {
      return counts;
    }
  }

  /**
   * The order was rejected while it ran (downloads, binding mismatch, …); nothing was signed.
   *
   * @param violations the violations
   */
  record Rejected(List<EngineViolation> violations) implements Outcome {
    /** Copies the violations. */
    public Rejected {
      violations = List.copyOf(violations);
    }
  }
}
