package org.openfitnessframework.off.engine.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.SigningKey;

/** The shared signing path of {@code assess} and {@code conformance sign} (PROJ-10 AC-15). */
class ReportSigningTest {

  static final String ISSUER = "https://issuer-a.example";
  static final String KID = "https://issuer-a.example#key-1";
  static final String ID = "https://issuer-a.example/reports/r1";
  static final Instant FROM = Instant.parse("2026-06-10T10:00:00Z");
  static final Instant UNTIL = Instant.parse("2027-06-10T10:00:00Z");

  private final SigningKey key;
  private final String jwk;

  ReportSigningTest() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    var pair = generator.generateKeyPair();
    ECPublicKey pub = (ECPublicKey) pair.getPublic();
    jwk =
        "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
            + b64(pub.getW().getAffineX())
            + "\",\"y\":\""
            + b64(pub.getW().getAffineY())
            + "\",\"d\":\""
            + b64(((ECPrivateKey) pair.getPrivate()).getS())
            + "\"}";
    key =
        new KeyStore(java.time.Clock.systemUTC(), new SecureRandom())
            .loadCaseKey(jwk.getBytes(StandardCharsets.UTF_8), Path.of("case-key"), KID)
            .value();
  }

  private static String b64(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  private static byte[] resource(String name) {
    try (java.io.InputStream in = ReportSigningTest.class.getResourceAsStream(name)) {
      return Objects.requireNonNull(in, name).readAllBytes();
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static FitnessReport body() {
    JsonObject credential =
        (JsonObject) OffJson.parse(resource("/binding/appendix-a-report.credential.json")).value();
    JsonObject subject =
        (JsonObject) Objects.requireNonNull(credential.members().get("credentialSubject"));
    return FitnessReport.read(Objects.requireNonNull(subject.members().get("offReport"))).value();
  }

  @Test
  void signsAndTheResultVerifiesWithTheKey() {
    Validation<IssuedReport> issued = ReportSigning.sign(body(), ID, ISSUER, FROM, UNTIL, key);

    assertThat(issued.violations()).isEmpty();
    byte[] jws = issued.value().jws();
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(jws, InMemoryKeyLookup.of(ISSUER, KID, key.publicKey()));
    assertThat(verified.violations()).isEmpty();
    assertThat(verified.value().credential()).isEqualTo(issued.value().credential());
    assertThat(verified.value().credential().validUntil()).isEqualTo(UNTIL);
    assertThat(issued.value().ref().id()).isEqualTo(ID);
  }

  @Test
  void withoutValidUntil() {
    Validation<IssuedReport> issued = ReportSigning.sign(body(), ID, ISSUER, FROM, null, key);

    assertThat(issued.violations()).isEmpty();
    assertThat(issued.value().credential().validUntil()).isNull();
  }

  @Test
  void invalidCredentialFieldsAreReturnedNotSigned() {
    Validation<IssuedReport> issued =
        ReportSigning.sign(body(), ID, "http://issuer-a.example", FROM, UNTIL, key);

    assertThat(issued.isValid()).isFalse();
  }

  @Test
  void validityInTheWrongOrderIsReturned() {
    Validation<IssuedReport> issued = ReportSigning.sign(body(), ID, ISSUER, UNTIL, FROM, key);

    assertThat(issued.isValid()).isFalse();
  }

  @Test
  void aKidThatIsNotHttpsIsRejectedBeforeSigning() throws Exception {
    SigningKey httpKid =
        new KeyStore(java.time.Clock.systemUTC(), new SecureRandom())
            .loadCaseKey(jwk.getBytes(StandardCharsets.UTF_8), Path.of("case-key"), "http://x#k")
            .value();

    assertThatThrownBy(() -> ReportSigning.sign(body(), ID, ISSUER, FROM, UNTIL, httpKid))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
