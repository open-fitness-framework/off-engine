package org.openfitnessframework.off.engine.server;

import java.time.Clock;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.publish.ArtifactSet;
import org.openfitnessframework.off.engine.publish.PublishSettings;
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
 * @param metrics whether and where {@code /metrics} is served (PROJ-15)
 * @param publish the settings of publishing to the OFC (PROJ-17), or {@code null} without
 * @param artifacts the OFE's own artifact set, published in the background at every start when
 *     {@code publish} is set (PROJ-18), or {@code null} to publish none
 */
public record ServiceSetup(
    ServiceSettings settings,
    OffEngine engine,
    String issuer,
    String issuerJwks,
    ServicePaths paths,
    Clock clock,
    @Nullable RemoteChecks runner,
    HealthSetup health,
    MetricsSetup metrics,
    @Nullable PublishSettings publish,
    @Nullable ArtifactSet artifacts) {

  /**
   * A setup that publishes reports but no artifact set.
   *
   * @param settings the service settings
   * @param engine the engine
   * @param issuer the issuer URI
   * @param issuerJwks the issuer's public JWKS
   * @param paths the JWKS and evidence paths
   * @param clock the clock
   * @param runner the check runner connection, or {@code null}
   * @param health the {@code /health} setup
   * @param metrics the {@code /metrics} setup
   * @param publish the publishing settings, or {@code null}
   */
  public ServiceSetup(
      ServiceSettings settings,
      OffEngine engine,
      String issuer,
      String issuerJwks,
      ServicePaths paths,
      Clock clock,
      @Nullable RemoteChecks runner,
      HealthSetup health,
      MetricsSetup metrics,
      @Nullable PublishSettings publish) {
    this(
        settings, engine, issuer, issuerJwks, paths, clock, runner, health, metrics, publish, null);
  }

  /**
   * A setup without publishing.
   *
   * @param settings the service settings
   * @param engine the engine
   * @param issuer the issuer URI
   * @param issuerJwks the issuer's public JWKS
   * @param paths the JWKS and evidence paths
   * @param clock the clock
   * @param runner the check runner connection, or {@code null}
   * @param health the {@code /health} setup
   * @param metrics the {@code /metrics} setup
   */
  public ServiceSetup(
      ServiceSettings settings,
      OffEngine engine,
      String issuer,
      String issuerJwks,
      ServicePaths paths,
      Clock clock,
      @Nullable RemoteChecks runner,
      HealthSetup health,
      MetricsSetup metrics) {
    this(settings, engine, issuer, issuerJwks, paths, clock, runner, health, metrics, null, null);
  }

  /** Checks and copies the components. */
  public ServiceSetup {
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(engine, "engine");
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(issuerJwks, "issuerJwks");
    Objects.requireNonNull(paths, "paths");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(health, "health");
    Objects.requireNonNull(metrics, "metrics");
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
   * A setup without metrics.
   *
   * @param settings the service settings
   * @param engine the engine
   * @param issuer the issuer URI
   * @param issuerJwks the issuer's public JWKS
   * @param paths the JWKS and evidence paths
   * @param clock the clock
   * @param runner the check runner connection, or {@code null}
   * @param health the {@code /health} setup
   */
  public ServiceSetup(
      ServiceSettings settings,
      OffEngine engine,
      String issuer,
      String issuerJwks,
      ServicePaths paths,
      Clock clock,
      @Nullable RemoteChecks runner,
      HealthSetup health) {
    this(settings, engine, issuer, issuerJwks, paths, clock, runner, health, MetricsSetup.off());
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
