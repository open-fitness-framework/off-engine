package org.openfitnessframework.off.engine.e2e.appendixa.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * A check of the PROJ-9 test configuration as a plug-in: it runs a built-in check (constructed with
 * the Appendix A fixture definition, {@code TestConfiguration}) and declares only that fixture
 * definition, under its own check id, because the registry refuses a second check with the id of a
 * built-in one.
 */
public abstract class FixtureDefinitionCheck implements Check {

  /** Suffix of the plug-in's check ids. */
  public static final String ID_SUFFIX = "/appendix-a-test";

  private final Check delegate;
  private final ArtifactRef definition;

  /**
   * Creates the check.
   *
   * @param delegate the built-in check of the test configuration
   * @param definition the fixture definition it serves
   */
  protected FixtureDefinitionCheck(Check delegate, ArtifactRef definition) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.definition = Objects.requireNonNull(definition, "definition");
  }

  @Override
  public final String id() {
    return delegate.id() + ID_SUFFIX;
  }

  @Override
  public final String version() {
    return delegate.version();
  }

  @Override
  public final Set<ArtifactRef> definitions() {
    return Set.of(definition);
  }

  @Override
  public final @Nullable InputStream openDefinition(ArtifactRef ref) throws IOException {
    return definition.equals(ref) ? delegate.openDefinition(ref) : null;
  }

  @Override
  public final Optional<DefinitionPlugin> definitionPlugin(ArtifactRef ref) {
    return definition.equals(ref) ? delegate.definitionPlugin(ref) : Optional.empty();
  }

  @Override
  public final CheckResult execute(CheckContext context) throws Exception {
    return delegate.execute(context);
  }
}
