package org.openfitnessframework.off.engine.keys;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.SoftwareSigner;

/**
 * Test keys, generated at test time and never committed. Gives access to {@code d} so that tests
 * can search outputs for it.
 */
final class TestKeys {

  final KeyPair pair;
  final P256PublicKey publicKey;
  final String d;

  private TestKeys(String curve) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec(curve));
      pair = generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
    if (curve.equals("secp256r1")) {
      publicKey = SoftwareSigner.fromPkcs8(pair.getPrivate().getEncoded()).p256PublicKey();
      d = base64Url32(((ECPrivateKey) pair.getPrivate()).getS());
    } else {
      publicKey = new TestKeys("secp256r1").publicKey;
      d = "";
    }
  }

  static TestKeys p256() {
    return new TestKeys("secp256r1");
  }

  static TestKeys p384() {
    return new TestKeys("secp384r1");
  }

  /** The members of the private JWK; tests change them for broken variants. */
  Map<String, String> members(String kid) {
    Map<String, String> members = new LinkedHashMap<>();
    members.put("kty", "EC");
    members.put("crv", "P-256");
    members.put("x", publicKey.x());
    members.put("y", publicKey.y());
    members.put("d", d);
    members.put("kid", kid);
    members.put("alg", "ES256");
    return members;
  }

  static String json(Map<String, String> members) {
    return members.entrySet().stream()
        .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"")
        .collect(Collectors.joining(",", "{", "}"));
  }

  Path write(Path file, String kid) throws IOException {
    return writeFile(file, json(members(kid)));
  }

  static Path writeFile(Path file, String content) throws IOException {
    Files.writeString(file, content, StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    return file;
  }

  String pkcs8Pem() {
    return "-----BEGIN "
        + "PRIVATE KEY-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(pair.getPrivate().getEncoded())
        + "\n-----END "
        + "PRIVATE KEY-----\n";
  }

  static String base64Url32(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] fixed = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
  }
}
