package org.openfitnessframework.off.engine.e2e.appendixa.plugin;

import org.openfitnessframework.off.engine.checks.TestConfiguration;

/** The attribute completeness check with the Appendix A fixture definition (PROJ-9 AC-3). */
public final class AppendixAAttributeCompletenessCheck extends FixtureDefinitionCheck {

  /** Creates the check (service provider). */
  public AppendixAAttributeCompletenessCheck() {
    super(
        TestConfiguration.attributeCompleteness(),
        TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS);
  }
}
