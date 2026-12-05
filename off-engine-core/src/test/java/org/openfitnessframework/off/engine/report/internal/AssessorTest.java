package org.openfitnessframework.off.engine.report.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.TestResult;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.report.AssessFixture;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** Internals of the assessor: evidence removal (AC-22) and work directory failures. */
@SuppressWarnings("NullAway") // records of known kinds
class AssessorTest {

  @TempDir Path temp;

  private static final ArtifactRef DEF =
      new ArtifactRef("https://defs.example.org/x", Digests.sha256(new byte[0]));

  private static AssertionRecord record(String id, List<String> evidence) {
    return new AssertionRecord(
        id,
        RecordKind.TEST,
        DEF,
        TestDefinitions.json("{}"),
        null,
        new TestResult(Outcome.PASSED, null),
        null,
        null,
        null,
        evidence,
        List.of());
  }

  private static EvidenceItem item(String id) {
    return EvidenceItem.builder()
        .id(id)
        .resource(new ArtifactRef("https://ofe.example.org/e/" + id, Digests.sha256(new byte[0])))
        .href("https://ofe.example.org/e/" + id)
        .mediaType("text/plain")
        .role(EvidenceRole.LOG)
        .build()
        .value();
  }

  @Test
  void evidenceOnlyAReplacedRecordUsedIsRemoved() {
    AssertionRecord kept = record("a", List.of("shared"));
    AssertionRecord replaced =
        Assessor.replace(record("b", List.of("shared", "own")), List.of("X"));
    assertThat(replaced.evidence()).isEmpty();
    assertThat(replaced.result().outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(
            Assessor.keepReferenced(List.of(item("shared"), item("own")), List.of(kept, replaced)))
        .extracting(EvidenceItem::id)
        .containsExactly("shared");
  }

  @Test
  void measurementReplacementIsAnError() {
    AssertionRecord measurement =
        new AssertionRecord(
            "m",
            RecordKind.MEASUREMENT,
            DEF,
            TestDefinitions.json("{}"),
            null,
            null,
            ExecutionStatus.NOT_EXECUTED,
            null,
            null,
            List.of(),
            List.of());
    AssertionRecord replaced = Assessor.replace(measurement, List.of("INVALID_VALUE"));
    assertThat(replaced.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    assertThat(replaced.limitations()).singleElement().asString().contains("INVALID_VALUE");
  }

  @Test
  void unwritableWorkDirectoryIsAnInternalError() throws IOException {
    AssessFixture fixture = new AssessFixture(Files.createDirectories(temp.resolve("f")));
    Path data = fixture.data();
    AssessmentSetup base = fixture.setup(List.of(), Map.of());
    Path file = Files.writeString(temp.resolve("not-a-dir"), "x");
    AssessmentSetup setup =
        new AssessmentSetup(
            base.registry(),
            base.execution(),
            base.issuer(),
            base.signingKey(),
            null,
            base.artifactDirectories(),
            base.clock(),
            base.ids(),
            file.resolve("work"),
            base.evidence(),
            base.evidenceStore(),
            base.downloads());
    String json =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{\"assetId\":\"https://a.example\",\"representationId\":"
            + "\"https://a.example/r\",\"snapshotId\":\"https://a.example/s\",\"location\":"
            + "{\"path\":\""
            + data
            + "\"}},\"statements\":[{\"id\":\"a\",\"definition\":{\"id\":\""
            + DEF.id()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + DEF.digest().value()
            + "\"}},\"parameters\":{}}]}";
    Order order = Order.read(json.getBytes(StandardCharsets.UTF_8), temp).value();
    assertThatThrownBy(() -> OffEngine.create(setup).assess(order))
        .isInstanceOf(UncheckedIOException.class);
  }
}
