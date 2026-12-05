package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.model.Tool;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.checks.internal.BuiltInCheck;
import org.openfitnessframework.off.engine.checks.schema.SchemaConformityCheck;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.openfitnessframework.off.engine.report.AssessmentResult;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * Both checks inside the engine: artifact directories (AC-18, PROJ-6 AC-24), the plug-in pass on
 * the final report (AC-16), evidence (AC-23) and the tools of the report (AC-26).
 */
@SuppressWarnings("NullAway") // report members are asserted to be present
class EngineIntegrationTest {

  private static final String IDS =
      "\"assetId\":\"https://d.example/a\",\"representationId\":\"https://d.example/a/csv\","
          + "\"snapshotId\":\"https://d.example/a/s1\"";
  private static final String SCHEMA =
      "{\"type\":\"object\",\"required\":[\"id\"],\"properties\":{\"height\":{\"type\":"
          + "\"number\",\"minimum\":0}}}";

  @TempDir Path temp;

  private AssessFixture fixture;
  private Path artifacts;
  private Path data;

  @BeforeEach
  void setUp() throws Exception {
    fixture = new AssessFixture(Files.createDirectories(temp.resolve("fixture")));
    artifacts = temp.resolve("artifacts");
    Files.createDirectories(artifacts.resolve("sha-256"));
    data = Files.writeString(temp.resolve("buildings.csv"), "id,height\n1,12.5\n2,\n3,-4\n");
  }

  private ArtifactRef store(String id, String content) throws Exception {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    ArtifactRef ref = new ArtifactRef(id, Digests.sha256(bytes));
    Files.write(artifacts.resolve("sha-256").resolve(ref.digest().value()), bytes);
    return ref;
  }

  private static String json(ArtifactRef ref) {
    return new String(Jcs.write(ref.toJson()).value(), StandardCharsets.UTF_8);
  }

