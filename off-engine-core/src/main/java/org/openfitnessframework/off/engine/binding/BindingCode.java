package org.openfitnessframework.off.engine.binding;

/**
 * The engine's own violation codes for snapshot binding and verification (PROJ-4). They appear as
 * {@link org.openfitnessframework.off.engine.EngineViolation#code()} next to off-core's codes.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4</a>
 */
public enum BindingCode {

  /** A directory to bind contains no file at all (it is empty or has only empty directories). */
  EMPTY_SNAPSHOT,

  /**
   * The SHA-256 of the given manifest differs from the digest of the {@code manifest} binding; the
   * manifest is not the bound one, so the data is not looked at.
   */
  MANIFEST_NOT_BOUND,

  /**
   * The kind of the binding does not fit the path: a {@code content} binding needs a file, a {@code
   * manifest} binding a directory; a manifest can only be given for a {@code manifest} binding.
   */
  KIND_MISMATCH,

  /**
   * The SHA-256 of the evaluation request differs from the {@code request.digest} of the decision;
   * the request is not the one the decision pinned.
   */
  REQUEST_NOT_PINNED,

  /** A file changed while it was read (size or modification time before and after differ). */
  SNAPSHOT_CHANGED,

  /** The path given to bind or verify is itself a symbolic link; links are never followed. */
  SYMLINK_NOT_FOLLOWED,

  /** The path given to bind or verify does not exist. */
  NOT_FOUND,

  /** A file or directory of the snapshot cannot be read (e.g. permissions). */
  UNREADABLE,

  /** An output file (binding or manifest) lies inside the directory being bound. */
  OUTPUT_INSIDE_SNAPSHOT,

  /**
   * A manifest breaks a rule of manifest format v1 that is not covered by an off-core code: files
   * not sorted by the UTF-8 bytes of their path, or the bytes are not the JCS form.
   */
  INVALID_MANIFEST,

  /** Path rule: a snapshot entry is a symbolic link. */
  SYMBOLIC_LINK,

  /** Path rule: a snapshot entry is a device, socket, pipe or other special file. */
  SPECIAL_FILE,

  /** Path rule: a snapshot entry's name is not valid UTF-8 (or not valid UTF-16 on Windows). */
  NON_UTF8_NAME,

  /** Path rule: two snapshot paths differ only in case. */
  CASE_COLLISION
}
