package org.openfitnessframework.off.engine.evidence.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.TestResult;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.evidence.EvidenceSettings;
import org.openfitnessframework.off.engine.execution.AcceptedEvidence;
import org.openfitnessframework.off.engine.execution.internal.EvidenceFiles;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/**
 * PROJ-20 AC-20: evidence sealed by the check runner must still have its bytes when the OFE accepts
 * it and when it collects it.
 */
class EvidenceSealTest {

  private static final ArtifactRef DEF =
      new ArtifactRef("https://defs.example.org/x", Digests.sha256(new byte[0]));

  @TempDir Path temp;

  private static AssertionRecord record() {
    return new AssertionRecord(
        "a",
        RecordKind.TEST,
        DEF,
        TestDefinitions.json("{}"),
        null,
        new TestResult(Outcome.PASSED, null),
        null,
        null,
        null,
        List.of(),
        List.of());
  }

  private static EvidenceAssembly assembly() {
    Map<ConfigKey, String> values = new EnumMap<>(ConfigKey.class);
    values.put(ConfigKey.EVIDENCE_BASE_URL, "https://ofe.example.org/evidence/");
    return new EvidenceAssembly(
        EvidenceSettings.from(ConfigLoader.load(Map.of(), null, values).value()).value());
  }

  private AcceptedEvidence file(String content) throws Exception {
    Path file = Files.writeString(temp.resolve("e.txt"), content, StandardCharsets.UTF_8);
    return new AcceptedEvidence("e1", "e.txt", file, "text/plain", EvidenceRole.LOG, null);
  }

  private static String sha256(String text) {
    return Digests.sha256(text.getBytes(StandardCharsets.UTF_8)).value();
  }

  @Test
  void aFileChangedAfterItWasSealedIsADigestMismatchWhenCollected() throws Exception {
    AcceptedEvidence sealed = file("changed").sealed(sha256("original"));
    assertThat(assembly().limitCodes(record(), List.of(sealed)).codes())
        .containsExactly(ViolationCode.DIGEST_MISMATCH.name());

    AcceptedEvidence intact = file("original").sealed(sha256("original"));
    assertThat(assembly().limitCodes(record(), List.of(intact)).files()).hasSize(1);
    assertThat(assembly().limitCodes(record(), List.of(file("unsealed"))).files()).hasSize(1);
  }

  @Test
  void theSealsAreCheckedWhenTheOfeAcceptsTheFiles() throws Exception {
    AcceptedEvidence file = file("original");
    assertThat(EvidenceFiles.checkSeals(List.of(file), Map.of("e.txt", sha256("original"))).value())
        .singleElement()
        .extracting(AcceptedEvidence::sealedSha256)
        .isEqualTo(sha256("original"));
    assertThat(EvidenceFiles.checkSeals(List.of(file), Map.of("e.txt", sha256("other"))).isValid())
        .isFalse();
    // a file the runner did not seal (it was not there when the check reported)
    assertThat(EvidenceFiles.checkSeals(List.of(file), Map.of()).violations())
        .singleElement()
        .satisfies(v -> assertThat(v.code()).isEqualTo(ViolationCode.DIGEST_MISMATCH));
    assertThat(EvidenceFiles.sha256(temp.resolve("missing"))).isNull();
  }
}
