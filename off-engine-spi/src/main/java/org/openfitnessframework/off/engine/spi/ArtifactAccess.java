package org.openfitnessframework.off.engine.spi;

import java.util.Optional;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * Read-only access to pinned artifacts that a check names in its parameters, e.g. a schema (PROJ-6
 * AC-24).
 *
 * <p>The OFE serves the bytes only from its configured artifact directories (off-core's index and
 * content-addressed resolvers), verifies them against the exact {@code id} and digest of the
 * reference and applies off-core's per-artifact size limit before the check sees them. Nothing is
 * downloaded. A check never gets a path into the artifact directories.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3</a>
 */
@FunctionalInterface
public interface ArtifactAccess {

  /**
   * Reads the verified bytes of an artifact.
   *
   * @param ref the exact reference (id and digest)
   * @return a fresh copy of the bytes, or empty if the artifact is not available: missing, its
   *     bytes do not match the digest, it exceeds the size limit or it cannot be read. Never other
   *     bytes.
   */
  Optional<byte[]> read(ArtifactRef ref);

  /**
   * An access without artifacts: every artifact is not available.
   *
   * @return the access
   */
  static ArtifactAccess none() {
    return ref -> Optional.empty();
  }
}
