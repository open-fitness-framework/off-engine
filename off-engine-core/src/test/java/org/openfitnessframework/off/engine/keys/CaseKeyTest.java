package org.openfitnessframework.off.engine.keys;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

/** PROJ-10 AC-16: test-only keys handed in by an off-conformance case. */
class CaseKeyTest {

  static final String CASE_KID = "https://keys.example/test-only/issuer-a#k1";
  static final Path FILE = Path.of("/inputs/privateKey");

  private final KeyStore store =
      new KeyStore(
          Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC), new SecureRandom());

  private Checked<SigningKey> load(Map<String, String> members) {
    return store.loadCaseKey(
        TestKeys.json(members).getBytes(StandardCharsets.UTF_8), FILE, CASE_KID);
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  /** The suite's key files: no kid, no alg. */
  private static Map<String, String> suiteKey(TestKeys keys) {
    Map<String, String> members = keys.members("unused");
    members.remove("kid");
    members.remove("alg");
    return members;
  }

  @Test
  void theCaseDictatesTheKidAndNoAlgIsNeeded() {
    TestKeys keys = TestKeys.p256();

    Checked<SigningKey> key = load(suiteKey(keys));

    assertThat(key.problems()).isEmpty();
    assertThat(key.value().kid()).isEqualTo(CASE_KID);
    assertThat(key.value().publicKey()).isEqualTo(keys.publicKey);
  }

  @Test
  void theKeysOwnKidAndTheNamingRuleAreIgnored() {
    Map<String, String> members = TestKeys.p256().members("https://elsewhere.example#key-1");

    Checked<SigningKey> key = load(members);

    assertThat(key.problems()).isEmpty();
    assertThat(key.value().kid()).isEqualTo(CASE_KID);
  }

  @Test
  void anAlgOtherThanEs256IsRejected() {
    Map<String, String> members = suiteKey(TestKeys.p256());
    members.put("alg", "ES384");

    assertThat(codes(load(members))).containsExactly(OfeCode.UNSUPPORTED_ALGORITHM);
  }

  @Test
  void anotherCurveIsRejected() {
    Map<String, String> members = suiteKey(TestKeys.p256());
    members.put("crv", "P-384");

    assertThat(codes(load(members))).contains(OfeCode.INVALID_KEY);
  }

  @Test
  void aPrivatePartOfAnotherKeyIsRejected() {
    Map<String, String> members = suiteKey(TestKeys.p256());
    members.put("d", TestKeys.p256().d);

    Checked<SigningKey> key = load(members);

    assertThat(key.isOk()).isFalse();
    assertThat(key.problems().toString()).doesNotContain(members.get("d"));
  }

  @Test
  void aMissingPrivatePartIsRejected() {
    Map<String, String> members = suiteKey(TestKeys.p256());
    members.remove("d");

    assertThat(codes(load(members))).contains(OfeCode.INVALID_KEY);
  }

  @Test
  void anOversizedKeyIsRejected() {
    byte[] huge = new byte[(int) KeyStore.MAX_KEY_FILE_SIZE + 1];

    assertThat(codes(store.loadCaseKey(huge, FILE, CASE_KID))).containsExactly(OfeCode.INVALID_KEY);
  }

  @Test
  void theConfiguredKeyStillNeedsItsAlgAndKid() throws Exception {
    // the relaxed rules apply to case keys only (PROJ-5 AC-10 unchanged)
    Map<String, String> members = suiteKey(TestKeys.p256());
    Path file =
        TestKeys.writeFile(
            java.nio.file.Files.createTempFile("ofe-key", ".jwk"), TestKeys.json(members));
    try {
      Checked<SigningKey> key = store.loadSigningKey(file, "https://issuer.example");

      assertThat(key.isOk()).isFalse();
      assertThat(key.problems().toString()).contains("alg is missing").contains("kid is missing");
    } finally {
      java.nio.file.Files.delete(file);
    }
  }
}
