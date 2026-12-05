package org.openfitnessframework.off.engine.config;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * UUIDv7 (RFC 9562 §5.7) with a counter in {@code rand_a} (method 1 of §6.2): ids from one
 * generator are unique and sort by creation time, also within the same millisecond and when the
 * clock goes back.
 */
public final class UuidV7Generator implements ReportIdGenerator {

  private static final int COUNTER_BITS = 12;
  private static final int COUNTER_MAX = (1 << COUNTER_BITS) - 1;
  private static final int COUNTER_SEED_MAX = 1 << (COUNTER_BITS - 1);
  private static final long MILLIS_MASK = (1L << 48) - 1;

  private final Clock clock;
  private final RandomGenerator random;
  private long lastMillis = -1;
  private int counter;

  /**
   * Creates a generator.
   *
   * @param clock the clock for the timestamp
   * @param random the source of the random bits
   */
  public UuidV7Generator(Clock clock, RandomGenerator random) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
  }

  /**
   * Creates a generator with the system clock and a {@link SecureRandom}.
   *
   * @return the generator
   */
  public static UuidV7Generator create() {
    return new UuidV7Generator(Clock.systemUTC(), new SecureRandom());
  }

  @Override
  public synchronized UUID next() {
    long millis = clock.millis() & MILLIS_MASK;
    if (millis > lastMillis) {
      lastMillis = millis;
      // Start in the lower half so that many ids fit into one millisecond.
      counter = random.nextInt(COUNTER_SEED_MAX);
    } else if (counter < COUNTER_MAX) {
      counter++;
    } else {
      lastMillis++;
      counter = 0;
    }
    long high = (lastMillis << 16) | (0x7L << 12) | counter;
    long low = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
    return new UUID(high, low);
  }
}
