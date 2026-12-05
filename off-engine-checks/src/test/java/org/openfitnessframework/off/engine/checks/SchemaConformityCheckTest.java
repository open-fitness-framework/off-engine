package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.engine.checks.schema.SchemaConformityCheck;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;

/** Schema conformity (PROJ-9 AC-18 to AC-23, EC-3 to EC-5). */
@SuppressWarnings("NullAway") // results are asserted to be present
class SchemaConformityCheckTest {

  private static final String BUILDINGS =
      "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"object\","
          + "\"required\":[\"id\"],\"properties\":{\"id\":{\"type\":\"integer\"},"
          + "\"height\":{\"type\":\"number\",\"minimum\":0},\"name\":{\"type\":\"string\"},"
          + "\"listed\":{\"type\":\"boolean\"}}}";

  @TempDir Path temp;

  private CheckHarness harness;
  private final SchemaConformityCheck check = new SchemaConformityCheck();

  @BeforeEach
  void setUp() {
    harness = new CheckHarness(temp);
  }

  private CheckResult.Test run(Path snapshot, ArtifactRef schema) throws Exception {
    return (CheckResult.Test)
        harness.run(
            check,
            OfeDefinitions.SCHEMA_CONFORMITY,
            snapshot,
            "{\"schema\":"
                + new String(Jcs.write(schema.toJson()).value(), StandardCharsets.UTF_8)
                + "}");
  }

  private CheckResult.Test run(Path snapshot, String schema) throws Exception {
    return run(snapshot, harness.artifact("https://schemas.example.org/s", schema));
  }

  private JsonObject log(CheckResult.Test result) throws Exception {
    assertThat(result.evidence()).hasSize(1);
    EvidenceFile file = result.evidence().get(0);
    assertThat(file.path()).isEqualTo(SchemaConformityCheck.LOG_FILE);
    assertThat(file.mediaType()).isEqualTo("application/json");
    assertThat(file.role()).isEqualTo(EvidenceRole.LOG);
    return (JsonObject)
        OffJson.parse(Files.readAllBytes(harness.output().resolve(file.path()))).value();
  }

  private static List<String> errors(JsonObject log) {
    return ((JsonArray) log.members().get("errors"))
        .elements().stream()
            .map(e -> (JsonObject) e)
            .map(e ->
                e.members().get("record")
                    + " "
                    + e.members().get("pointer")
                    + " "
                    + e.members().get("keyword"))
            .map(s -> s.replaceAll("Json(Number|String)\\[(text|value)=([^\\]]*)\\]", "$3"))
            .toList();
  }

  private static String member(JsonObject log, String name) {
    return log.members().get(name).toString().replaceAll(".*=([^\\]]*)\\]", "$1");
  }

