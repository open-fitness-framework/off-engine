package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.OffEngineInfo;
import picocli.CommandLine;

/** PROJ-10 AC-14 to AC-17: the off-conformance issuer adapter. */
class ConformanceCommandTest {

  static final String ISSUER = "https://issuer-a.example";
  static final String REPORT_ID = "https://issuer-a.example/reports/baseline";

  /** Does not follow the OFE's naming rule {@code <issuer>#key-<yyyymmdd>-<hex>} (AC-16). */
  static final String KID = "https://keys.example/test-only/issuer-a#k1";

  @TempDir Path dir;

  private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  private String err = "";
  private Path caseDir = Path.of("");
  private ECPublicKey publicKey;
  private Map<String, JsonValue> inputs = new LinkedHashMap<>();
  private Map<String, JsonValue> jwk = new LinkedHashMap<>();
  private byte[] body = new byte[0];

  ConformanceCommandTest() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    KeyPair pair = generator.generateKeyPair();
    publicKey = (ECPublicKey) pair.getPublic();
    jwk.put("kty", new JsonString("EC"));
    jwk.put("crv", new JsonString("P-256"));
    jwk.put("x", new JsonString(b64(publicKey.getW().getAffineX())));
    jwk.put("y", new JsonString(b64(publicKey.getW().getAffineY())));
    jwk.put("d", new JsonString(b64(((ECPrivateKey) pair.getPrivate()).getS())));
  }

  @BeforeEach
  void caseInputs() throws IOException {
    caseDir = Files.createDirectory(dir.resolve("case"));
    body = reportBody();
    inputs.put("id", new JsonString(REPORT_ID));
    inputs.put("issuer", new JsonString(ISSUER));
    inputs.put("validFrom", new JsonString("2026-06-10T10:00:00Z"));
    inputs.put("validUntil", new JsonString("2027-06-10T10:00:00Z"));
    inputs.put("kid", new JsonString(KID));
  }

  /** The Appendix A report body (the credential's {@code offReport}), as JCS. */
  private static byte[] reportBody() throws IOException {
    try (InputStream in =
        ConformanceCommandTest.class.getResourceAsStream(
            "/binding/appendix-a-report.credential.json")) {
      assertThat(in).isNotNull();
      JsonObject credential = (JsonObject) OffJson.parse(in.readAllBytes()).value();
      JsonObject subject =
          (JsonObject) Objects.requireNonNull(credential.members().get("credentialSubject"));
      return Jcs.write(Objects.requireNonNull(subject.members().get("offReport"))).value();
    }
  }

  private static String b64(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }

  /** Writes the case: body, key, artifact index and case.json. */
  private void writeCase(byte[] keyBytes, byte @Nullable [] indexedKeyBytes) throws IOException {
    Files.write(caseDir.resolve("report-body.json"), body);
    Files.createDirectories(caseDir.resolve("keys"));
    Path keyFile = caseDir.resolve("keys/TEST-ONLY.private.jwk.json");
    Files.write(keyFile, keyBytes);
    // the suite's copies are world-readable; the permission check must not apply (AC-16)
    Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-r--r--"));
    ArtifactRef bodyRef = new ArtifactRef(REPORT_ID, Digests.sha256(body));
    ArtifactRef keyRef =
        new ArtifactRef(
            "https://keys.example/test-only/issuer-a",
            Digests.sha256(indexedKeyBytes == null ? keyBytes : indexedKeyBytes));
    List<JsonValue> entries = new ArrayList<>();
    entries.add(entry(bodyRef, "report-body.json"));
    entries.add(entry(keyRef, "keys/TEST-ONLY.private.jwk.json"));
    Files.write(
        caseDir.resolve("artifacts.json"),
        Jcs.write(new JsonObject(Map.of("artifacts", new JsonArray(entries)))).value());
    inputs.putIfAbsent("reportBody", bodyRef.toJson());
    inputs.putIfAbsent("privateKey", keyRef.toJson());
    Map<String, JsonValue> kase = new LinkedHashMap<>();
    kase.put("id", new JsonString("issuer-test-001"));
    kase.put("class", new JsonString("core-issuer"));
    kase.put("inputs", new JsonObject(inputs));
    Files.write(caseDir.resolve("case.json"), Jcs.write(new JsonObject(kase)).value());
  }

  private void writeCase() throws IOException {
    writeCase(jwkBytes(), null);
  }

  private byte[] jwkBytes() {
    return Jcs.write(new JsonObject(jwk)).value();
  }

  private static JsonValue entry(ArtifactRef ref, String path) {
    Map<String, JsonValue> members = new LinkedHashMap<>(ref.toJson().members());
    members.put("path", new JsonString(path));
    return new JsonObject(members);
  }

  private int run(String... args) {
    StringWriter e = new StringWriter();
    CommandLine cli =
        Ofe.commandLine(
            new Ofe(
                stdout,
                Map.of(),
                Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC),
                new SecureRandom()));
    cli.setErr(new PrintWriter(e, true));
    cli.setOut(new PrintWriter(new StringWriter(), true));
    int code = cli.execute(args);
    err = e.toString();
    return code;
  }

  private int sign() {
    return run(
        "conformance",
        "sign",
        "--case",
        caseDir.toString(),
        "--out",
        dir.resolve("result.jws").toString());
  }

  @Test
  void infoDescribesTheIssuerAdapter() throws IOException {
    Path out = dir.resolve("info.json");

    assertThat(run("conformance", "info", "--out", out.toString())).isEqualTo(0);

    byte[] bytes = Files.readAllBytes(out);
    JsonValue info = OffJson.parse(bytes).value();
    assertThat(bytes).isEqualTo(Jcs.write(info).value());
    Map<String, JsonValue> members = ((JsonObject) info).members();
    assertThat(members.get("name")).isEqualTo(new JsonString("off-engine"));
    assertThat(members.get("version")).isEqualTo(new JsonString(OffEngineInfo.version()));
    assertThat(Jcs.write(Objects.requireNonNull(members.get("protocolVersion"))).value())
        .isEqualTo("1".getBytes(StandardCharsets.US_ASCII));
    assertThat(members.get("specVersion")).isEqualTo(new JsonString("0.3-draft"));
    assertThat(members.get("classes"))
        .isEqualTo(new JsonArray(List.of(new JsonString("core-issuer"))));
    assertThat(members.get("extensions")).isEqualTo(new JsonArray(List.of()));
    assertThat(members.get("genericSupport")).isEqualTo(new JsonString("none"));
    List<String> ids =
        ((JsonArray) Objects.requireNonNull(members.get("supportedDefinitions")))
            .elements().stream().map(v -> ArtifactRef.read(v).value().id()).toList();
    assertThat(ids)
        .containsExactly(
            "https://open-fitness-framework.org/defs/attribute-completeness/1.0",
            "https://open-fitness-framework.org/defs/schema-conformity/1.0");
    assertThat(stdout.toByteArray()).isEmpty();
  }

  @Test
  void signWritesTheCompactJwsOfTheCase() throws IOException {
    writeCase();

    assertThat(sign()).as(err).isEqualTo(0);

    byte[] jws = Files.readAllBytes(dir.resolve("result.jws"));
    String text = new String(jws, StandardCharsets.US_ASCII);
    assertThat(text).matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    assertThat(jws[jws.length - 1]).isNotEqualTo((byte) '\n');
    JsonObject header =
        (JsonObject)
            OffJson.parse(Base64.getUrlDecoder().decode(text.substring(0, text.indexOf('.'))))
                .value();
    assertThat(header.members())
        .containsEntry("alg", new JsonString("ES256"))
        .containsEntry("typ", new JsonString("vc+jwt"))
        .containsEntry("cty", new JsonString("vc"))
        .containsEntry("kid", new JsonString(KID))
        .hasSize(4);
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(jws, InMemoryKeyLookup.of(ISSUER, KID, P256PublicKey.of(publicKey)));
    assertThat(verified.violations()).isEmpty();
    assertThat(verified.value().credential().id()).isEqualTo(REPORT_ID);
    assertThat(verified.value().credential().issuer()).isEqualTo(ISSUER);
    assertThat(Jcs.write(verified.value().credential().offReport().toJson()).value())
        .isEqualTo(body);
    assertThat(stdout.toByteArray()).isEmpty();
  }

  @Test
  void signWithoutValidUntil() throws IOException {
    inputs.remove("validUntil");
    writeCase();

    assertThat(sign()).as(err).isEqualTo(0);
  }

  @Test
  void anAlgOtherThanEs256IsRejected() throws IOException {
    jwk.put("alg", new JsonString("ES384"));
    writeCase();

    assertThat(sign()).isEqualTo(2);
    assertThat(err).contains("UNSUPPORTED_ALGORITHM");
  }

  @Test
  void anAlgOfEs256AndAnOwnKidAreAccepted() throws IOException {
    jwk.put("alg", new JsonString("ES256"));
    jwk.put("kid", new JsonString("https://other.example#key-20260101-abcd"));
    writeCase();

    assertThat(sign()).as(err).isEqualTo(0);
  }

  @Test
  void aKeyOfAnotherCurveIsRejected() throws IOException {
    jwk.put("crv", new JsonString("P-384"));
    writeCase();

    assertThat(sign()).isEqualTo(2);
    assertThat(err).contains("crv must be");
  }

  @Test
  void aPrivatePartNotMatchingThePublicKeyIsRejected() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    jwk.put(
        "d", new JsonString(b64(((ECPrivateKey) generator.generateKeyPair().getPrivate()).getS())));
    writeCase();

    assertThat(sign()).isEqualTo(2);
    assertThat(err).doesNotContain(((JsonString) jwk.get("d")).value());
  }

  @Test
  void aKeyWithoutPrivatePartIsRejected() throws IOException {
    jwk.remove("d");
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  @Test
  void aMissingInputIsACaseError() throws IOException {
    inputs.remove("kid");
    writeCase();

    assertThat(sign()).isEqualTo(2);
    assertThat(err).contains("/inputs/kid is missing");
  }

  @Test
  void aDigestMismatchIsACaseError() throws IOException {
    writeCase(jwkBytes(), "other bytes".getBytes(StandardCharsets.US_ASCII));

    assertThat(sign()).isEqualTo(2);
    assertThat(err).contains("/inputs/privateKey");
  }

  @Test
  void anInputNotInTheIndexIsACaseError() throws IOException {
    inputs.put(
        "reportBody",
        new ArtifactRef("https://elsewhere.example/body", Digests.sha256(new byte[] {1})).toJson());
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  @Test
  void aMissingCaseFileIsACaseError() {
    assertThat(sign()).isEqualTo(2);
    assertThat(err).contains("case.json is missing");
  }

  @Test
  void anInvalidTimestampIsACaseError() throws IOException {
    inputs.put("validFrom", new JsonString("yesterday"));
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  @Test
  void anInvalidReportBodyIsACaseError() throws IOException {
    body = "{\"specVersion\":\"0.3-draft\"}".getBytes(StandardCharsets.UTF_8);
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  @Test
  void anIndexOutsideTheCaseIsACaseError() throws IOException {
    inputs.put("artifacts", new JsonString("../artifacts.json"));
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  @Test
  void anIndexInASubdirectoryIsRead() throws IOException {
    writeCase();
    Path sub = Files.createDirectory(caseDir.resolve("sub"));
    Files.move(caseDir.resolve("artifacts.json"), sub.resolve("artifacts.json"));
    // paths in the index are relative to its own directory
    Files.move(caseDir.resolve("report-body.json"), sub.resolve("report-body.json"));
    Files.move(caseDir.resolve("keys"), sub.resolve("keys"));
    inputs.put("artifacts", new JsonString("sub/artifacts.json"));
    rewriteCaseFile();

    assertThat(sign()).as(err).isEqualTo(0);
  }

  @Test
  void anIssuerThatIsNotHttpsIsACaseError() throws IOException {
    inputs.put("issuer", new JsonString("http://issuer-a.example"));
    writeCase();

    assertThat(sign()).isEqualTo(2);
  }

  private void rewriteCaseFile() throws IOException {
    Map<String, JsonValue> kase = new LinkedHashMap<>();
    kase.put("id", new JsonString("issuer-test-001"));
    kase.put("inputs", new JsonObject(inputs));
    Files.write(caseDir.resolve("case.json"), Jcs.write(new JsonObject(kase)).value());
  }
}
