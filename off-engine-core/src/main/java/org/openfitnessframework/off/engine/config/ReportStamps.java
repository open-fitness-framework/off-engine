package org.openfitnessframework.off.engine.config;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Hands out report ids and validity for signing: {@code validFrom} = {@code issuedAt} = the signing
 * time (whole seconds), {@code validUntil} only through {@code validFor}.
 */
public final class ReportStamps {

  private final IssuerConfig config;
  private final Clock clock;
  private final ReportIdGenerator ids;

  /**
   * Creates the stamps for a configuration.
   *
   * @param config the issuer configuration
   * @param clock the clock for the signing time
   * @param ids the id generator
   */
  public ReportStamps(IssuerConfig config, Clock clock, ReportIdGenerator ids) {
    this.config = Objects.requireNonNull(config, "config");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.ids = Objects.requireNonNull(ids, "ids");
  }

  /**
   * A new report id: {@code <reportIdBase><UUIDv7>}.
   *
   * @return the id
   */
  public String nextId() {
    return config.reportIdBase() + ids.next();
  }

  /**
   * Stamps a report signed now.
   *
   * @return id, signing time and validity
   */
  public ReportStamp next() {
    Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    ValidFor validFor = config.validFor();
    return new ReportStamp(nextId(), now, now, validFor == null ? null : validFor.addTo(now));
  }
}