  private static void assertRefused(
      CheckResult.Test result, ResultReason reason, CheckLimitation limitation) {
    assertThat(result.outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(result.reason()).isEqualTo(reason);
    assertThat(result.limitations()).containsExactly(limitation.line());
    assertThat(result.evidence()).isEmpty();
  }

  // ------------------------------------------------------------------------------ AC-22, AC-21

  @Test
  void allValidRecordsPass() throws Exception {
    Path csv = harness.file("b.csv", "id,height,name,listed\n1,12.5,A,true\n2,,B,\n3,1e3,,false\n");
    CheckResult.Test result = run(csv, BUILDINGS);
    assertThat(result.outcome()).isEqualTo(Outcome.PASSED);
    assertThat(result.reason()).isNull();
    assertThat(result.limitations()).isEmpty();
    JsonObject log = log(result);
    assertThat(member(log, "records")).isEqualTo("3");
    assertThat(member(log, "invalidRecords")).isEqualTo("0");
    assertThat(errors(log)).isEmpty();
  }

  @Test
  void oneInvalidRecordFails() throws Exception {
    Path csv = harness.file("b.csv", "id,height\n1,12.5\n2,-1\n3,4\n");
    CheckResult.Test result = run(csv, BUILDINGS);
    assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
    JsonObject log = log(result);
    assertThat(member(log, "invalidRecords")).isEqualTo("1");
    assertThat(errors(log)).containsExactly("2 /height minimum");
  }

  @Test
  void noRecordsIsInapplicableWithoutEvidence() throws Exception {
    CheckResult.Test result = run(harness.file("e.csv", "id,height\n"), BUILDINGS);
    assertThat(result.outcome()).isEqualTo(Outcome.INAPPLICABLE);
    assertThat(result.evidence()).isEmpty();
  }

  @Test
  void csvTextIsConvertedOnlyWhereTheSchemaDeclaresTheType() throws Exception {
    // EC-3: 1e3 converts, 01 and +5 do not; booleans only as true/false; name stays a string
    String csv =
        "id,height,listed,name\n1,1e3,true,007\n2,01,false,x\n3,+5,TRUE,y\n4,abc,1,z\n5,-0.5e-2,,\n";
    CheckResult.Test result =
        run(
            harness.file("c.csv", csv),
            "{\"properties\":{\"id\":{\"type\":\"integer\"},\"height\":{\"type\":[\"number\","
                + "\"null\"]},\"listed\":{\"type\":\"boolean\"},\"name\":{\"type\":\"string\"}}}");
    assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
    assertThat(errors(log(result)))
        .containsExactly(
            "2 /height type",
            "3 /height type",
            "3 /listed type",
            "4 /height type",
            "4 /listed type");
  }

  @Test
  void numbersInCsvKeepTheirExactValue() throws Exception {
    String schema =
        "{\"properties\":{\"a\":{\"type\":\"integer\",\"maximum\":9007199254740993},"
            + "\"b\":{\"type\":\"number\",\"multipleOf\":0.01}}}";
    Path csv = harness.file("n.csv", "a,b\n9007199254740993,0.07\n9007199254740994,1.005\n2.0,1\n");
    CheckResult.Test result = run(csv, schema);
    assertThat(errors(log(result))).containsExactly("2 /a maximum", "2 /b multipleOf");
  }

  @Test
  void aMissingRequiredPropertyNamesThePropertyNotAValue() throws Exception {
    Path csv = harness.file("r.csv", "id,height\n,5\n");
    assertThat(errors(log(run(csv, BUILDINGS)))).containsExactly("1 /id required");
  }

  // ------------------------------------------------------------------------------ AC-20, EC-4

  @Test
  void anEmptyLineInAOneColumnFileIsARecordWithoutTheProperty() throws Exception {
    // RFC 4180: the empty second line is record 2 with an empty (missing) id
    Path csv = harness.file("one.csv", "id\n1\n\n3\n");
    assertThat(errors(log(run(csv, BUILDINGS)))).containsExactly("2 /id required");
  }

  @Test
  void geoPackageValuesKeepTheirStorageClass() throws Exception {
    Path gpkg =
        TestGeoPackages.buildings(
            temp.resolve("b.gpkg"),
            "id INTEGER, height REAL, name TEXT, raw BLOB, code TEXT, free",
            "INSERT INTO buildings (geom, id, height, name, raw, code) VALUES (x'00', 1, 2.5, 'A',"
                + " x'01', '12')",
            "INSERT INTO buildings (id, height, name) VALUES (2, NULL, NULL)",
            "INSERT INTO buildings (id, height, name, code, free) VALUES (3, 'x', 4, 12, 12)",
            "INSERT INTO buildings (id, free) VALUES (4, 'text')",
            "INSERT INTO buildings (id, free, name) VALUES (5, x'0102', zeroblob(1000000))");
    String schema =
        "{\"type\":\"object\",\"required\":[\"id\"],\"properties\":{\"id\":{\"type\":"
            + "\"integer\"},\"height\":{\"type\":\"number\"},\"name\":{\"type\":\"string\"},"
            + "\"code\":{\"type\":\"string\"},\"free\":{\"type\":\"string\"}},\"not\":{\"anyOf\":[{\"required\":[\"geom\"]},"
            + "{\"required\":[\"raw\"]}]}}";
    CheckResult.Test result = run(gpkg, schema);
    // record 3: the storage class decides (after SQLite's column affinity): 'x' in a REAL column
    // stays TEXT, 4 and 12 in TEXT columns become TEXT, 12 in an untyped column stays INTEGER
    assertThat(errors(log(result))).containsExactly("3 /free type", "3 /height type");
  }

  @Test
  void nonFiniteRealsAreErrorsNotCrashes() throws Exception {
    Path gpkg =
        TestGeoPackages.buildings(
            temp.resolve("n.gpkg"),
            "height REAL",
            "INSERT INTO buildings (height) VALUES (1e999)",
            "INSERT INTO buildings (height) VALUES (-1e999)",
            "INSERT INTO buildings (height) VALUES (1.5)");
    CheckResult.Test result = run(gpkg, "{\"properties\":{\"height\":{\"type\":\"number\"}}}");
    assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
    assertThat(errors(log(result))).containsExactly("1 /height type", "2 /height type");
  }

  // ------------------------------------------------------------------------------ AC-23, EC-5

  @Test
  void theLogNeverContainsAttributeValues() throws Exception {
    List<String> secrets =
        List.of("Sensitive-Name-4711", "secret@example.org", "98765.4321", "Q-Street 12");
    String csv =
        "id,height,name,email\n"
            + "1,"
            + secrets.get(2)
            + ","
            + secrets.get(0)
            + ","
            + secrets.get(1)
            + "\n2,\""
            + secrets.get(3)
            + "\","
            + secrets.get(0)
            + ",x\n";
    String schema =
        "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"id\":{\"type\":"
            + "\"integer\"},\"height\":{\"type\":\"integer\",\"maximum\":10},\"name\":{\"type\":"
            + "\"string\",\"maxLength\":3,\"pattern\":\"^[a-z]+$\",\"enum\":[\"a\"]}}}";
    CheckResult.Test result = run(harness.file("s.csv", csv), schema);
    assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
    String text =
        Files.readString(
            harness.output().resolve(SchemaConformityCheck.LOG_FILE), StandardCharsets.UTF_8);
    for (String secret : secrets) {
      assertThat(text).doesNotContain(secret);
    }
    assertThat(text).doesNotContain("4711").doesNotContain("example.org").doesNotContain("Street");
    assertThat(errors(log(result)))
        .contains("1 /email additionalProperties", "2 /height type", "1 /name maxLength");
  }

  @Test
  void theLogListsTheFirstThousandErrorsAndStatesTheTotal() throws Exception {
    String csv =
        "id\n"
            + IntStream.rangeClosed(1, 1200)
                .mapToObj(i -> "x" + i)
                .collect(Collectors.joining("\n"));
    CheckResult.Test result = run(harness.file("many.csv", csv), BUILDINGS);
    JsonObject log = log(result);
    assertThat(member(log, "records")).isEqualTo("1200");
    assertThat(member(log, "invalidRecords")).isEqualTo("1200");
    assertThat(member(log, "errorCount")).isEqualTo("1200");
    assertThat(member(log, "truncated")).isEqualTo("true");
    List<String> errors = errors(log);
    assertThat(errors).hasSize(1000);
    assertThat(errors.get(0)).isEqualTo("1 /id type");
    assertThat(errors.get(999)).isEqualTo("1000 /id type");
  }

  // ------------------------------------------------------------------------------ AC-18

  @Test
  void aSchemaThatIsNotAvailableIsAnExecutionError() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    ArtifactRef missing =
        new ArtifactRef(
            "https://schemas.example.org/missing",
            org.openfitnessframework.off.core.canon.Digests.sha256(new byte[] {1}));
    assertRefused(
        run(csv, missing), ResultReason.EXECUTION_ERROR, CheckLimitation.SCHEMA_NOT_AVAILABLE);
  }

