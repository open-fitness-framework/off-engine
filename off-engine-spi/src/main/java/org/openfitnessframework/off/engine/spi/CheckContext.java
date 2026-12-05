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
    Instant deadline) {

  /** Checks the components and copies the file list. */
  public CheckContext {
    Objects.requireNonNull(snapshot, "snapshot");
    files = List.copyOf(files);
    Objects.requireNonNull(parameters, "parameters");
    Objects.requireNonNull(definitionRef, "definitionRef");
    Objects.requireNonNull(definition, "definition");
    Objects.requireNonNull(outputDirectory, "outputDirectory");
    Objects.requireNonNull(deadline, "deadline");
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
