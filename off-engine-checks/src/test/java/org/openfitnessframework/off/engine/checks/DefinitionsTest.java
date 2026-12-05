package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.checks.internal.BuiltInCheck;
import org.openfitnessframework.off.engine.checks.schema.SchemaConformityCheck;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.spi.Check;

/** The published definitions and the registry entries (PROJ-9 AC-1 to AC-3, AC-26). */
@SuppressWarnings("NullAway") // resources are asserted to be present
class DefinitionsTest {

  /** The pinned digests; a change to a published document must fail this test. */
  private static final String SCHEMA_CONFORMITY_DIGEST =
      "f28ab4abc86d1fd29aabbd6273461206c2b1967f7220f371a75eecb5b64ff343";

  private static final String ATTRIBUTE_COMPLETENESS_DIGEST =
      "9e7cf7fe3bb8bc75386792a6a24b3ec1fcd91796af3c1828219dda427edf59ce";

  private static byte[] bytes(Check check, ArtifactRef ref) throws IOException {
    try (InputStream in = check.openDefinition(ref)) {
      return in.readAllBytes();
    }
  }

  private static AssertionDefinition read(Check check, ArtifactRef ref) throws IOException {
    var read = AssertionDefinition.read(bytes(check, ref));
    assertThat(read.violations()).isEmpty();
    return read.value();
  }

  private static String rules(AssertionDefinition definition) {
    return definition.interpretation() + "\n" + String.join("\n", definition.indeterminateCases());
  }

  // ------------------------------------------------------------------------------ AC-1

  @Test
  void theDigestsArePinned() throws IOException {
    assertThat(OfeDefinitions.SCHEMA_CONFORMITY.digest().value())
        .isEqualTo(SCHEMA_CONFORMITY_DIGEST);
    assertThat(OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest().value())
        .isEqualTo(ATTRIBUTE_COMPLETENESS_DIGEST);
    SchemaConformityCheck schema = new SchemaConformityCheck();
    AttributeCompletenessCheck completeness = new AttributeCompletenessCheck();
    assertThat(Digests.sha256(bytes(schema, OfeDefinitions.SCHEMA_CONFORMITY)))
        .isEqualTo(OfeDefinitions.SCHEMA_CONFORMITY.digest());
    assertThat(Digests.sha256(bytes(completeness, OfeDefinitions.ATTRIBUTE_COMPLETENESS)))
        .isEqualTo(OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest());
  }

  @Test
  void schemaConformityIsAStrictTestDefinition() throws IOException {
    AssertionDefinition d = read(new SchemaConformityCheck(), OfeDefinitions.SCHEMA_CONFORMITY);
    assertThat(d.id()).isEqualTo("https://open-fitness-framework.org/defs/schema-conformity/1.0");
    assertThat(d.kind()).isEqualTo(RecordKind.TEST);
    assertThat(d.parameterSchema().members()).containsKey("required");
    assertThat(d.valueType()).isNull();
  }

  @Test
  void attributeCompletenessIsAStrictDecimalMeasurement() throws IOException {
    AssertionDefinition d =
        read(new AttributeCompletenessCheck(), OfeDefinitions.ATTRIBUTE_COMPLETENESS);
    assertThat(d.id())
        .isEqualTo("https://open-fitness-framework.org/defs/attribute-completeness/1.0");
    assertThat(d.kind()).isEqualTo(RecordKind.MEASUREMENT);
    assertThat(d.valueType()).isEqualTo(ValueType.DECIMAL);
    assertThat(d.unit()).isEqualTo("http://qudt.org/vocab/unit/UNITLESS");
    assertThat(d.range().minimum()).isEqualTo("0");
    assertThat(d.range().maximum()).isEqualTo("1");
    assertThat(d.requiredDetails()).containsOnlyKeys("eligibleRecords", "presentRecords");
  }

  // ------------------------------------------------------------------------------ AC-2

