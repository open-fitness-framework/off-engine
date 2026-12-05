package org.openfitnessframework.off.engine.spi;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;

/**
 * The read-only input of one check execution, created by the OFE.
 *
 * @param snapshot the snapshot root: a single file, or a directory
 * @param files for a directory snapshot the files the check may read, as relative paths with {@code
 *     /} as separator, supplied by the caller; empty for a single file
 * @param parameters the statement's {@code parameters}, already validated against the definition's
 *     {@code parameterSchema}
 * @param definitionRef the exact reference of the definition
 * @param definition the definition document
 * @param configuration the optional check configuration of the statement, or {@code null}
 * @param outputDirectory an empty directory of this execution only, for evidence files
 * @param deadline the moment at which the OFE stops waiting for the result ({@code CHECK_TIMEOUT})
 * @param artifacts read-only, digest-verified access to artifacts named in the parameters (PROJ-6
 *     AC-24)
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public record CheckContext(
    Path snapshot,
    List<String> files,
    JsonObject parameters,
    ArtifactRef definitionRef,
    AssertionDefinition definition,
    @Nullable JsonObject configuration,
    Path outputDirectory,
    Instant deadline,
    ArtifactAccess artifacts) {

  /** Checks the components and copies the file list. */
  public CheckContext {
    Objects.requireNonNull(snapshot, "snapshot");
    files = List.copyOf(files);
    Objects.requireNonNull(parameters, "parameters");
    Objects.requireNonNull(definitionRef, "definitionRef");
    Objects.requireNonNull(definition, "definition");
    Objects.requireNonNull(outputDirectory, "outputDirectory");
    Objects.requireNonNull(deadline, "deadline");
    Objects.requireNonNull(artifacts, "artifacts");
  }

  /**
   * A context without artifact access ({@link ArtifactAccess#none()}).
   *
   * @param snapshot the snapshot root
   * @param files the files of a directory snapshot, or empty
   * @param parameters the validated parameters
   * @param definitionRef the exact reference of the definition
   * @param definition the definition document
   * @param configuration the optional check configuration, or {@code null}
   * @param outputDirectory the output directory of this execution
   * @param deadline the deadline
   */
  public CheckContext(
      Path snapshot,
      List<String> files,
      JsonObject parameters,
      ArtifactRef definitionRef,
      AssertionDefinition definition,
      @Nullable JsonObject configuration,
      Path outputDirectory,
      Instant deadline) {
    this(
        snapshot,
        files,
        parameters,
        definitionRef,
        definition,
        configuration,
        outputDirectory,
        deadline,
        ArtifactAccess.none());
  }

  /**
   * Reads a pinned artifact named in the parameters, e.g. a schema: the verified bytes from the
   * configured artifact directories, or empty if it is not available (missing, digest mismatch, too
   * large, unreadable).
   *
   * @param ref the exact reference
   * @return a fresh copy of the bytes, or empty
   */
  public Optional<byte[]> artifact(ArtifactRef ref) {
    Objects.requireNonNull(ref, "ref");
    return artifacts.read(ref);
  }

  /**
   * The optional check configuration.
   *
   * @return the configuration, or empty
   */
  public Optional<JsonObject> checkConfiguration() {
    return Optional.ofNullable(configuration);
  }
}
