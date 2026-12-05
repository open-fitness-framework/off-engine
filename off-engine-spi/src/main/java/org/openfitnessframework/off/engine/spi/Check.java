package org.openfitnessframework.off.engine.spi;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * A check: implements one or more assertion definitions and produces a result for a statement.
 *
 * <p>Register the implementation in {@code
 * META-INF/services/org.openfitnessframework.off.engine.spi.Check}; it needs a public no-argument
 * constructor. The OFE calls {@link #id()}, {@link #version()}, {@link #definitions()}, {@link
 * #openDefinition(ArtifactRef)} and {@link #definitionPlugin(ArtifactRef)} once at startup and
 * keeps the answers; a check whose answers are invalid stops startup. See the {@linkplain
 * org.openfitnessframework.off.engine.spi package documentation} for all rules and the failure
 * mapping.
 *
 * <p>Implementations must be safe to call from several threads, must not keep global mutable state
 * and must not use the network or start processes.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.3</a>
 */
public interface Check {

  /**
   * The identifier of the check, unique among all registered checks: an absolute URI, e.g. {@code
   * https://example.org/checks/topology}. Reports name it with {@link #version()} as a tool in
   * {@code assessment.tools}; any other id stops startup ({@code INVALID_CHECK}).
   *
   * @return an absolute URI
   */
  String id();

  /**
   * The version of the check implementation, e.g. {@code 1.2.0}. A new behaviour is a new version;
   * the version is part of the registry digest.
   *
   * @return a non-blank version
   */
  String version();

  /**
   * The exact definitions this check implements: {@code id} and digest of each {@code
   * AssertionDefinition} document. A statement is matched only by exact equality.
   *
   * @return a non-empty set
   */
  Set<ArtifactRef> definitions();

  /**
   * Opens the bytes of the definition document for one of {@link #definitions()}, usually a
   * resource next to the check class ({@code getClass().getResourceAsStream(…)}). The OFE reads the
   * stream up to its size limit, closes it and verifies the bytes against the digest.
   *
   * @param definition one of {@link #definitions()}
   * @return the stream, or {@code null} if the document is not available ({@code
   *     DEFINITION_NOT_FOUND})
   * @throws IOException if the document cannot be read ({@code DEFINITION_NOT_FOUND})
   */
  @Nullable InputStream openDefinition(ArtifactRef definition) throws IOException;

  /**
   * An optional off-core plug-in with definition-specific consistency rules for one of {@link
   * #definitions()}. The OFE runs it on the final report, not when the check runs. The default has
   * none.
   *
   * @param definition one of {@link #definitions()}
   * @return the plug-in, whose {@link DefinitionPlugin#definition()} equals {@code definition}, or
   *     empty
   */
  default Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
    return Optional.empty();
  }

  /**
   * Runs the check for one statement.
   *
   * <p>The check should return before {@link CheckContext#deadline()} and should stop when its
   * thread is interrupted. It may write evidence files only into {@link
   * CheckContext#outputDirectory()} and reference them in the result.
   *
   * @param context the read-only input
   * @return the result; {@code null} counts as a failure ({@code CHECK_FAILED})
   * @throws Exception any problem; the record becomes {@code earl:cantTell} / {@code
   *     EXECUTION_ERROR} or {@code executionStatus: error} with {@code CHECK_FAILED}
   */
  CheckResult execute(CheckContext context) throws Exception;
}
