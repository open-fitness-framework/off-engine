package org.openfitnessframework.off.engine.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.IssuerConfig;

class KeyStoreTest {

  static final String ISSUER = "https://issuer.example";
  static final String KID = ISSUER + "#key-20261101-0a1b";
  static final Instant NOW = Instant.parse("2026-12-05T10:15:30Z");

  @TempDir Path dir;

  private final KeyStore store = new KeyStore(Clock.fixed(NOW, ZoneOffset.UTC), new SecureRandom());

  private static IssuerConfig config(@Nullable Path key, @Nullable Path history) {
    java.util.Map<ConfigKey, String> options = new java.util.EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.ISSUER, ISSUER);
    if (key != null) {
      options.put(ConfigKey.SIGNING_KEY, key.toString());
    }
    if (history != null) {
      options.put(ConfigKey.KEY_HISTORY, history.toString());
    }
    return IssuerConfig.from(ConfigLoader.load(Map.of(), null, options).value()).value();
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  private Checked<SigningKey> loadVariant(Map<String, String> members) throws IOException {
    Path file = TestKeys.writeFile(dir.resolve("variant.jwk"), TestKeys.json(members));
    return store.loadSigningKey(file, ISSUER);
  }

  // --- loading the signing key (AC-10, AC-12, AC-13) ---

  @Test
  void loadsAValidKeyAndItsSignerVerifies() throws Exception {
    TestKeys keys = TestKeys.p256();
    Path file = keys.write(dir.resolve("current.jwk"), KID);

    LoadedKeys loaded = store.load(config(file, null)).value();

    SigningKey key = loaded.current();
    assertThat(key.kid()).isEqualTo(KID);
    assertThat(key.file()).isEqualTo(file);
    assertThat(key.publicKey()).isEqualTo(keys.publicKey);
    assertThat(loaded.history().entries()).isEmpty();
    byte[] signature = key.signer().sign("data".getBytes(StandardCharsets.UTF_8));
    Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
    verifier.initVerify(keys.pair.getPublic());
    verifier.update("data".getBytes(StandardCharsets.UTF_8));
    assertThat(verifier.verify(signature)).isTrue();
    assertThat(key.toString()).contains(KID).doesNotContain(keys.d);
    assertThat(loaded.toString()).doesNotContain(keys.d);
    assertThat(
            PrivateJwks.selfTest(
                org.openfitnessframework.off.core.jose.SoftwareSigner.fromPkcs8(
                    keys.pair.getPrivate().getEncoded())))
        .isTrue();
  }

  @Test
  void refusesKeyFilesReadableByGroupOrOthers() throws IOException {
    Path file = TestKeys.p256().write(dir.resolve("current.jwk"), KID);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    Checked<SigningKey> key = store.loadSigningKey(file, ISSUER);
    assertThat(codes(key)).containsExactly(OfeCode.KEY_FILE_PERMISSIONS);
    assertThat(key.problems().get(0).source()).isEqualTo("file " + file);
  }

  @Test
  void followsSymbolicLinksAndChecksTheTarget() throws IOException {
    Path target = TestKeys.p256().write(dir.resolve("..data-current.jwk"), KID);
    Path link = Files.createSymbolicLink(dir.resolve("current.jwk"), target);
    Files.setPosixFilePermissions(link.getParent(), PosixFilePermissions.fromString("rwxr-xr-x"));
    assertThat(store.loadSigningKey(link, ISSUER).isOk()).isTrue();

    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r-----"));
    assertThat(codes(store.loadSigningKey(link, ISSUER)))
        .containsExactly(OfeCode.KEY_FILE_PERMISSIONS);
  }

