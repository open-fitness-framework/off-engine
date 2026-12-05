package org.openfitnessframework.off.engine.checks;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.checks.completeness.AttributeCompletenessCheck;
import org.openfitnessframework.off.engine.spi.CheckResult;

/** Attribute completeness (PROJ-9 AC-4 to AC-9, AC-11 to AC-15, AC-17, EC-1, EC-2, EC-6, EC-7). */
@SuppressWarnings("NullAway") // results are asserted to be present
class AttributeCompletenessCheckTest {

  @TempDir Path temp;

  private CheckHarness harness;
  private final AttributeCompletenessCheck check = new AttributeCompletenessCheck();

  @BeforeEach
  void setUp() {
    harness = new CheckHarness(temp);
  }

  private CheckResult.Measurement run(Path snapshot, String attribute) throws Exception {
    return (CheckResult.Measurement)
        harness.run(
            check,
            OfeDefinitions.ATTRIBUTE_COMPLETENESS,
            snapshot,
            "{\"attribute\":\"" + attribute + "\"}");
  }

  private static String detail(CheckResult result, String name) {
    JsonObject details = result.details();
    return ((JsonString) details.members().get(name)).value();
  }

  private static void assertValue(
      CheckResult.Measurement result, String value, String eligible, String present) {
    assertThat(result.status()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(result.value().type()).isEqualTo(ValueType.DECIMAL);
    assertThat(result.value().value()).isEqualTo(value);
    assertThat(result.value().unit()).isEqualTo("http://qudt.org/vocab/unit/UNITLESS");
    assertThat(detail(result, "eligibleRecords")).isEqualTo(eligible);
    assertThat(detail(result, "presentRecords")).isEqualTo(present);
    assertThat(result.limitations()).isEmpty();
  }

  private static void assertRefused(
      CheckResult.Measurement result, ExecutionStatus status, CheckLimitation limitation) {
    assertThat(result.status()).isEqualTo(status);
    assertThat(result.value()).isNull();
    assertThat(result.limitations()).containsExactly(limitation.line());
    assertThat(result.evidence()).isEmpty();
  }

  // ------------------------------------------------------------------------------ AC-13, AC-14

  @Test
  void nineHundredEightySevenOfAThousandGive0987() throws Exception {
    String csv =
        "id,height\n"
            + IntStream.rangeClosed(1, 1000)
                .mapToObj(i -> i + "," + (i <= 987 ? "1" + i : ""))
                .collect(Collectors.joining("\n"))
            + "\n";
    CheckResult.Measurement result = run(harness.file("b.csv", csv), "height");
    assertValue(result, "0.987", "1000", "987");
    // AC-17: no evidence file
    assertThat(result.evidence()).isEmpty();
    try (var files = Files.list(harness.output())) {
      assertThat(files).isEmpty();
    }
  }

  @Test
  void twoOfThreeAreTruncatedToTwelveDecimals() throws Exception {
    assertValue(run(harness.file("b.csv", "a,b\n1,x\n2,\n3,y\n"), "b"), "0.666666666666", "3", "2");
  }

  @Test
  void allAndNoneGiveOneAndZeroWithoutTrailingZeros() throws Exception {
    assertValue(run(harness.file("all.csv", "a,b\n1,x\n2,y\n"), "b"), "1", "2", "2");
    assertValue(run(harness.file("none.csv", "a,b\n1,\n2,\n"), "b"), "0", "2", "0");
  }

  @Test
  void duplicatesAreCountedAsTheyAre() throws Exception {
    assertValue(run(harness.file("d.csv", "a,b\n1,x\n1,x\n1,\n"), "b"), "0.666666666666", "3", "2");
  }

  // ------------------------------------------------------------------------------ AC-12

  @Test
  void onlyNullEmptyFieldsAndEmptyStringsAreMissing() throws Exception {
    String csv = "id,v\n1,0\n2,false\n3,\" \"\n4,NULL\n5,NA\n6,\n7,\"\"\n8,x\n";
    assertValue(run(harness.file("p.csv", csv), "v"), "0.75", "8", "6");
  }

  @Test
  void geoPackageNullAndEmptyTextAreMissing() throws Exception {
    Path gpkg =
        TestGeoPackages.buildings(
            temp.resolve("b.gpkg"),
            "height REAL, name TEXT, raw BLOB",
            "INSERT INTO buildings (height, name, raw) VALUES (0, '', x'')",
            "INSERT INTO buildings (height, name, raw) VALUES (NULL, ' ', NULL)",
            "INSERT INTO buildings (height, name, raw) VALUES (12.5, 'NULL', x'01')",
            "INSERT INTO buildings (height, name, raw) VALUES (7, NULL, NULL)",
            "INSERT INTO buildings (height, name, raw) VALUES (x'', x'', zeroblob(0))");
    // binary values are present, also empty ones and in columns not declared BLOB
    assertValue(run(gpkg, "height"), "0.8", "5", "4");
    assertValue(run(gpkg, "name"), "0.6", "5", "3");
    assertValue(run(gpkg, "raw"), "0.6", "5", "3");
  }

  @Test
  void theGeometryColumnIsCountedWithoutParsing() throws Exception {
    Path gpkg =
        TestGeoPackages.buildings(
            temp.resolve("g.gpkg"),
            "height REAL",
            "INSERT INTO buildings (geom, height) VALUES (x'00', 1)",
            "INSERT INTO buildings (geom, height) VALUES (NULL, 1)",
            "INSERT INTO buildings (geom, height) VALUES ('not a geometry', 1)");
    assertValue(run(gpkg, "geom"), "0.666666666666", "3", "2");
  }

  @Test
  void attributesTablesAreDatasetsToo() throws Exception {
    Path gpkg =
        TestGeoPackages.create(
            temp.resolve("a.gpkg"),
            TestGeoPackages.APPLICATION_ID,
            "CREATE TABLE owners (id INTEGER PRIMARY KEY, name TEXT)",
            "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('owners', 'attributes')",
            "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('tiles', 'tiles')",
            "INSERT INTO owners (name) VALUES ('a'), (NULL)");
    assertValue(run(gpkg, "name"), "0.5", "2", "1");
  }

  // ------------------------------------------------------------------------------ AC-11, AC-15

  @Test
  void theAttributeIsMatchedExactlyAndAMissingColumnIsAnError() throws Exception {
    Path csv = harness.file("b.csv", "id,Height\n1,2\n");
    assertRefused(run(csv, "height"), ExecutionStatus.ERROR, CheckLimitation.ATTRIBUTE_NOT_FOUND);
    assertRefused(run(csv, "Height "), ExecutionStatus.ERROR, CheckLimitation.ATTRIBUTE_NOT_FOUND);
    assertValue(run(csv, "Height"), "1", "1", "1");
    Path gpkg = TestGeoPackages.buildings(temp.resolve("b.gpkg"), "height REAL");
    assertRefused(run(gpkg, "Height"), ExecutionStatus.ERROR, CheckLimitation.ATTRIBUTE_NOT_FOUND);
  }

  @Test
  void aDatasetWithoutRecordsIsInconclusive() throws Exception {
    CheckResult.Measurement csv = run(harness.file("e.csv", "id,height\n"), "height");
    assertThat(csv.status()).isEqualTo(ExecutionStatus.INCONCLUSIVE);
    assertThat(csv.value()).isNull();
    assertThat(detail(csv, "eligibleRecords")).isEqualTo("0");
    CheckResult.Measurement gpkg =
        run(TestGeoPackages.buildings(temp.resolve("e.gpkg"), "height REAL"), "height");
    assertThat(gpkg.status()).isEqualTo(ExecutionStatus.INCONCLUSIVE);
    assertThat(gpkg.value()).isNull();
  }

  // ------------------------------------------------------------------------------ AC-4 to AC-9

  @Test
  void theFormatIsDetectedFromTheContentNotTheName() throws Exception {
    Path csvNamedGpkg = harness.file("data.gpkg", "id,height\n1,2\n");
    assertValue(run(csvNamedGpkg, "height"), "1", "1", "1");
    Path gpkgNamedCsv =
        TestGeoPackages.buildings(
            temp.resolve("data.csv"), "height REAL", "INSERT INTO buildings (height) VALUES (1)");
    assertValue(run(gpkgNamedCsv, "height"), "1", "1", "1");
  }

  @Test
  void aByteOrderMarkIsSkipped() throws Exception {
    assertValue(run(harness.file("bom.csv", "﻿id,height\n1,2\n"), "id"), "1", "1", "1");
  }

  @Test
  void quotedFieldsWithCommasAndLineBreaksAreOneField() throws Exception {
    String csv = "id,note\r\n1,\"a, b\"\r\n2,\"line\nbreak\"\r\n3,\r\n";
    assertValue(run(harness.file("q.csv", csv), "note"), "0.666666666666", "3", "2");
  }

  @Test
  void anEmptyLineInAOneColumnFileIsARecordWithAMissingValue() throws Exception {
    // RFC 4180: an empty line is a record with one empty field; the final line break is no record
    assertValue(run(harness.file("one.csv", "h\n1\n\n2\n"), "h"), "0.666666666666", "3", "2");
    assertValue(run(harness.file("end.csv", "h\n1\n2\n\n"), "h"), "0.666666666666", "3", "2");
    assertValue(run(harness.file("crlf.csv", "h\r\n1\r\n\r\n2"), "h"), "0.666666666666", "3", "2");
  }

  @Test
  void anEmptyLineInAMultiColumnFileIsUnreadable() throws Exception {
    // EC-2: an empty line is a row with fewer fields than the header
    assertRefused(
        run(harness.file("blank.csv", "id,h\n1,1\n\n2,2\n"), "h"),
        ExecutionStatus.ERROR,
        CheckLimitation.UNREADABLE_DATASET);
    assertRefused(
        run(harness.file("tail.csv", "id,h\n1,1\n\n"), "h"),
        ExecutionStatus.ERROR,
        CheckLimitation.UNREADABLE_DATASET);
  }

  @Test
  void aDirectorySnapshotIsNotExecuted() throws Exception {
    Path dir = Files.createDirectories(temp.resolve("snapshot"));
    Files.writeString(dir.resolve("a.csv"), "id\n1\n");
    assertRefused(
        run(dir, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.UNSUPPORTED_SNAPSHOT);
  }

  @Test
  void binaryFilesAndOtherSqliteFilesAreUnsupported() throws Exception {
    Path binary = Files.write(temp.resolve("x.bin"), new byte[] {(byte) 0xFF, 0x00, (byte) 0xC3});
    assertRefused(
        run(binary, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.UNSUPPORTED_FORMAT);
    Path sqlite =
        TestGeoPackages.create(
            temp.resolve("plain.sqlite"),
            0,
            "CREATE TABLE t (id INTEGER PRIMARY KEY, blob BLOB)",
            "INSERT INTO t (blob) VALUES (x'FFFE00')");
    assertRefused(
        run(sqlite, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.UNSUPPORTED_FORMAT);
    Path truncatedUtf8 = Files.write(temp.resolve("t.csv"), new byte[] {'a', '\n', (byte) 0xE2});
    assertRefused(
        run(truncatedUtf8, "a"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.UNSUPPORTED_FORMAT);
  }

  @Test
  void geoPackagesWithoutExactlyOneDatasetAreAmbiguous() throws Exception {
    Path none = TestGeoPackages.create(temp.resolve("none.gpkg"), TestGeoPackages.APPLICATION_ID);
    assertRefused(run(none, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.AMBIGUOUS_DATASET);
    Path two =
        TestGeoPackages.buildings(
            temp.resolve("two.gpkg"),
            "height REAL",
            "CREATE TABLE owners (id INTEGER PRIMARY KEY)",
            "INSERT INTO gpkg_contents (table_name, data_type) VALUES ('owners', 'attributes')");
    assertRefused(run(two, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.AMBIGUOUS_DATASET);
    Path noContents = temp.resolve("nocontents.gpkg");
    TestGeoPackages.create(noContents, 0x47503130, "DROP TABLE gpkg_contents");
    assertRefused(
        run(noContents, "id"), ExecutionStatus.NOT_EXECUTED, CheckLimitation.AMBIGUOUS_DATASET);
  }

  @Test
  void malformedCsvIsUnreadableNeverZero() throws Exception {
    String[] malformed = {
      "id,id\n1,2\n", // EC-1 duplicate header names
      "id,height\n1,2,3\n", // EC-2 more fields
      "id,height\n1\n", // EC-2 fewer fields
      "id,height\n1,\"open\n", // unclosed quote
      "", // no header row
      "\n\n"
    };
    for (int i = 0; i < malformed.length; i++) {
      assertRefused(
          run(harness.file("m" + i + ".csv", malformed[i]), "id"),
          ExecutionStatus.ERROR,
          CheckLimitation.UNREADABLE_DATASET);
    }
  }

  @Test
  void aCorruptGeoPackageIsUnreadable() throws Exception {
    Path gpkg =
        TestGeoPackages.buildings(
            temp.resolve("c.gpkg"), "height REAL", "INSERT INTO buildings (height) VALUES (1)");
    byte[] bytes = Files.readAllBytes(gpkg);
    for (int i = 100; i < bytes.length; i++) {
      bytes[i] = (byte) 0xA5;
    }
    Path corrupt = Files.write(temp.resolve("corrupt.gpkg"), bytes);
    assertRefused(
        run(corrupt, "height"), ExecutionStatus.ERROR, CheckLimitation.UNREADABLE_DATASET);
  }

  @Test
  void aJsonDocumentIsReadAsCsvAndNeverGuessedFurther() throws Exception {
    // EC-7: a one-column CSV whose header is the first line
    Path json = harness.file("doc.json", "{\n\"a\": 1\n}\n");
    assertRefused(run(json, "{"), ExecutionStatus.ERROR, CheckLimitation.UNREADABLE_DATASET);
    assertRefused(run(json, "a"), ExecutionStatus.ERROR, CheckLimitation.ATTRIBUTE_NOT_FOUND);
    Path oneColumn = harness.file("list.json", "[\n1\n2\n]\n");
    assertValue(run(oneColumn, "["), "1", "3", "3");
  }
}
