package org.openfitnessframework.off.engine.server.internal;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One component of the health check (PROJ-3): its name in {@code health.components}, whether it is
 * critical (counts for {@code /readyz} and makes {@code /health} {@code down}), and its check.
 *
 * @param name the name, e.g. {@code signing-key}
 * @param critical whether the component is critical
 * @param check the check
 */
public record HealthComponent(String name, boolean critical, Check check) {

  /** The check of a component. */
  @FunctionalInterface
  public interface Check {
    /**
     * Checks the component once.
     *
     * @return {@code null} when the component is up, otherwise a short fixed error text that never
     *     contains paths, credentials or exception messages
     * @throws Exception treated as down with the error {@code check failed}
     */
    @Nullable String run() throws Exception;
  }

  /** Checks that no component is {@code null}. */
  public HealthComponent {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(check, "check");
  }
}
