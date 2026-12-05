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
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.4</a>
 */
public record AcceptedEvidence(
    String id,
    String path,
    Path file,
    String mediaType,
    EvidenceRole role,
    @Nullable String description) {

  /** Checks that no component is {@code null}. */
  public AcceptedEvidence {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(file, "file");
    Objects.requireNonNull(mediaType, "mediaType");
    Objects.requireNonNull(role, "role");
  }
}