  @Test
  void missingOrUnreadableKeyFile() throws IOException {
    assertThat(codes(store.loadSigningKey(dir.resolve("missing.jwk"), ISSUER)))
        .containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(store.loadSigningKey(dir, ISSUER))).containsExactly(OfeCode.INVALID_KEY);
    Path big = TestKeys.writeFile(dir.resolve("big.jwk"), "x".repeat(70_000));
    assertThat(codes(store.loadSigningKey(big, ISSUER))).containsExactly(OfeCode.INVALID_KEY);
    Path unreadable = TestKeys.p256().write(dir.resolve("unreadable.jwk"), KID);
    Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("-w-------"));
    if (!Files.isReadable(unreadable)) {
      assertThat(codes(store.loadSigningKey(unreadable, ISSUER)))
          .containsExactly(OfeCode.INVALID_KEY);
    }
  }

  @Test
  void noSigningKeyConfigured() {
    assertThat(codes(store.load(config(null, null)))).containsExactly(OfeCode.INVALID_KEY);
  }

  @Test
  void pemKeyFileGetsAHintToImport() throws IOException {
    Path file = TestKeys.writeFile(dir.resolve("current.pem"), TestKeys.p256().pkcs8Pem());
    Checked<SigningKey> key = store.loadSigningKey(file, ISSUER);
    assertThat(codes(key)).containsExactly(OfeCode.INVALID_KEY);
    assertThat(key.problems().get(0).message()).contains("ofe keys import");
  }

  @Test
  void refusesInvalidKeysWithDistinctCodes() throws IOException {
    TestKeys keys = TestKeys.p256();
    Map<String, String> base = keys.members(KID);

    assertThat(
            codes(
                store.loadSigningKey(
                    TestKeys.writeFile(dir.resolve("text.jwk"), "not json"), ISSUER)))
        .containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(with(base, "kty", "RSA")))).containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(with(base, "crv", "P-384")))).containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(with(base, "alg", "ES384"))))
        .containsExactly(OfeCode.UNSUPPORTED_ALGORITHM);
    assertThat(codes(loadVariant(without(base, "alg")))).containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(without(base, "d")))).containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(without(base, "kid")))).containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(with(base, "kid", "https://other.example#key-1"))))
        .containsExactly(OfeCode.KID_ISSUER_MISMATCH);
    assertThat(codes(loadVariant(with(base, "d", TestKeys.p256().d))))
        .containsExactly(OfeCode.INVALID_KEY);
    assertThat(codes(loadVariant(with(base, "extra", "1")))).containsExactly(OfeCode.INVALID_KEY);
    // several problems at once
    assertThat(codes(loadVariant(with(with(base, "alg", "RS256"), "kid", "https://x#k"))))
        .containsExactlyInAnyOrder(OfeCode.UNSUPPORTED_ALGORITHM, OfeCode.KID_ISSUER_MISMATCH);
  }

  @Test
  void issuerChangedAfterKeyCreation() throws IOException {
    Path file = TestKeys.p256().write(dir.resolve("current.jwk"), KID);
    assertThat(codes(store.loadSigningKey(file, "https://new-issuer.example")))
        .containsExactly(OfeCode.KID_ISSUER_MISMATCH);
  }

  @Test
  void problemsNeverContainTheKey() throws IOException {
    TestKeys keys = TestKeys.p256();
    Map<String, String> base = keys.members(KID);
    for (Checked<SigningKey> checked :
        List.of(
            loadVariant(with(base, "kid", "https://other.example#x")),
            loadVariant(with(base, "x", TestKeys.p256().publicKey.x())),
            loadVariant(with(base, "alg", "none")))) {
      assertThat(checked.problems()).isNotEmpty();
      assertThat(checked.problems().toString()).doesNotContain(keys.d);
    }
  }

  // --- key history (AC-11, AC-12, EC-4) ---

  private Path history(String json) throws IOException {
    Path file = dir.resolve("history.json");
    Files.writeString(file, json);
    return file;
  }

  private static String entry(String kid, TestKeys keys, String extraJwk, String extraEntry) {
    return "{\"kid\":\""
        + kid
        + "\",\"jwk\":{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\""
        + keys.publicKey.x()
        + "\",\"y\":\""
        + keys.publicKey.y()
        + "\""
        + extraJwk
        + "},\"createdAt\":\"2026-01-01T00:00:00Z\",\"retiredAt\":\"2026-06-01T00:00:00Z\""
        + extraEntry
        + "}";
  }

  private Checked<KeyHistory> loadHistory(String... entries) throws IOException {
    return store.loadHistory(history("{\"keys\":[" + String.join(",", entries) + "]}"), ISSUER);
  }

  @Test
  void loadsTheHistory() throws IOException {
    TestKeys old = TestKeys.p256();
    KeyHistory history =
        loadHistory(
                entry(ISSUER + "#key-20260101-0001", old, ",\"alg\":\"ES256\",\"use\":\"sig\"", ""))
            .value();
    HistoryEntry entry = history.entries().get(0);
    assertThat(entry.kid()).isEqualTo(ISSUER + "#key-20260101-0001");
    assertThat(entry.publicKey()).isEqualTo(old.publicKey);
    assertThat(entry.createdAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    assertThat(entry.retiredAt()).isEqualTo(Instant.parse("2026-06-01T00:00:00Z"));
    assertThat(history.containsKey(old.publicKey)).isTrue();
    assertThat(store.loadHistory(null, ISSUER).value().entries()).isEmpty();
  }

  @Test
  void configuredButMissingHistoryFailsStartup() throws IOException {
    Path key = TestKeys.p256().write(dir.resolve("current.jwk"), KID);
    assertThat(codes(store.load(config(key, dir.resolve("missing.json")))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(store.loadHistory(dir, ISSUER))).containsExactly(OfeCode.INVALID_KEY_HISTORY);
  }

  @Test
  void currentKidInTheHistory() throws IOException {
    TestKeys current = TestKeys.p256();
    Path key = current.write(dir.resolve("current.jwk"), KID);
    Path history = history("{\"keys\":[" + entry(KID, TestKeys.p256(), "", "") + "]}");
    assertThat(codes(store.load(config(key, history)))).containsExactly(OfeCode.KID_IN_HISTORY);
  }

  @Test
  void refusesUnsafeHistories() throws IOException {
    TestKeys a = TestKeys.p256();
    String kid = ISSUER + "#key-20260101-0001";
    assertThat(codes(store.loadHistory(history("[]"), ISSUER)))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(store.loadHistory(history("{\"keys\":[],\"x\":1}"), ISSUER)))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(store.loadHistory(history("{"), ISSUER)))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, ",\"d\":\"" + a.d + "\"", ""))))
        .containsExactly(OfeCode.PRIVATE_KEY_IN_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", ",\"d\":\"x\""))))
        .containsExactly(OfeCode.PRIVATE_KEY_IN_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", ""), entry(kid, TestKeys.p256(), "", ""))))
        .containsExactly(OfeCode.DUPLICATE_KID);
    assertThat(codes(loadHistory(entry("https://other.example#key-1", a, "", ""))))
        .containsExactly(OfeCode.KID_ISSUER_MISMATCH);
    assertThat(codes(loadHistory(entry(kid, a, ",\"alg\":\"RS256\"", ""))))
        .containsExactly(OfeCode.UNSUPPORTED_ALGORITHM);
    assertThat(codes(loadHistory(entry(kid, a, ",\"use\":\"enc\"", ""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, ",\"n\":\"1\"", ""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", ",\"note\":\"x\""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", "").replace("\"EC\"", "\"RSA\""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", "").replace(a.publicKey.y(), a.publicKey.x()))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(
            codes(
                loadHistory(
                    entry(kid, a, "", "").replace(",\"y\":\"" + a.publicKey.y() + "\"", ""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(
            codes(loadHistory(entry(kid, a, "", "").replace("2026-01-01T00:00:00Z", "yesterday"))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", "").replace("2026-01-01", "2027-01-01"))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory(entry(kid, a, "", "").replace("\"kid\":\"" + kid + "\",", ""))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(
            codes(
                loadHistory(
                    entry(kid, a, "", "").replaceFirst("\"jwk\":\\{[^}]*\\}", "\"jwk\":1"))))
        .containsExactly(OfeCode.INVALID_KEY_HISTORY);
    assertThat(codes(loadHistory("1"))).containsExactly(OfeCode.INVALID_KEY_HISTORY);
  }

  // --- generate (AC-14, EC-1) and import (AC-15) ---

  /** A SecureRandom whose kid suffixes are given by the test. */
  static final class SuffixRandom extends SecureRandom {
    private static final long serialVersionUID = 1L;
    private final transient Deque<Integer> suffixes;

    SuffixRandom(Integer... suffixes) {
      this.suffixes = new ArrayDeque<>(List.of(suffixes));
    }

    @Override
    public int nextInt(int bound) {
      return suffixes.isEmpty() ? 0xabcd : suffixes.pop();
    }
  }

  @Test
  void generatesAPrivateJwkWithMode0600() throws IOException {
    KeyStore fixed = new KeyStore(Clock.fixed(NOW, ZoneOffset.UTC), new SuffixRandom(0x0f3c));
    Path out = dir.resolve("new.jwk");
    GeneratedKey key = fixed.generate(ISSUER, out, KeyHistory.empty()).value();

    assertThat(key.kid()).isEqualTo(ISSUER + "#key-20261205-0f3c");
    assertThat(key.file()).isEqualTo(out);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        .isEqualTo("rw-------");
    SigningKey loaded = store.loadSigningKey(out, ISSUER).value();
    assertThat(loaded.kid()).isEqualTo(key.kid());
    assertThat(loaded.publicKey()).isEqualTo(key.publicKey());
    assertThat(loaded.thumbprint()).isEqualTo(key.thumbprint());
    assertThat(key.publicJwk().members())
        .containsOnlyKeys("kty", "crv", "x", "y", "kid", "alg", "use");
    assertThat(Files.readString(out)).contains("\"d\":");
    assertThat(key.toString()).doesNotContain("\"d\"");
    assertThat(dir.toFile().list()).containsExactly("new.jwk");
  }

  @Test
  void kidMatchesThePatternWithRandomSuffixes() {
    GeneratedKey a = store.generate(ISSUER, dir.resolve("a.jwk"), KeyHistory.empty()).value();
    assertThat(a.kid()).matches("https://issuer\\.example#key-20261205-[0-9a-f]{4}");
  }

  @Test
  void neverOverwrites() throws IOException {
    Path out = Files.writeString(dir.resolve("existing.jwk"), "keep");
    assertThat(codes(store.generate(ISSUER, out, KeyHistory.empty())))
        .containsExactly(OfeCode.OUTPUT_EXISTS);
    assertThat(codes(store.importPem(out, ISSUER, out, KeyHistory.empty())))
        .containsExactly(OfeCode.OUTPUT_EXISTS);
    assertThat(Files.readString(out)).isEqualTo("keep");
  }

  @Test
  void newSuffixWhenTheKidCollidesWithTheHistory() throws IOException {
    String taken = ISSUER + "#key-20261205-0001";
    KeyHistory history =
        new KeyHistory(List.of(new HistoryEntry(taken, TestKeys.p256().publicKey, NOW, NOW)));
    KeyStore fixed = new KeyStore(Clock.fixed(NOW, ZoneOffset.UTC), new SuffixRandom(1, 2));
    assertThat(fixed.generate(ISSUER, dir.resolve("k.jwk"), history).value().kid())
        .isEqualTo(ISSUER + "#key-20261205-0002");
  }

  @Test
  void givesUpWhenNoSuffixIsFree() {
    String taken = ISSUER + "#key-20261205-abcd";
    KeyHistory history =
        new KeyHistory(List.of(new HistoryEntry(taken, TestKeys.p256().publicKey, NOW, NOW)));
    KeyStore fixed = new KeyStore(Clock.fixed(NOW, ZoneOffset.UTC), new SuffixRandom());
    assertThatThrownBy(() -> fixed.generate(ISSUER, dir.resolve("k.jwk"), history))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void importsAPkcs8P256Key() throws IOException {
    TestKeys keys = TestKeys.p256();
    Path pem = Files.writeString(dir.resolve("key.pem"), keys.pkcs8Pem());
    Path out = dir.resolve("imported.jwk");
    GeneratedKey key = store.importPem(pem, ISSUER, out, KeyHistory.empty()).value();
    assertThat(key.publicKey()).isEqualTo(keys.publicKey);
    assertThat(key.kid()).startsWith(ISSUER + "#key-20261205-");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        .isEqualTo("rw-------");
    assertThat(store.loadSigningKey(out, ISSUER).value().publicKey()).isEqualTo(keys.publicKey);
  }

  @Test
  void importRefusesOtherCurvesAndTypes() throws Exception {
    Path p384 = Files.writeString(dir.resolve("p384.pem"), TestKeys.p384().pkcs8Pem());
    KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
    rsa.initialize(2048);
    Path rsaPem =
        Files.writeString(
            dir.resolve("rsa.pem"),
            "-----BEGIN "
                + "PRIVATE KEY-----\n"
                + Base64.getMimeEncoder()
                    .encodeToString(rsa.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END "
                + "PRIVATE KEY-----\n");
    Path sec1 =
        Files.writeString(
            dir.resolve("sec1.pem"),
            "-----BEGIN EC " + "PRIVATE KEY-----\nAA==\n-----END EC " + "PRIVATE KEY-----\n");
    Path garbage = Files.writeString(dir.resolve("garbage.pem"), "hello");
    Path big = Files.writeString(dir.resolve("big.pem"), "x".repeat(70_000));
    for (Path pem : List.of(p384, rsaPem, sec1, garbage, big, dir.resolve("missing.pem"))) {
      Path out = dir.resolve(pem.getFileName() + ".jwk");
      assertThat(codes(store.importPem(pem, ISSUER, out, KeyHistory.empty())))
          .as(pem.toString())
          .containsExactly(OfeCode.INVALID_KEY);
      assertThat(out).doesNotExist();
    }
  }

  // --- rotate (AC-16, AC-17, EC-6) ---

  @Test
  void rotateCreatesAndExtendsTheHistory() throws IOException {
    Path current = TestKeys.p256().write(dir.resolve("current.jwk"), KID);
    String nextKid = ISSUER + "#key-20261205-00aa";
    Path next = TestKeys.p256().write(dir.resolve("next.jwk"), nextKid);
    Path history = dir.resolve("history.json");

    Rotation rotation = store.rotate(ISSUER, current, next, history).value();

    assertThat(rotation.retired().kid()).isEqualTo(KID);
    assertThat(rotation.retired().createdAt()).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
    assertThat(rotation.retired().retiredAt()).isEqualTo(NOW);
    assertThat(rotation.newKid()).isEqualTo(nextKid);
    assertThat(rotation.newThumbprint())
        .isEqualTo(store.loadSigningKey(next, ISSUER).value().thumbprint());
    KeyHistory written = store.loadHistory(history, ISSUER).value();
    assertThat(written.entries()).containsExactly(rotation.retired());
    assertThat(Files.readString(history)).doesNotContain("\"d\"");

    // the next rotation appends
    String thirdKid = ISSUER + "#key-20261206-00bb";
    Path third = TestKeys.p256().write(dir.resolve("third.jwk"), thirdKid);
    store.rotate(ISSUER, next, third, history).value();
    assertThat(store.loadHistory(history, ISSUER).value().entries())
        .extracting(HistoryEntry::kid)
        .containsExactly(KID, nextKid);
  }

  @Test
  void createdAtFallsBackToTheFileTime() throws IOException {
    String kid = ISSUER + "#legacy";
    Path current = TestKeys.p256().write(dir.resolve("current.jwk"), kid);
    Files.setLastModifiedTime(current, FileTime.from(Instant.parse("2025-03-04T05:06:07.5Z")));
    Path next = TestKeys.p256().write(dir.resolve("next.jwk"), ISSUER + "#key-20261205-0001");
    Rotation rotation = store.rotate(ISSUER, current, next, dir.resolve("h.json")).value();
    assertThat(rotation.retired().createdAt()).isEqualTo(Instant.parse("2025-03-04T05:06:07Z"));

    Path future = TestKeys.p256().write(dir.resolve("future.jwk"), ISSUER + "#key-20301231-0001");
    Path next2 = TestKeys.p256().write(dir.resolve("next2.jwk"), ISSUER + "#key-20261205-0002");
    Rotation clamped = store.rotate(ISSUER, future, next2, dir.resolve("h2.json")).value();
    assertThat(clamped.retired().createdAt()).isEqualTo(NOW);

    Path badDate = TestKeys.p256().write(dir.resolve("bad.jwk"), ISSUER + "#key-20261399-0001");
    Path next3 = TestKeys.p256().write(dir.resolve("next3.jwk"), ISSUER + "#key-20261205-0003");
    Rotation fallback = store.rotate(ISSUER, badDate, next3, dir.resolve("h3.json")).value();
    assertThat(fallback.retired().createdAt()).isBeforeOrEqualTo(Instant.now());
  }

  @Test
  void invalidRotationsChangeNothing() throws IOException {
    TestKeys currentKeys = TestKeys.p256();
    Path current = currentKeys.write(dir.resolve("current.jwk"), KID);
    Path history = dir.resolve("history.json");

    // same key (same file, or same key material under another kid)
    assertThat(codes(store.rotate(ISSUER, current, current, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    Path sameMaterial = currentKeys.write(dir.resolve("same.jwk"), ISSUER + "#key-20261205-0001");
    assertThat(codes(store.rotate(ISSUER, current, sameMaterial, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    // another issuer
    Path foreign = TestKeys.p256().write(dir.resolve("foreign.jwk"), "https://other.example#k");
    assertThat(codes(store.rotate(ISSUER, current, foreign, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    assertThat(history).doesNotExist();

    // already in the history
    TestKeys oldKeys = TestKeys.p256();
    String oldKid = ISSUER + "#key-20250101-0001";
    Files.writeString(history, "{\"keys\":[" + entry(oldKid, oldKeys, "", "") + "]}");
    byte[] before = Files.readAllBytes(history);
    Path back = oldKeys.write(dir.resolve("back.jwk"), oldKid);
    assertThat(codes(store.rotate(ISSUER, current, back, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    Path backOtherKid = oldKeys.write(dir.resolve("back2.jwk"), ISSUER + "#key-20261205-0009");
    assertThat(codes(store.rotate(ISSUER, current, backOtherKid, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    // current key material already in the history under another kid
    Files.writeString(
        history, "{\"keys\":[" + entry(ISSUER + "#key-20250101-0002", currentKeys, "", "") + "]}");
    byte[] before2 = Files.readAllBytes(history);
    Path fresh = TestKeys.p256().write(dir.resolve("fresh.jwk"), ISSUER + "#key-20261205-0010");
    assertThat(codes(store.rotate(ISSUER, current, fresh, history)))
        .containsExactly(OfeCode.ROTATION_INVALID);
    assertThat(Files.readAllBytes(history)).isEqualTo(before2).isNotEqualTo(before);
    // current kid already in the history
    Files.writeString(history, "{\"keys\":[" + entry(KID, oldKeys, "", "") + "]}");
    assertThat(codes(store.rotate(ISSUER, current, fresh, history)))
        .containsExactly(OfeCode.KID_IN_HISTORY);
    // invalid current key
    assertThat(
            codes(store.rotate(ISSUER, dir.resolve("missing.jwk"), fresh, dir.resolve("n.json"))))
        .containsExactly(OfeCode.INVALID_KEY);
    assertThat(dir.resolve("n.json")).doesNotExist();
  }

  // --- JWKS (AC-18) and thumbprints (AC-14, AC-19) ---

  @Test
  void jwksIsSortedDeterministicAndMatchesNimbus() throws Exception {
    TestKeys current = TestKeys.p256();
    TestKeys old1 = TestKeys.p256();
    TestKeys old2 = TestKeys.p256();
    Path key = current.write(dir.resolve("current.jwk"), ISSUER + "#key-20261205-0003");
    Path history =
        history(
            "{\"keys\":["
                + entry(ISSUER + "#key-20260601-0002", old2, "", "")
                + ","
                + entry(ISSUER + "#key-20250101-0001", old1, "", "")
                + "]}");
    LoadedKeys loaded = store.load(config(key, history)).value();

    byte[] jwks = loaded.jwksBytes();
    assertThat(store.load(config(key, history)).value().jwksBytes()).isEqualTo(jwks);
    JWKSet set = JWKSet.parse(new String(jwks, StandardCharsets.UTF_8));
    assertThat(set.getKeys())
        .extracting(k -> k.getKeyID())
        .containsExactly(
            ISSUER + "#key-20250101-0001",
            ISSUER + "#key-20260601-0002",
            ISSUER + "#key-20261205-0003");
    for (var jwk : set.getKeys()) {
      ECKey ec = jwk.toECKey();
      assertThat(ec.isPrivate()).isFalse();
      assertThat(ec.getAlgorithm().getName()).isEqualTo("ES256");
      assertThat(ec.getKeyUse().identifier()).isEqualTo("sig");
      assertThat(jwk.toJSONObject()).containsOnlyKeys("kty", "crv", "x", "y", "kid", "alg", "use");
    }
    ECKey nimbusCurrent = set.getKeyByKeyId(ISSUER + "#key-20261205-0003").toECKey();
    assertThat(loaded.current().thumbprint())
        .isEqualTo(nimbusCurrent.computeThumbprint().toString());
    assertThat(new String(jwks, StandardCharsets.UTF_8)).doesNotContain(current.d);

    Path out = dir.resolve("jwks.json");
    assertThat(store.exportJwks(loaded, out).value()).isEqualTo(out);
    assertThat(Files.readAllBytes(out)).isEqualTo(jwks);
    assertThat(codes(store.exportJwks(loaded, out))).containsExactly(OfeCode.OUTPUT_EXISTS);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(out)))
        .isEqualTo("rw-r--r--");
  }

  @Test
  void writeFailuresAreUnchecked() throws IOException {
    TestKeys keys = TestKeys.p256();
    Path key = keys.write(dir.resolve("current.jwk"), KID);
    LoadedKeys loaded = store.load(config(key, null)).value();
    Path noFolder = dir.resolve("missing-folder").resolve("jwks.json");
    assertThatThrownBy(() -> store.exportJwks(loaded, noFolder))
        .isInstanceOf(java.io.UncheckedIOException.class);
    assertThatThrownBy(() -> store.generate(ISSUER, noFolder, KeyHistory.empty()))
        .isInstanceOf(java.io.UncheckedIOException.class);
    Path next = TestKeys.p256().write(dir.resolve("next.jwk"), ISSUER + "#key-20261205-0001");
    assertThatThrownBy(() -> store.rotate(ISSUER, key, next, noFolder))
        .isInstanceOf(java.io.UncheckedIOException.class);
  }

  private static Map<String, String> with(Map<String, String> base, String name, String value) {
    Map<String, String> copy = new java.util.LinkedHashMap<>(base);
    copy.put(name, value);
    return copy;
  }

  private static Map<String, String> without(Map<String, String> base, String name) {
    Map<String, String> copy = new java.util.LinkedHashMap<>(base);
    copy.remove(name);
    return copy;
  }
}
