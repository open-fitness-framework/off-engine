package org.openfitnessframework.off.engine.execution;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.definition.RecordCheck;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.registry.internal.GuardedPlugin;

/**
 * Judges one record of the final report with the {@code DefinitionPlugin}s (PROJ-7 AC-22): the one
 * place where this happens, in {@code assess}, in {@code serve} with {@code checks.runner=local}
 * and in the check runner ({@code validate}, PROJ-19), so the records are identical in every mode
 * (AC-14).
 *
 * <p>A plug-in JAR's {@code DefinitionPlugin} that throws makes the verdict {@code
 * DEFINITION_PLUGIN_FAILED} alone; {@code report.plugin_failed} names the check and the exception's
 * class names, never its message (AC-13).
 */
public final class DefinitionPluginPass {

  private DefinitionPluginPass() {}

  /**
   * Judges a record.
   *
   * @param definitions the registered definitions with their {@code DefinitionPlugin}s
   * @param record the record
   * @param context the report's subject, assessment and evidence items
   * @param checkId the id of the record's check, for the log
   * @return the violation codes, distinct and sorted; empty when the record is accepted
   */
  public static List<String> judge(
      SupportedDefinitions definitions,
      AssertionRecord record,
      ReportContext context,
      String checkId) {
    Judgement judgement = judgeQuietly(definitions, record, context);
    List<String> failure = judgement.failure();
    if (failure != null) {
      OfeEvent.REPORT_PLUGIN_FAILED
          .line()
          .with("record", record.id())
          .with("check", checkId)
          .with("exception", failure)
          .log();
    }
    return judgement.codes();
  }

  /**
   * The verdict on one record and, when a plug-in threw, the exception's class names.
   *
   * @param codes the violation codes, distinct and sorted; empty when the record is accepted
   * @param failure the class names of the throwable and its causes when the plug-in threw, else
   *     {@code null}
   */
  public record Judgement(List<String> codes, @Nullable List<String> failure) {

    /** Copies the lists. */
    public Judgement {
      codes = List.copyOf(codes);
      failure = failure == null ? null : List.copyOf(failure);
    }
  }

  /**
   * Judges a record as {@link #judge} does, without logging (a check worker reports the failure to
   * the runner, which logs it, PROJ-20).
   *
   * @param definitions the registered definitions with their {@code DefinitionPlugin}s
   * @param record the record
   * @param context the report's subject, assessment and evidence items
   * @return the verdict
   */
  public static Judgement judgeQuietly(
      SupportedDefinitions definitions, AssertionRecord record, ReportContext context) {
    GuardedPlugin.reset();
    RecordCheck check;
    @Nullable Throwable failure;
    try {
      check = definitions.checkRecord(record, context);
    } finally {
      failure = GuardedPlugin.takeFailure();
    }
    if (failure != null) {
      return new Judgement(
          List.of(OfeCode.DEFINITION_PLUGIN_FAILED.name()), OfeEvent.exceptionNames(failure));
    }
    if (check instanceof RecordCheck.Excluded excluded) {
      return new Judgement(
          excluded.problems().stream().map(v -> v.code().name()).distinct().sorted().toList(),
          null);
    }
    return new Judgement(List.of(), null);
  }
}