  private Order order(String statements) {
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{"
            + IDS
            + ",\"location\":{\"path\":\""
            + data
            + "\"}},\"statements\":["
            + statements
            + "]}";
    EngineValidation<Order> order = Order.read(json.getBytes(StandardCharsets.UTF_8), temp);
    assertThat(order.violations()).isEmpty();
    return order.value();
  }

  private static String schemaStatement(String id, ArtifactRef definition, ArtifactRef schema) {
    return "{\"id\":\""
        + id
        + "\",\"definition\":"
        + json(definition)
        + ",\"parameters\":{\"schema\":"
        + json(schema)
        + "}}";
  }

  private static String completenessStatement(String id, ArtifactRef definition) {
    return "{\"id\":\""
        + id
        + "\",\"definition\":"
        + json(definition)
        + ",\"parameters\":{\"attribute\":\"height\"}}";
  }

  private AssessmentResult assess(List<Check> checks, String statements) throws Exception {
    Path evidence = Files.createDirectories(temp.resolve("evidence"));
    AssessmentSetup setup =
        fixture
            .trySetup(
                checks,
                Map.of(
                    ConfigKey.ARTIFACT_DIRECTORIES,
                    artifacts.toString(),
                    ConfigKey.EVIDENCE_BASE_URL,
                    "https://evidence.example.org/e/"),
                evidence)
            .value();
    EngineValidation<AssessmentResult> result = OffEngine.create(setup).assess(order(statements));
    assertThat(result.violations()).isEmpty();
    return result.value();
  }

  private static FitnessReport body(AssessmentResult result) {
    return result.report().credential().offReport();
  }

  @Test
  void bothChecksRunWithTheSchemaFromTheArtifactDirectories() throws Exception {
    ArtifactRef schema = store("https://schemas.example.org/buildings/1", SCHEMA);
    AssessmentResult result =
        assess(
            List.of(new SchemaConformityCheck(), new AttributeCompletenessCheck()),
            schemaStatement("schema", OfeDefinitions.SCHEMA_CONFORMITY, schema)
                + ","
                + completenessStatement("height", OfeDefinitions.ATTRIBUTE_COMPLETENESS));
    FitnessReport report = body(result);
    AssertionRecord conformity = report.assertions().get(0);
    assertThat(conformity.result().outcome()).isEqualTo(Outcome.FAILED);
    assertThat(conformity.evidence()).hasSize(1);
    assertThat(report.evidence()).hasSize(1);
    assertThat(report.evidence().get(0).mediaType()).isEqualTo("application/json");
    assertThat(result.evidence()).hasSize(1);
    String log = Files.readString(result.evidence().get(0).path());
    assertThat(log)
        .isEqualTo(
            "{\"errorCount\":1,\"errors\":[{\"keyword\":\"minimum\",\"pointer\":\"/height\","
                + "\"record\":3}],\"invalidRecords\":1,\"records\":3,\"truncated\":false}");
    AssertionRecord completeness = report.assertions().get(1);
    assertThat(completeness.executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(completeness.value().value()).isEqualTo("0.666666666666");
    assertThat(completeness.evidence()).isEmpty();
    // AC-26
    assertThat(report.assessment().tools())
        .extracting(Tool::id, Tool::version)
        .contains(
            org.assertj.core.groups.Tuple.tuple(
                SchemaConformityCheck.ID, BuiltInCheck.engineVersion()),
            org.assertj.core.groups.Tuple.tuple(
                AttributeCompletenessCheck.ID, BuiltInCheck.engineVersion()));
  }

  @Test
  void aSchemaWithTheWrongBytesOrNoneIsNotAvailable() throws Exception {
    ArtifactRef good = store("https://schemas.example.org/buildings/1", SCHEMA);
    // the file named after the digest holds other bytes
    Files.writeString(
        artifacts.resolve("sha-256").resolve(good.digest().value()), SCHEMA.replace("0", "1"));
    ArtifactRef missing =
        new ArtifactRef("https://schemas.example.org/none", Digests.sha256(new byte[] {7}));
    AssessmentResult result =
        assess(
            List.of(new SchemaConformityCheck()),
            schemaStatement("mismatch", OfeDefinitions.SCHEMA_CONFORMITY, good)
                + ","
                + schemaStatement("missing", OfeDefinitions.SCHEMA_CONFORMITY, missing));
    for (AssertionRecord record : body(result).assertions()) {
      assertThat(record.result().outcome()).isEqualTo(Outcome.CANT_TELL);
      assertThat(record.result().reason()).isEqualTo(ResultReason.EXECUTION_ERROR);
      assertThat(record.limitations()).containsExactly(CheckLimitation.SCHEMA_NOT_AVAILABLE.line());
    }
  }

  @Test
  void theTestConfigurationRunsTheAppendixADefinitions() throws Exception {
    ArtifactRef schema = store("https://schemas.example.org/buildings/2.1", SCHEMA);
    AssessmentResult result =
        assess(
            TestConfiguration.checks(),
            schemaStatement("schema", TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY, schema)
                + ","
                + completenessStatement(
                    "height", TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS));
    FitnessReport report = body(result);
    assertThat(report.assertions().get(0).result().outcome()).isEqualTo(Outcome.FAILED);
    assertThat(report.assertions().get(1).value().value()).isEqualTo("0.666666666666");
  }

  @Test
  void thePluginExcludesAnInconsistentRecordThroughOffCore() throws Exception {
    AttributeCompletenessCheck real = new AttributeCompletenessCheck();
    Check tampered =
        new Check() {
          @Override
          public String id() {
            return "https://example.org/checks/tampered";
          }

          @Override
          public String version() {
            return "1";
          }

          @Override
          public Set<ArtifactRef> definitions() {
            return real.definitions();
          }

          @Override
          public @Nullable InputStream openDefinition(ArtifactRef definition) {
            return real.openDefinition(definition);
          }

          @Override
          public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
            return real.definitionPlugin(definition);
          }

          @Override
          public CheckResult execute(CheckContext context) {
            return CheckResult.completed(
                    new TypedValue(ValueType.DECIMAL, "0.5", AttributeCompletenessCheck.UNITLESS))
                .withDetails(
                    new JsonObject(
                        Map.of(
                            "eligibleRecords", new JsonString("1000"),
                            "presentRecords", new JsonString("987"))));
          }
        };
    AssessmentResult result =
        assess(
            List.of(tampered),
            completenessStatement("height", OfeDefinitions.ATTRIBUTE_COMPLETENESS));
    AssertionRecord record = body(result).assertions().get(0);
    assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertThat(record.value()).isNull();
    assertThat(record.limitations())
        .containsExactly(
            "CHECK_OUTPUT_INVALID: the check returned an invalid result (INVALID_VALUE)");
  }
}
