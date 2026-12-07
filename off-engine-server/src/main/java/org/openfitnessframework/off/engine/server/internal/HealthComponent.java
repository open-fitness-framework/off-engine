package org.openfitnessframework.off.engine.server.internal;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * One component of the health check (PROJ-3): its name in {@code health.components}, whether it is
 * critical (counts for {@code /readyz} and makes {@code /health} {@code down}), and its check.
 *
 * @param name the name, e.g. {@code signing-key}
 * @param critical whether the component is critical
 * @param check the check
 * @param details extra members of the component's entry in {@code /health} (e.g. the {@code
 *     pending} and {@code failed} publications of {@code ofc}), read for every response
 */
public record HealthComponent(
    String name, boolean critical, Check check, Supplier<Map<String, Object>> details) {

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
    Objects.requireNonNull(details, "details");
  }

  /**
   * A component without extra members.
   *
   * @param name the name
   * @param critical whether it is critical
   * @param check the check
   */
  public HealthComponent(String name, boolean critical, Check check) {
    this(name, critical, check, Map::of);
  }
}