  @Test
  void schemasDeclaredByTheDataAreIgnored() throws Exception {
    // the data names another schema in a $schema column; only the pinned schema counts
    Path csv = harness.file("d.csv", "$schema,id\nhttps://example.org/other.json,x\n");
    CheckResult.Test result = run(csv, BUILDINGS);
    assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
    assertThat(errors(log(result))).containsExactly("1 /id type");
  }

  // ------------------------------------------------------------------------------ AC-19

  @Test
  void schemasThatAreNotJsonSchema2020InJsonAreInvalid() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    String[] invalid = {
      "type: object\nproperties:\n  id: {type: integer}\n", // YAML
      "{\"type\":\"object\",\"type\":\"array\"}", // duplicate member
      "{\"type\":\"foo\"}", // not valid against the meta-schema
      "{\"properties\":{\"id\":{\"$ref\":\"#/$defs/missing\"}}}", // unresolved local reference
      "[1,2]",
      "\"text\""
    };
    for (String schema : invalid) {
      assertRefused(run(csv, schema), ResultReason.EXECUTION_ERROR, CheckLimitation.SCHEMA_INVALID);
    }
  }

  @Test
  void remoteReferencesAreNeverResolved() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    String[] remote = {
      "{\"$ref\":\"https://schemas.example.org/other.json\"}",
      "{\"$id\":\"https://schemas.example.org/a\",\"properties\":{\"id\":{\"$ref\":\"b.json\"}}}",
      "{\"$ref\":\"https://json-schema.org/draft/2020-12/schema\"}",
      "{\"$ref\":\"file:///etc/passwd\"}",
      "{\"$ref\":\"classpath:draft/2020-12/meta/core\"}"
    };
    for (String schema : remote) {
      assertRefused(
          run(csv, schema), ResultReason.INCONCLUSIVE, CheckLimitation.SCHEMA_REF_UNRESOLVED);
    }
  }

  @Test
  void referencesInsideTheSchemaResolve() throws Exception {
    String schema =
        "{\"$id\":\"https://schemas.example.org/a\",\"$defs\":{\"pos\":{\"type\":\"integer\","
            + "\"minimum\":1},\"b\":{\"$id\":\"b.json\",\"type\":\"string\"}},\"properties\":"
            + "{\"id\":{\"$ref\":\"#/$defs/pos\"},\"name\":{\"$ref\":\"b.json\"}}}";
    Path csv = harness.file("b.csv", "id,name\n1,a\n");
    CheckResult.Test result = run(csv, schema);
    // id is not converted: the type sits behind $ref, so the string fails "integer"
    assertThat(errors(log(result))).containsExactly("1 /id type");
  }

  @Test
  void unsupportedFeaturesAreInconclusive() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    String[] unsupported = {
      "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\"}",
      "{\"$vocabulary\":{\"https://json-schema.org/draft/2020-12/vocab/core\":true,"
          + "\"https://json-schema.org/draft/2020-12/vocab/format-assertion\":true}}",
      "{\"properties\":{\"id\":{\"pattern\":\"[^]\"}}}",
    };
    for (String schema : unsupported) {
      assertRefused(
          run(csv, schema), ResultReason.INCONCLUSIVE, CheckLimitation.SCHEMA_UNSUPPORTED);
    }
  }

  @Test
  void formatAndUnknownKeywordsNeverMakeARecordInvalid() throws Exception {
    String schema =
        "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema#\",\"$vocabulary\":{"
            + "\"https://json-schema.org/draft/2020-12/vocab/core\":true,"
            + "\"https://example.org/vocab/optional\":false},\"x-rule\":{\"never\":true},"
            + "\"properties\":{\"email\":{\"type\":\"string\",\"format\":\"email\","
            + "\"x-maxWords\":1}}}";
    Path csv = harness.file("f.csv", "email\nnot an email at all\n");
    assertThat(run(csv, schema).outcome()).isEqualTo(Outcome.PASSED);
  }

  @Test
  void aBooleanSchemaIsAccepted() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    assertThat(run(csv, "true").outcome()).isEqualTo(Outcome.PASSED);
    assertThat(run(csv, "false").outcome()).isEqualTo(Outcome.FAILED);
  }

  // ------------------------------------------------------------------------------ input

  @Test
  void unsupportedInputIsUntestedAndUnreadableInputIsCantTell() throws Exception {
    Path dir = Files.createDirectories(temp.resolve("snapshot"));
    CheckResult.Test directory = run(dir, BUILDINGS);
    assertThat(directory.outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(directory.limitations())
        .containsExactly(CheckLimitation.UNSUPPORTED_SNAPSHOT.line());
    CheckResult.Test binary =
        run(Files.write(temp.resolve("x"), new byte[] {(byte) 0xFF}), BUILDINGS);
    assertThat(binary.outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(binary.limitations()).containsExactly(CheckLimitation.UNSUPPORTED_FORMAT.line());
    Path ambiguous = TestGeoPackages.create(temp.resolve("a.gpkg"), TestGeoPackages.APPLICATION_ID);
    CheckResult.Test none = run(ambiguous, BUILDINGS);
    assertThat(none.outcome()).isEqualTo(Outcome.UNTESTED);
    assertThat(none.limitations()).containsExactly(CheckLimitation.AMBIGUOUS_DATASET.line());
    assertRefused(
        run(harness.file("bad.csv", "id,id\n1,2\n"), BUILDINGS),
        ResultReason.EXECUTION_ERROR,
        CheckLimitation.UNREADABLE_DATASET);
    // a row with a wrong field count after valid rows: unreadable, never failed
    assertRefused(
        run(harness.file("late.csv", "id\n1\n2\n3,4\n"), BUILDINGS),
        ResultReason.EXECUTION_ERROR,
        CheckLimitation.UNREADABLE_DATASET);
  }

  @Test
  void theTestConfigurationRunsTheAppendixAFixtureDefinition() throws Exception {
    Path csv = harness.file("b.csv", "id\n1\n");
    ArtifactRef schema = harness.artifact("https://schemas.example.org/buildings/2.1", BUILDINGS);
    CheckResult result =
        harness.run(
            TestConfiguration.schemaConformity(),
            TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY,
            csv,
            "{\"schema\":"
                + new String(Jcs.write(schema.toJson()).value(), StandardCharsets.UTF_8)
                + "}");
    assertThat(((CheckResult.Test) result).outcome()).isEqualTo(Outcome.PASSED);
  }
}
