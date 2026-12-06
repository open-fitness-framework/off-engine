package org.openfitnessframework.off.engine.server.internal;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.report.AssessmentResult;

/** The job runner on the engine API ({@link OffEngine#validate}, {@link OffEngine#assess}). */
public final class EngineJobRunner implements JobRunner {

  private final OffEngine engine;

  /**
   * Creates the runner.
   *
   * @param engine an engine created with an assessment setup
   */
  public EngineJobRunner(OffEngine engine) {
    this.engine = Objects.requireNonNull(engine, "engine");
  }

  @Override
  public List<EngineViolation> validate(Order order) {
    return engine.validate(order);
  }

  @Override
  public Outcome run(Order order, Path jobDirectory) {
    EngineValidation<AssessmentResult> result = engine.assess(order, null, jobDirectory);
    if (!result.isValid()) {
      return new Rejected(result.violations());
    }
    IssuedReport report = result.value().report();
    return new Issued(
        report.credential().id(), report.jws(), report.ref().digest(), counts(report));
  }

  /** Record counts per outcome (tests) and per execution status (measurements), spec names. */
  static Map<String, Integer> counts(IssuedReport report) {
    Map<String, Integer> counts = new TreeMap<>();
    for (AssertionRecord record : report.credential().offReport().assertions()) {
      String key =
          record.result() != null
              ? record.result().outcome().specName()
              : Objects.requireNonNull(record.executionStatus()).specName();
      counts.merge(key, 1, Integer::sum);
    }
    return counts;
  }
}
