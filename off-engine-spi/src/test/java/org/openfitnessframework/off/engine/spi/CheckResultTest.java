package org.openfitnessframework.off.engine.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;

class CheckResultTest {

  private static final JsonObject DETAILS = new JsonObject(Map.of("n", new JsonString("x")));
  private static final EvidenceFile FILE =
      new EvidenceFile("a.txt", "text/plain", EvidenceRole.LOG);

  @Test
  void testResults() {
    CheckResult.Test passed = CheckResult.test(Outcome.PASSED);
    assertThat(passed.outcome()).isEqualTo(Outcome.PASSED);
    assertThat(passed.reason()).isNull();
    assertThat(passed.details()).isNull();
    assertThat(passed.evidence()).isEmpty();
    assertThat(passed.limitations()).isEmpty();
    CheckResult.Test full =
        passed.withDetails(DETAILS).withEvidence(List.of(FILE)).withLimitations(List.of("l"));
    assertThat(full.details()).isEqualTo(DETAILS);
    assertThat(full.evidence()).containsExactly(FILE);
    assertThat(full.limitations()).containsExactly("l");
    CheckResult.Test cantTell = CheckResult.cantTell(ResultReason.INCONCLUSIVE);
    assertThat(cantTell.outcome()).isEqualTo(Outcome.CANT_TELL);
    assertThat(cantTell.reason()).isEqualTo(ResultReason.INCONCLUSIVE);
  }

  @Test
  void measurementResults() {
    TypedValue value = new TypedValue(ValueType.STRING, "v", null);
    CheckResult.Measurement completed = CheckResult.completed(value);
    assertThat(completed.status()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(completed.value()).isEqualTo(value);
    CheckResult.Measurement full =
        completed.withDetails(DETAILS).withEvidence(List.of(FILE)).withLimitations(List.of("l"));
    assertThat(full.details()).isEqualTo(DETAILS);
    assertThat(full.evidence()).containsExactly(FILE);
    assertThat(full.limitations()).containsExactly("l");
    CheckResult.Measurement inconclusive = CheckResult.measurement(ExecutionStatus.INCONCLUSIVE);
    assertThat(inconclusive.value()).isNull();
    assertThat(inconclusive.status()).isEqualTo(ExecutionStatus.INCONCLUSIVE);
  }

  @Test
  void resultsAreImmutableCopies() {
    List<String> lines = new ArrayList<>(List.of("a"));
    CheckResult.Test result = CheckResult.test(Outcome.PASSED).withLimitations(lines);
    lines.add("b");
    assertThat(result.limitations()).containsExactly("a");
    assertThatThrownBy(() -> result.limitations().add("c"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void contextIsReadOnly() {
    AssertionDefinition definition =
        AssertionDefinition.builder()
            .id("https://example.org/def")
            .version("1")
            .kind(RecordKind.TEST)
            .name("n")
            .assessedProperty("p")
            .parameterSchema(new JsonObject(Map.of()))
            .interpretation("i")
            .indeterminateCases(List.of())
            .build()
            .value();
    ArtifactRef ref = new ArtifactRef("https://example.org/def", Digests.sha256(new byte[0]));
    List<String> files = new ArrayList<>(List.of("a.csv"));
    CheckContext context =
        new CheckContext(
            Path.of("snapshot"),
            files,
            new JsonObject(Map.of()),
            ref,
            definition,
            null,
            Path.of("out"),
            Instant.EPOCH);
    files.add("b.csv");
    assertThat(context.files()).containsExactly("a.csv");
    assertThat(context.checkConfiguration()).isEmpty();
    CheckContext configured =
        new CheckContext(
            Path.of("snapshot"),
            List.of(),
            new JsonObject(Map.of()),
            ref,
            definition,
            DETAILS,
            Path.of("out"),
            Instant.EPOCH);
    assertThat(configured.checkConfiguration()).contains(DETAILS);
    assertThat(configured.artifact(ref)).isEmpty();
    assertThat(ArtifactAccess.none().read(ref)).isEmpty();
    byte[] bytes = {1, 2, 3};
    CheckContext withArtifacts =
        new CheckContext(
            Path.of("snapshot"),
            List.of(),
            new JsonObject(Map.of()),
            ref,
            definition,
            null,
            Path.of("out"),
            Instant.EPOCH,
            wanted -> wanted.equals(ref) ? Optional.of(bytes.clone()) : Optional.empty());
    assertThat(withArtifacts.artifact(ref)).hasValueSatisfying(b -> assertThat(b).isEqualTo(bytes));
    assertThat(withArtifacts.artifact(new ArtifactRef("urn:other", ref.digest()))).isEmpty();
  }

  @Test
  void checkHasNoDefinitionPluginByDefault() throws Exception {
    Check check =
        new Check() {
          @Override
          public String id() {
            return "id";
          }

          @Override
          public String version() {
            return "1";
          }

          @Override
          public Set<ArtifactRef> definitions() {
            return Set.of();
          }

          @Override
          public @Nullable InputStream openDefinition(ArtifactRef definition) {
            return null;
          }

          @Override
          public CheckResult execute(CheckContext context) {
            return CheckResult.test(Outcome.PASSED);
          }
        };
    ArtifactRef ref = new ArtifactRef("https://example.org/def", Digests.sha256(new byte[0]));
    assertThat(check.definitionPlugin(ref)).isEmpty();
    assertThat(check.openDefinition(ref)).isNull();
  }
}
