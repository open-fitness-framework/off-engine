package org.openfitnessframework.off.engine.execution;

import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.EvidenceRole;

/**
 * An evidence file of a statement that passed every check (OFF 0.3 §6.4).
 *
 * @param id the local evidence id the engine assigned, {@code <recordId>-e<n>}; the record's {@code
 *     evidence} lists exactly these ids until the report is built, which numbers the evidence items
 *     {@code e1}, {@code e2}, … (PROJ-8)
 * @param path the path relative to the statement's output directory, as the check returned it
 * @param file the absolute, real path of the file
 * @param mediaType the media type
 * @param role the role
 * @param description the description, or {@code null} for none
 * @param sealedSha256 the SHA-256 (lowercase hex) the check runner took when the statement reported
 *     (runner protocol v4, PROJ-20 AC-20); the bytes read for the report must still match it.
 *     {@code null} when the check ran in this process
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.4</a>
 */
public record AcceptedEvidence(
    String id,
    String path,
    Path file,
    String mediaType,
    EvidenceRole role,
    @Nullable String description,
    @Nullable String sealedSha256) {

  /** Checks that no component is {@code null}. */
  public AcceptedEvidence {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(mediaType, "mediaType");
    Objects.requireNonNull(role, "role");
  }

  /**
   * An evidence file without a seal (the check ran in this process).
   *
   * @param id the local evidence id
   * @param path the path relative to the output directory
   * @param file the absolute, real path of the file
   * @param mediaType the media type
   * @param role the role
   * @param description the description, or {@code null}
   */
  public AcceptedEvidence(
      String id,
      String path,
      Path file,
      String mediaType,
      EvidenceRole role,
      @Nullable String description) {
    this(id, path, file, mediaType, role, description, null);
  }

  /**
   * The same file with a seal.
   *
   * @param sha256 the sealed SHA-256 (lowercase hex)
   * @return the sealed file
   */
  public AcceptedEvidence sealed(String sha256) {
    return new AcceptedEvidence(id, path, file, mediaType, role, description, sha256);
  }
}
