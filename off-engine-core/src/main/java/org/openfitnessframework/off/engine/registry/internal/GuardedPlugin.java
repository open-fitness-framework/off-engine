package org.openfitnessframework.off.engine.registry.internal;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Requirement;

/**
 * Wraps a check's {@link DefinitionPlugin} so that a plug-in that throws can be told apart from one
 * that rejects (PROJ-19 AC-13): the throwable is remembered for the calling thread and rethrown;
 * off-core turns it into a {@code PLUGIN_FAILURE} violation, and {@link #takeFailure()} tells the
 * caller that the plug-in itself failed.
 */
public final class GuardedPlugin implements DefinitionPlugin {

  private static final ThreadLocal<@Nullable Throwable> FAILURE = new ThreadLocal<>();

  private final DefinitionPlugin plugin;
  private final ArtifactRef definition;

  private GuardedPlugin(DefinitionPlugin plugin, ArtifactRef definition) {
    this.plugin = plugin;
    this.definition = definition;
  }

  /**
   * Wraps a plug-in. Its {@link DefinitionPlugin#definition()} is asked once, here; a plug-in that
   * throws there is not wrapped (the caller reports it).
   *
   * @param plugin the plug-in
   * @return the guarded plug-in
   * @throws RuntimeException whatever {@code definition()} throws
   */
  public static GuardedPlugin of(DefinitionPlugin plugin) {
    Objects.requireNonNull(plugin, "plugin");
    if (plugin instanceof GuardedPlugin guarded) {
      return guarded;
    }
    return new GuardedPlugin(plugin, plugin.definition());
  }

  /** Forgets an earlier failure of this thread. */
  public static void reset() {
    FAILURE.remove();
  }

  /**
   * The throwable of the last plug-in that failed on this thread since {@link #reset()}, and
   * forgets it.
   *
   * @return the throwable, or {@code null} if no plug-in threw
   */
  public static @Nullable Throwable takeFailure() {
    Throwable failure = FAILURE.get();
    FAILURE.remove();
    return failure;
  }

  @Override
  public ArtifactRef definition() {
    return definition;
  }

  @Override
  public List<Violation> checkRecord(
      AssertionRecord record, AssertionDefinition assertionDefinition, ReportContext context) {
    try {
      return plugin.checkRecord(record, assertionDefinition, context);
    } catch (RuntimeException | Error e) {
      remember(e);
      throw e;
    }
  }

  @Override
  public List<Violation> checkRequirement(
      Requirement requirement, AssertionDefinition assertionDefinition) {
    try {
      return plugin.checkRequirement(requirement, assertionDefinition);
    } catch (RuntimeException | Error e) {
      remember(e);
      throw e;
    }
  }

  private static void remember(Throwable e) {
    if (!(e instanceof VirtualMachineError) || e instanceof StackOverflowError) {
      FAILURE.set(e);
    }
  }
}
