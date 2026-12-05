package org.openfitnessframework.off.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class UuidV7GeneratorTest {

  /** A clock whose millisecond is set by the test. */
  static final class SteppingClock extends Clock {
    final AtomicLong millis = new AtomicLong(1_764_936_000_000L);

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis.get());
    }
  }

  private static final String BASE = "https://issuer.example/reports/";

  private static ReportStamps stamps(Clock clock, ReportIdGenerator ids) {
    IssuerConfig config =
        IssuerConfig.from(
                ConfigLoader.load(Map.of("OFE_ISSUER", "https://issuer.example"), null, Map.of())
                    .value())
            .value();
    return new ReportStamps(config, clock, ids);
  }

  @Test
  void tenThousandIdsAreUniqueSortedAndWithoutFragment() {
    ReportStamps stamps = stamps(Clock.systemUTC(), UuidV7Generator.create());
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 10_000; i++) {
      ids.add(stamps.nextId());
    }
    assertThat(new HashSet<>(ids)).hasSize(10_000);
    assertThat(ids).isSorted();
    assertThat(ids)
        .allSatisfy(id -> {
          assertThat(id).startsWith(BASE).doesNotContain("#");
          UUID uuid = UUID.fromString(id.substring(BASE.length()));
          assertThat(uuid.version()).isEqualTo(7);
          assertThat(uuid.variant()).isEqualTo(2);
        });
  }

  @Test
  void idsSortByCreationTimeEvenWithinOneMillisecondAndWhenTheClockGoesBack() {
    SteppingClock clock = new SteppingClock();
    UuidV7Generator generator = new UuidV7Generator(clock, new Random(1));
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 6000; i++) {
      // stays in one millisecond: the counter overflows into the next one
      ids.add(generator.next().toString());
    }
    clock.millis.addAndGet(-10);
    ids.add(generator.next().toString());
    clock.millis.addAndGet(1000);
    ids.add(generator.next().toString());
    assertThat(ids).isSorted().doesNotHaveDuplicates();
    long timestamp = UUID.fromString(ids.get(0)).getMostSignificantBits() >>> 16;
    assertThat(timestamp).isEqualTo(1_764_936_000_000L);
  }

  @Test
  void stampsUseTheInjectedClockAndIds() {
    Clock fixed = Clock.fixed(Instant.parse("2026-12-05T10:15:30.789Z"), ZoneOffset.UTC);
    UUID uuid = UUID.fromString("0193a1b2-c3d4-7e5f-8a6b-7c8d9e0f1a2b");
    ReportStamp stamp = stamps(fixed, () -> uuid).next();
    assertThat(stamp.id()).isEqualTo(BASE + uuid);
    assertThat(stamp.issuedAt()).isEqualTo(Instant.parse("2026-12-05T10:15:30Z"));
    assertThat(stamp.validFrom()).isEqualTo(stamp.issuedAt());
    assertThat(stamp.validUntil()).isNull();
  }

  @Test
  void validUntilOnlyThroughValidFor() {
    Clock fixed = Clock.fixed(Instant.parse("2026-12-05T10:15:30Z"), ZoneOffset.UTC);
    IssuerConfig config =
        IssuerConfig.from(
                ConfigLoader.load(
                        Map.of("OFE_ISSUER", "https://issuer.example", "OFE_VALID_FOR", "P30D"),
                        null,
                        Map.of())
                    .value())
            .value();
    ReportStamp stamp = new ReportStamps(config, fixed, UuidV7Generator.create()).next();
    assertThat(stamp.validUntil()).isEqualTo(Instant.parse("2027-01-04T10:15:30Z"));
  }
}
