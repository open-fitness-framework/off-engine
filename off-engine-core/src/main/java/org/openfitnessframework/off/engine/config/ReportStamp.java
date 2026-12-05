package org.openfitnessframework.off.engine.config;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Identity and validity of one report at its signing time.
 *
 * @param id the report id {@code <reportIdBase><UUIDv7>}
 * @param issuedAt the signing time
 * @param validFrom equal to {@code issuedAt}
 * @param validUntil the end of validity (start plus the configured duration), or {@code null}
 *     without one
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §6.1</a>
 */
public record ReportStamp(
    String id, Instant issuedAt, Instant validFrom, @Nullable Instant validUntil) {

  /** Checks that the required components are not {@code null}. */
  public ReportStamp {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(issuedAt, "issuedAt");
    Objects.requireNonNull(validFrom, "validFrom");
  }
}
