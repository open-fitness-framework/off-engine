package org.openfitnessframework.off.engine.runner;

import java.nio.file.Path;
import java.time.Duration;

/**
 * The runner protocol {@value #ID} (PROJ-14, v2 by PROJ-15, v3 by PROJ-19, v4 by PROJ-20, v5 by
 * PROJ-27) between the OFE and its check runner ({@code ofe runner}).
 *
 * <p>One JSON object per line (UTF-8, at most {@value #MAX_MESSAGE_BYTES} bytes per line) over the
 * Unix socket {@code run/runner.sock} on the job volume. Every message has the members {@code
 * protocol} ({@value #ID}) and {@code type}; there are exactly six types:
 *
 * <ul>
 *   <li>{@value #HELLO} (both ways, the OFE first): {@code registryDigest} and {@code
 *       checkConfigurationDigest}; the OFE sends no job unless all three values match its own.
 *       Since v5 the runner's {@code hello} (never the OFE's) also carries {@code checkParallelism}
 *       (a whole number from 1 to 1024) and {@code checkTimeout} (a positive ISO 8601 duration such
 *       as {@code PT10M}): the runner's execution settings, never compared, from which the OFE
 *       computes each job's {@code deadline} and its waits;
 *   <li>{@value #PING} (OFE to runner, every few seconds): the runner answers each ping with a
 *       ping;
 *   <li>{@value #RUN} (OFE to runner): one job, with {@code jobId}, {@code requestId} (v2, the
 *       request id of the job, 1 to 128 characters of {@code [A-Za-z0-9._-]}), {@code deadline},
 *       {@code snapshot} ({@code root} and {@code files}) and {@code statements} (each {@code id},
 *       {@code definition}, {@code parameters}, optional {@code configuration} and {@code
 *       outputDir}); paths are relative to the job volume;
 *   <li>{@value #RESULT} (runner to OFE): {@code jobId} and {@code statements}, each {@code id} and
 *       either {@code response} (the check's raw result as an external check protocol v1 response)
 *       or {@code status} ({@value #CRASHED}, {@value #TIMED_OUT} or {@value #NO_RESULT}), and (v2)
 *       {@code runTimeMs}, the statement's run time in whole milliseconds measured by the runner,
 *       for markers as well, and (v4, with {@code response} only) {@code evidenceSha256}: for every
 *       evidence path of the response that named a regular file in the output directory when the
 *       statement reported, the lowercase hex SHA-256 of its bytes at that moment (sealed evidence,
 *       PROJ-20 AC-20);
 *   <li>{@value #VALIDATE} (v3, OFE to runner, only after the job's {@code result} and before any
 *       other job): {@code jobId}, the report's {@code subject}, {@code assessment} and {@code
 *       evidence} items (metadata, never file contents) and the {@code records} whose definition
 *       belongs to a plug-in check with a {@code DefinitionPlugin}; the runner judges them with the
 *       plug-ins' {@code DefinitionPlugin}s;
 *   <li>{@value #VALIDATED} (v3, runner to OFE): {@code jobId} and {@code records}, each {@code id}
 *       and {@code verdict} {@value #ACCEPTED}, or {@value #REJECTED} with a non-empty list of
 *       {@code violations} (off-core violation codes or {@code DEFINITION_PLUGIN_FAILED}). The OFE
 *       waits at most the runner's check timeout plus {@link #RESULT_GRACE}; an answer that names a
 *       record it did not send, misses one or is malformed ends the connection.
 * </ul>
 *
 * <p>The OFE tells the runner to drop a job by closing the connection.
 */
public final class RunnerProtocol {

  /** The protocol id and version. */
  public static final String ID = "https://open-fitness-framework.org/ofe/runner-protocol/v5";

  /** Directory of the socket on the job volume. */
  public static final String SOCKET_DIRECTORY = "run";

  /** File name of the socket in {@link #SOCKET_DIRECTORY}. */
  public static final String SOCKET_FILE_NAME = "runner.sock";

  /** The largest message: 16 MiB (EC-5). */
  public static final int MAX_MESSAGE_BYTES = 16 * 1024 * 1024;

  /** Message type {@code hello}. */
  public static final String HELLO = "hello";

  /** Message type {@code run}. */
  public static final String RUN = "run";

  /** Message type {@code result}. */
  public static final String RESULT = "result";

  /** Message type {@code ping}. */
  public static final String PING = "ping";

  /** Message type {@code validate} (v3). */
  public static final String VALIDATE = "validate";

  /** Message type {@code validated} (v3). */
  public static final String VALIDATED = "validated";

  /** Verdict of a {@code validated} record the plug-ins accept. */
  public static final String ACCEPTED = "accepted";

  /** Verdict of a {@code validated} record the plug-ins reject. */
  public static final String REJECTED = "rejected";

  /** Status of a statement whose check threw, could not start or exited with another code. */
  public static final String CRASHED = "crashed";

  /** Status of a statement whose check did not finish by its deadline. */
  public static final String TIMED_OUT = "timedOut";

  /** Status of a statement whose check returned nothing usable. */
  public static final String NO_RESULT = "noResult";

  /** {@code checkConfigurationDigest} of a runner or OFE without a check configuration. */
  public static final String NO_CHECK_CONFIGURATION = "none";

  /** How long after a job's deadline the OFE still waits for its result (AC-16). */
  public static final Duration RESULT_GRACE = Duration.ofSeconds(30);

  private RunnerProtocol() {}

  /**
   * The socket on a job volume.
   *
   * @param jobVolume the job volume ({@code OFE_JOB_DIR})
   * @return {@code <job volume>/run/runner.sock}
   */
  public static Path socket(Path jobVolume) {
    return jobVolume.resolve(SOCKET_DIRECTORY).resolve(SOCKET_FILE_NAME);
  }
}
