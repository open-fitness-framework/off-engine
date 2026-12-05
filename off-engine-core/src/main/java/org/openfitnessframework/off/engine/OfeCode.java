package org.openfitnessframework.off.engine;

/**
 * Codes of the OFF Engine's own problems (configuration, keys, rotation). Codes of the OFF
 * specification and of off-core keep their own names; where the same name exists there (e.g. {@code
 * INVALID_URI}), it has the same meaning here.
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
  OUTPUT_EXISTS
}
