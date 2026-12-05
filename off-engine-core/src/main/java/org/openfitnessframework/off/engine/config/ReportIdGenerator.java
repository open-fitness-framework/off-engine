package org.openfitnessframework.off.engine.config;

import java.util.UUID;

/**
 * Generates the unique part of report ids. Injectable so that tests get fixed ids.
 *
 * @see UuidV7Generator
 */
@FunctionalInterface
public interface ReportIdGenerator {

  /**
   * The next id.
   *
   * @return a UUID that was not returned before
   */
  UUID next();
}