  @Test
  void theDocumentsStateEveryRule() throws IOException {
    String shared =
        "application_id|GPKG|UTF-8|RFC 4180|comma|byte order mark|header row|Empty lines are"
            + " not skipped|one empty field|end of the file|data row number, starting at 1|read-only|no SQLite extension is loaded|no"
            + " other database is attached|gpkg_contents|features or attributes|not a view|rowid"
            + "|UNSUPPORTED_SNAPSHOT|UNSUPPORTED_FORMAT|AMBIGUOUS_DATASET|UNREADABLE_DATASET"
            + "|never from the file name";
    String schema =
        shared
            + "|SCHEMA_NOT_AVAILABLE|SCHEMA_INVALID|SCHEMA_REF_UNRESOLVED|SCHEMA_UNSUPPORTED"
            + "|digest|never downloaded|declares itself|$schema|xsi:schemaLocation|2020-12|YAML"
            + "|format is an annotation only|ignored as annotations|INTEGER becomes a JSON integer"
            + "|REAL a JSON number|TEXT a JSON string|geometry column|BLOB|NaN|1e3 converts"
            + "|01 and +5 do not|true or false|earl:passed|earl:failed|earl:inapplicable"
            + "|application/json|role log|first 1000 errors|record position|JSON Pointer"
            + "|keyword|never contains an attribute value|INCONCLUSIVE|EXECUTION_ERROR";
    String completeness =
        shared
            + "|ATTRIBUTE_NOT_FOUND|case-sensitively|SQL NULL|empty CSV field|empty string"
            + "|whitespace|NULL and NA|every record is eligible|duplicates|truncated downward to"
            + " 12 decimal places|without trailing zeros|0.987|0.666666666666|integer strings"
            + "|inconclusive, no value|never a value of 0|INVALID_VALUE|no evidence file"
            + "|geometry column is counted";
    String schemaRules = rules(read(new SchemaConformityCheck(), OfeDefinitions.SCHEMA_CONFORMITY));
    for (String phrase : java.util.regex.Pattern.compile("\\|").splitAsStream(schema).toList()) {
      assertThat(schemaRules).as(phrase).contains(phrase);
    }
    String completenessRules =
        rules(read(new AttributeCompletenessCheck(), OfeDefinitions.ATTRIBUTE_COMPLETENESS));
    for (String phrase :
        java.util.regex.Pattern.compile("\\|").splitAsStream(completeness).toList()) {
      assertThat(completenessRules).as(phrase).contains(phrase);
    }
  }

  // ------------------------------------------------------------------------------ AC-26, AC-3

  @Test
  void theShippedRegistryHasBothChecksWithTheEngineVersionAndNoFixtures() {
    List<Check> builtIn = CheckRegistry.builtInChecks().value();
    CheckRegistry registry = CheckRegistry.load(builtIn, null).value();
    assertThat(registry.checks())
        .extracting(RegisteredCheck::id)
        .containsExactlyInAnyOrder(
            "https://open-fitness-framework.org/ofe/checks/schema-conformity",
            "https://open-fitness-framework.org/ofe/checks/attribute-completeness");
    for (RegisteredCheck check : registry.checks()) {
      assertThat(check.version()).isEqualTo(BuiltInCheck.engineVersion()).doesNotContain("${");
      assertThat(check.source().isBuiltIn()).isTrue();
    }
    assertThat(registry.find(OfeDefinitions.SCHEMA_CONFORMITY)).isPresent();
    assertThat(registry.find(OfeDefinitions.ATTRIBUTE_COMPLETENESS)).isPresent();
    assertThat(registry.find(TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY)).isEmpty();
    assertThat(registry.find(TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS)).isEmpty();
    assertThat(
            registry
                .definitionsWithPlugins()
                .find(OfeDefinitions.ATTRIBUTE_COMPLETENESS)
                .orElseThrow()
                .isGenericOnly())
        .isFalse();
  }

  @Test
  void theTestConfigurationAddsTheAppendixAFixtures() throws IOException {
    assertThat(TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY.digest().value())
        .isEqualTo("d45f9d55af6331ad511bd091db36ef253aa26002e653bf2f652e8485e1abb3a8");
    assertThat(TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS.digest().value())
        .isEqualTo("9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d");
    CheckRegistry registry = CheckRegistry.load(TestConfiguration.checks(), null).value();
    assertThat(registry.checks()).hasSize(2);
    assertThat(registry.find(TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY).orElseThrow().id())
        .isEqualTo(SchemaConformityCheck.ID);
    assertThat(
            registry.find(TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS).orElseThrow().id())
        .isEqualTo(AttributeCompletenessCheck.ID);
    assertThat(registry.find(OfeDefinitions.SCHEMA_CONFORMITY)).isPresent();
    assertThat(
            registry
                .definitionsWithPlugins()
                .find(TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS)
                .orElseThrow()
                .isGenericOnly())
        .isFalse();
    Check completeness = TestConfiguration.attributeCompleteness();
    assertThat(completeness.definitionPlugin(OfeDefinitions.SCHEMA_CONFORMITY)).isEmpty();
    assertThat(completeness.openDefinition(OfeDefinitions.SCHEMA_CONFORMITY)).isNull();
  }

  @Test
  void theConstructorRefusesToDeclareThePublishedDefinitionTwice() {
    assertThatThrownBy(() ->
            new SchemaConformityCheck(Map.of(OfeDefinitions.SCHEMA_CONFORMITY, new byte[] {1})))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void limitationLinesStartWithTheirCode() {
    for (CheckLimitation limitation : CheckLimitation.values()) {
      assertThat(limitation.line()).startsWith(limitation.name() + ": ");
    }
  }
}
