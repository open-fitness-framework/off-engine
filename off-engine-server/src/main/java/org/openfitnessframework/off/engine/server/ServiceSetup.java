package org.openfitnessframework.off.engine.server;

import java.time.Clock;
import java.util.Objects;
import org.openfitnessframework.off.engine.OffEngine;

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
 */
public record ServiceSetup(
    ServiceSettings settings,
    OffEngine engine,
    String issuer,
    String issuerJwks,
    ServicePaths paths,
    Clock clock) {

  /** Checks and copies the components. */
  public ServiceSetup {
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(engine, "engine");
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(issuerJwks, "issuerJwks");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(clock, "clock");
  }
}
