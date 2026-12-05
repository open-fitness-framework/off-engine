package org.openfitnessframework.off.engine.checks.input.internal;

import org.openfitnessframework.off.engine.checks.CheckLimitation;

/** The result of opening a snapshot as a dataset. */
public sealed interface Opened {

  /**
   * The dataset is ready to be read.
   *
   * @param reader the reader; the caller closes it
   */
  record Ready(DatasetReader reader) implements Opened {}

  /**
   * The snapshot cannot be read as a dataset.
   *
   * @param limitation {@code UNSUPPORTED_SNAPSHOT}, {@code UNSUPPORTED_FORMAT}, {@code
   *     AMBIGUOUS_DATASET} or {@code UNREADABLE_DATASET}
   */
  record Refused(CheckLimitation limitation) implements Opened {}
}
