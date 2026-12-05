package org.openfitnessframework.off.engine.keys;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;

/** Reading and writing private JWKs. Messages never quote the file content. */
final class PrivateJwks {

  private static final byte[] SELF_TEST_INPUT =
      "OFF Engine signer self-test".getBytes(StandardCharsets.US_ASCII);

  private PrivateJwks() {}

  /**
   * Reads and checks a private JWK.
   *
   * @param bytes the file content
   * @param file the file, for messages
   * @param issuer the configured issuer
   */
  static Checked<SigningKey> read(byte[] bytes, Path file, String issuer) {
    return read(bytes, file, issuer, null);
  }

  /**
   * Reads and checks a test-only private JWK handed in by a conformance case (PROJ-10 AC-16): the
   * case dictates the {@code kid}, so the key's own {@code kid} and the naming rule are not
   * checked, and a missing {@code alg} is accepted (the suite's keys carry none). Every other check
   * applies: {@code kty} EC, {@code crv} P-256, {@code alg} ES256 if present, {@code d} present and
   * matching {@code x}/{@code y} (self-test signature).
   *
   * @param bytes the file content
   * @param file the file, for messages
   * @param kid the key id the case dictates
   */
  static Checked<SigningKey> readCaseKey(byte[] bytes, Path file, String kid) {
    return read(bytes, file, null, kid);
  }

  /**
   * Reads a private JWK; with {@code caseKid} set, the conformance case rules apply instead of the
   * issuer's naming rule.
   */
  private static Checked<SigningKey> read(
      byte[] bytes, Path file, @Nullable String issuer, @Nullable String caseKid) {
    String source = "file " + file;
    String text = new String(bytes, StandardCharsets.UTF_8);
    if (text.strip().startsWith("-----BEGIN")) {
      return Checked.failed(
          OfeCode.INVALID_KEY,
          source,
          "the key file is a PEM key, not a private JWK; convert it with"
              + " ofe keys import --pem <file> --issuer <uri> --out <file>");
    }
    var parsed = OffJson.parse(bytes);
    if (!parsed.isValid() || !(parsed.value() instanceof JsonObject object)) {
      return Checked.failed(
          OfeCode.INVALID_KEY, source, "the key file is not a private JWK (a strict JSON object)");
    }
    Map<String, JsonValue> members = object.members();
    List<Problem> problems = new ArrayList<>();
    String kty = JsonMembers.text(members, "kty");
    if (!"EC".equals(kty)) {
      problems.add(new Problem(OfeCode.INVALID_KEY, source, "kty must be \"EC\""));
    }
    String crv = JsonMembers.text(members, "crv");
    if (!"P-256".equals(crv)) {
      problems.add(new Problem(OfeCode.INVALID_KEY, source, "crv must be \"P-256\""));
    }
    String alg = JsonMembers.text(members, "alg");
    if (alg == null && caseKid == null) {
      problems.add(new Problem(OfeCode.INVALID_KEY, source, "alg is missing; it must be ES256"));
    } else if (alg != null && !"ES256".equals(alg)) {
      problems.add(
          new Problem(
              OfeCode.UNSUPPORTED_ALGORITHM,
              source,
              "alg is \"" + JsonMembers.printable(alg) + "\"; only ES256 is supported"));
    }
    if (!members.containsKey("d")) {
      problems.add(
          new Problem(
              OfeCode.INVALID_KEY,
              source,
              "the private member d is missing; the key file must hold a private key"));
    }
    String kid = caseKid != null ? caseKid : JsonMembers.text(members, "kid");
    // a case dictates the kid; then the key's own kid member and the naming rule do not apply
    if (caseKid == null) {
      if (kid == null || kid.isEmpty()) {
        problems.add(new Problem(OfeCode.INVALID_KEY, source, "kid is missing or not a string"));
      } else if (!kid.startsWith(issuer + "#")) {
        problems.add(
            new Problem(
                OfeCode.KID_ISSUER_MISMATCH,
                source,
                "kid \""
                    + JsonMembers.printable(kid)
                    + "\" does not start with \""
                    + issuer
                    + "#\"; a new issuer needs a new key"));
      }
    }
    if (!problems.isEmpty() || kid == null) {
      return Checked.failed(problems);
    }
    SoftwareSigner signer;
    try {
      signer = SoftwareSigner.fromJwk(text);
    } catch (IllegalArgumentException e) {
      // off-core's messages name members only, never values.
      return Checked.failed(
          OfeCode.INVALID_KEY, source, "the key is not a valid P-256 key: " + e.getMessage());
    }
    if (!selfTest(signer)) {
      return Checked.failed(
          OfeCode.SIGNER_SELF_TEST_FAILED,
          source,
          "a test signature made with the key does not verify with its public key");
    }
    return Checked.ok(new SigningKey(file, kid, signer));
  }

  /** Signs a test input and verifies it with the public key (JDK, IEEE P1363 format). */
  static boolean selfTest(SoftwareSigner signer) {
    try {
      byte[] signature = signer.sign(SELF_TEST_INPUT);
      Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
      verifier.initVerify(signer.p256PublicKey().toEcPublicKey());
      verifier.update(SELF_TEST_INPUT);
      return verifier.verify(signature);
    } catch (GeneralSecurityException | RuntimeException e) {
      return false;
    }
  }

  /**
   * Builds the bytes of a private JWK (JCS). The caller writes them to a file and drops them.
   *
   * @param kid the key id
   * @param publicKey the public key
   * @param d the private scalar
   */
  static byte[] bytes(String kid, P256PublicKey publicKey, BigInteger d) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("kty", new JsonString("EC"));
    members.put("crv", new JsonString("P-256"));
    members.put("x", new JsonString(publicKey.x()));
    members.put("y", new JsonString(publicKey.y()));
    members.put("d", new JsonString(base64Url32(d)));
    members.put("kid", new JsonString(kid));
    members.put("alg", new JsonString("ES256"));
    return Jcs.write(new JsonObject(members)).value();
  }

  private static String base64Url32(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }
}
