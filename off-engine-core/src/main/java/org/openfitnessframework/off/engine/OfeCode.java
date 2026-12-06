package org.openfitnessframework.off.engine;

/**
 * Codes of the OFF Engine's own problems (configuration, keys, rotation, check registry, evidence)
 * and the limitation codes of records the engine writes in place of a check result (PROJ-6). Codes
 * of the OFF specification and of off-core keep their own names; where the same name exists there
 * (e.g. {@code INVALID_URI}), it has the same meaning here.
 */
public enum OfeCode {
  /** The configuration has no {@code issuer}, but the command signs or exports keys. */
  ISSUER_MISSING,
  /** A value is not an (HTTPS) URI where one is required. */
  INVALID_URI,
  /** A URI contains a fragment where none is allowed (e.g. {@code reportIdBase}). */
  FRAGMENT_NOT_ALLOWED,
  /** {@code validFor} is not a positive ISO 8601 duration. */
  INVALID_DURATION,
  /** The configuration file cannot be read, is not valid YAML or contains an unknown setting. */
  INVALID_CONFIG,
  /** The signing key file is readable or writable by group or others (POSIX). */
  KEY_FILE_PERMISSIONS,
  /**
   * The signing key is missing, unreadable, not a private P-256 JWK, or its {@code d} does not
   * match {@code x}/{@code y}.
   */
  INVALID_KEY,
  /** A {@code kid} does not start with {@code <issuer>#}. */
  KID_ISSUER_MISMATCH,
  /** The {@code kid} of the current key is also in the key history. */
  KID_IN_HISTORY,
  /** The key history contains the same {@code kid} more than once. */
  DUPLICATE_KID,
  /** The key history contains a private key member ({@code d}, …). */
  PRIVATE_KEY_IN_HISTORY,
  /** The key history file is missing (but configured), unreadable or malformed. */
  INVALID_KEY_HISTORY,
  /** A key names an algorithm other than {@code ES256}. */
  UNSUPPORTED_ALGORITHM,
  /** The test signature made with the loaded key does not verify with its public key. */
  SIGNER_SELF_TEST_FAILED,
  /**
   * A rotation was refused: the new key equals the current one, belongs to another issuer, or is
   * already in the history.
   */
  ROTATION_INVALID,
  /** An output file already exists; commands never overwrite files. */
  OUTPUT_EXISTS,
  /**
   * A definition document of a check does not match the digest of its {@code ArtifactRef}; the
   * registry refuses to start.
   */
  DEFINITION_DIGEST_MISMATCH,
  /**
   * A check declares a definition whose document it cannot supply; the registry refuses to start.
   */
  DEFINITION_NOT_FOUND,
  /**
   * A definition document matches its digest but is not a valid {@code AssertionDefinition} (or its
   * {@code id} or {@code parameterSchema} is invalid); the registry refuses to start.
   */
  DEFINITION_INVALID,
  /**
   * A check has no id, no version or no definitions, its id is not an absolute URI, or one of its
   * methods threw at startup; the registry refuses to start.
   */
  INVALID_CHECK,
  /**
   * Two checks declare the same definition {@code ArtifactRef} or the same id, or a check is listed
   * twice; the registry refuses to start and never chooses one silently.
   */
  DUPLICATE_CHECK,
  /**
   * A plug-in JAR cannot be read, its {@code ServiceLoader} entry fails to load, or the configured
   * plug-in directory is missing; the engine never starts with a partial plug-in set.
   */
  PLUGIN_LOAD_FAILED,
  /**
   * The check configuration file names a check id that is not registered, or {@code checksDisable}
   * lists an id that matches no check (PROJ-11); the engine refuses to start.
   */
  UNKNOWN_CHECK_IN_CONFIGURATION,
  /**
   * External checks (PROJ-11): a {@code check.json} is missing members, has members of the wrong
   * type or unknown members, or is not JSON; the problem names the check directory.
   */
  INVALID_DECLARATION,
  /**
   * External checks (PROJ-11): a declaration names a protocol the OFE does not speak (only {@code
   * https://open-fitness-framework.org/ofe/check-protocol/v1}).
   */
  UNSUPPORTED_PROTOCOL,
  /**
   * External checks (PROJ-11): the first {@code command} element is neither an executable file
   * relative to the check directory nor found on the fixed {@code PATH}, the interpreter of its
   * {@code #!} line is not found, or a tool the launcher needs ({@code setsid}, {@code prlimit} on
   * Linux) is missing.
   */
  COMMAND_NOT_FOUND,
  /**
   * Order: the data does not match the given binding; no check runs and nothing is signed. One
   * violation per changed, added or removed path, or one for the whole snapshot.
   */
  BINDING_MISMATCH,
  /** Order: the profile is in none of the configured artifact directories or files. */
  ARTIFACT_NOT_FOUND,
  /** Order: the profile matches the digest of its reference, but its {@code id} differs. */
  PROFILE_ID_MISMATCH,
  /**
   * Order: members that exclude each other are given together (both {@code profile} and {@code
   * statements}, a binding together with ids, a manifest without a binding).
   */
  CONFLICTING_MEMBERS,
  /**
   * Order: {@code corrects} is not an HTTPS URI under this issuer's {@code reportIdBase}, or equals
   * the new report's id.
   */
  INVALID_CORRECTS,
  /**
   * {@code evidenceBaseUrl} is not an HTTPS URL, contains user info, a query or a fragment, or does
   * not end with {@code /}; the engine refuses to start (PROJ-8).
   */
  INVALID_EVIDENCE_BASE_URL,
  /**
   * Evidence is on ({@code evidenceBaseUrl} is configured) but no evidence directory is given (the
   * CLI's {@code --evidence-dir}); nothing runs (PROJ-8).
   */
  EVIDENCE_DIR_REQUIRED,
  /**
   * A stored evidence file does not match the digest in its name; it is neither reused nor
   * replaced, and no report is issued (PROJ-8).
   */
  EVIDENCE_STORE_CORRUPT,
  /**
   * An evidence file cannot be stored or verified (directory not writable, disk full, the stored
   * bytes differ when re-read); no report is issued (PROJ-8).
   */
  EVIDENCE_STORE_FAILED,
  /**
   * The signed report would exceed {@code maxReportBytes}; nothing is signed and no report is
   * issued (PROJ-8).
   */
  REPORT_TOO_LARGE,
  /**
   * Violation code inside a {@link #CHECK_OUTPUT_INVALID} limitation: the record's {@code details}
   * exceed {@code maxDetailsBytes} (PROJ-8).
   */
  DETAILS_TOO_LARGE,
  /**
   * Violation code inside a {@link #CHECK_OUTPUT_INVALID} limitation: an evidence file exceeds
   * {@code maxEvidenceFileBytes}, or the record's files would take the report above {@code
   * maxEvidenceBytesPerReport}; the record's files are dropped (PROJ-8).
   */
  EVIDENCE_TOO_LARGE,
  /**
   * Order (PROJ-12): a snapshot or manifest URL may not be fetched: not {@code https}, with user
   * info, a port other than 443 or an address in a blocked range that the allowlist does not cover,
   * also after a redirect. No connection was made to the blocked destination.
   */
  DOWNLOAD_BLOCKED,
  /**
   * Order (PROJ-12): a download failed: connection error after the retries, an HTTP error status, a
   * certificate that does not verify, an unsupported content encoding, too many redirects or a
   * malformed response.
   */
  DOWNLOAD_FAILED,
  /**
   * Order (PROJ-12): a download exceeds the size limit per file or per order (on decoded bytes), or
   * the announced sizes exceed the free space of the job volume.
   */
  DOWNLOAD_TOO_LARGE,
  /**
   * Order (PROJ-12): a download exceeded the connect or idle timeout after the retries, or the
   * total time limit of the order.
   */
  DOWNLOAD_TIMEOUT,
  /**
   * Limitation code: the check threw or returned no result; the record is {@code earl:cantTell} /
   * {@code EXECUTION_ERROR} or {@code executionStatus: error}.
   */
  CHECK_FAILED,
  /**
   * Limitation code: the check exceeded its deadline; the record is written as for {@link
   * #CHECK_FAILED} and a late result is ignored.
   */
  CHECK_TIMEOUT,
  /**
   * Limitation code: the result had the wrong kind, failed the generic record checks or referenced
   * an invalid evidence file; the record is written as for {@link #CHECK_FAILED} and none of the
   * check's output is kept.
   */
  CHECK_OUTPUT_INVALID,
  /**
   * Limitation code: no check is registered for the statement's definition; the record is {@code
   * earl:untested} or {@code executionStatus: notExecuted}.
   */
  NO_CHECK,
  /**
   * {@code runner} (PROJ-14): a setting that is not check-related was given to the check runner
   * (issuer, signing key, key history, gateway, evidence, download or service settings); the runner
   * does not start.
   */
  RUNNER_CONFIG_NOT_ALLOWED,
  /**
   * {@code serve} (PROJ-14): the check runner's {@code hello} names another protocol version,
   * registry digest or check-configuration digest; the runner is not ready and gets no job.
   */
  RUNNER_MISMATCH,
  /**
   * {@code serve} (PROJ-14): a job waited longer than {@code runnerWait} for a ready check runner;
   * the job fails without a report.
   */
  RUNNER_UNAVAILABLE,
  /**
   * {@code serve} (PROJ-14): the check runner died, the connection dropped, a message broke the
   * protocol, or no result came by the job's deadline plus 30 s; the job fails without a report.
   */
  RUNNER_FAILED,
  /**
   * {@code serve} (PROJ-13): a non-loopback bind address without a gateway; without a gateway the
   * job API is reachable from this host only.
   */
  BIND_NOT_ALLOWED,
  /** {@code serve} (PROJ-13): the issuer's or the evidence path collides with an API path. */
  PATH_COLLISION,
  /**
   * {@code serve} (PROJ-3): the environment variable {@code HEALTH_TOKEN} is set; the health token
   * is read only from the file named by {@code HEALTH_TOKEN_FILE}, because environment variables
   * leak through {@code docker inspect}, {@code /proc} and child processes. The service does not
   * start.
   */
  HEALTH_TOKEN_IN_ENVIRONMENT
}
