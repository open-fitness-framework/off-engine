package org.openfitnessframework.off.engine.server;

import java.time.Clock;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.runner.RemoteChecks;

/**
 * Everything the HTTP service needs besides the directories and the port, loaded and checked once
 * at startup.
 *
 * @param settings the service settings
 * @param engine the engine, created with an assessment setup (signing key, checks, evidence)
 * @param issuer the OFE's issuer URI
 * @param issuerJwks the issuer's public JWKS (PROJ-5), JSON
 * @param paths where the JWKS and the evidence files are served
 * @param clock the clock
 * @param runner the connection to the check runner the engine runs its checks through ({@code
 *     checks.runner=remote}, PROJ-14), or {@code null} when checks run in the service process; the
 *     service is ready only while it is ready, and closes it when it stops
 * @param health the health token, version, commit and signing-key probe of {@code /health} (PROJ-3)
 */
public record ServiceSetup(
    ServiceSettings settings,
    OffEngine engine,
    String issuer,
    String issuerJwks,
    ServicePaths paths,
    Clock clock,
    @Nullable RemoteChecks runner,
    HealthSetup health) {

  /** Checks and copies the components. */
  public ServiceSetup {
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(engine, "engine");
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(issuerJwks, "issuerJwks");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(health, "health");
  }

  /**
   * A setup without a health token ({@code /health} answers 401).
   *
   * @param settings the service settings
   * @param engine the engine
   * @param issuer the OFE's issuer URI
   * @param issuerJwks the issuer's public JWKS
   * @param paths where the JWKS and the evidence files are served
   * @param clock the clock
   * @param runner the connection to the check runner, or {@code null}
   */
  public ServiceSetup(
      ServiceSettings settings,
      OffEngine engine,
      String issuer,
      String issuerJwks,
      ServicePaths paths,
      Clock clock,
      @Nullable RemoteChecks runner) {
    this(settings, engine, issuer, issuerJwks, paths, clock, runner, HealthSetup.withoutToken());
  }

  /**
   * A setup whose checks run in the service process ({@code checks.runner=local}).
   *
   * @param settings the service settings
   * @param engine the engine
   * @param issuer the OFE's issuer URI
   * @param issuerJwks the issuer's public JWKS
   * @param paths where the JWKS and the evidence files are served
   * @param clock the clock
   */
  public ServiceSetup(
      ServiceSettings settings,
      OffEngine engine,
      String issuer,
      String issuerJwks,
      ServicePaths paths,
      Clock clock) {
    this(settings, engine, issuer, issuerJwks, paths, clock, null);
  }
}
