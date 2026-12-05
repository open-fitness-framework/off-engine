package org.openfitnessframework.off.engine.e2e.appendixa.plugin;

import org.openfitnessframework.off.engine.checks.TestConfiguration;

/** The schema conformity check with the Appendix A fixture definition (PROJ-9 AC-3). */
public final class AppendixASchemaConformityCheck extends FixtureDefinitionCheck {

  /** Creates the check (service provider). */
  public AppendixASchemaConformityCheck() {
    super(TestConfiguration.schemaConformity(), TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY);
  }
}
