package org.openfitnessframework.off.engine.keys;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.keys.internal.AtomicFiles;
import org.openfitnessframework.off.engine.keys.internal.KeyFilePermissions;

/**
 * Key management of the issuer: loading with startup checks, generation, PKCS#8 import, rotation
 * and the JWKS. Problems are returned with their {@link OfeCode}; I/O failures while writing are
 * thrown as {@link UncheckedIOException}. Commands never overwrite files, and every write is
 * atomic.
 */
public final class KeyStore {

  /** Upper limit for the size of a key file. */
  static final long MAX_KEY_FILE_SIZE = 64 * 1024;

  /** Upper limit for the size of a key history file. */
  static final long MAX_HISTORY_FILE_SIZE = 16 * 1024 * 1024;

  private static final int MAX_KID_ATTEMPTS = 1000;
  // PEM armour, assembled so that the source holds no PEM block
  private static final String PEM_DASHES = "-----";
  private static final String PEM_BEGIN = PEM_DASHES + "BEGIN ";
  private static final String PEM_END = PEM_DASHES + "END ";
  private static final String PEM_LABEL = "PRIVATE KEY";
  private static final Pattern KID_DATE = Pattern.compile("#key-(\\d{8})-[0-9a-f]{4}$");
  private static final DateTimeFormatter KID_DAY =
      DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT).withZone(ZoneOffset.UTC);

  private final Clock clock;
  private final SecureRandom random;

  /**
   * Creates a key store.
   *
   * @param clock the clock for {@code kid} dates and {@code retiredAt}
   * @param random the source of key material and {@code kid} suffixes
   */
  public KeyStore(Clock clock, SecureRandom random) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
  }

  /**
   * Creates a key store with the system clock and a new {@link SecureRandom}.
   *
   * @return the key store
   */
  public static KeyStore create() {
    return new KeyStore(Clock.systemUTC(), new SecureRandom());
  }

  /**
   * Loads and checks the configured current key and key history, and verifies a test signature.
   *
   * @param config the issuer configuration
   * @return the keys, or every problem found
   */
  public Checked<LoadedKeys> load(IssuerConfig config) {
    Path keyFile = config.signingKey();
    if (keyFile == null) {
      return Checked.failed(
          OfeCode.INVALID_KEY,
          "configuration",
          "no signing key is configured; set signingKey, OFE_SIGNING_KEY_FILE or --signing-key");
    }
    Checked<SigningKey> current = loadSigningKey(keyFile, config.issuer());
    Checked<KeyHistory> history = loadHistory(config.keyHistory(), config.issuer());
    List<Problem> problems = new ArrayList<>(current.problems());
    problems.addAll(history.problems());
    if (problems.isEmpty()) {
      Problem inHistory = kidInHistory(current.value(), history.value(), config.keyHistory());
      if (inHistory != null) {
        problems.add(inHistory);
      }
    }
    return problems.isEmpty()
        ? Checked.ok(new LoadedKeys(current.value(), history.value()))
        : Checked.failed(problems);
  }

  /**
   * Loads and checks a private signing key file: owner-only permissions, private P-256 JWK with
   * {@code alg} ES256, {@code kid} of the issuer, {@code d} matching {@code x}/{@code y}, and a
   * verified test signature.
   *
   * @param file the key file (symbolic links are followed)
   * @param issuer the configured issuer
   * @return the key, or every problem found
   */
  public Checked<SigningKey> loadSigningKey(Path file, String issuer) {
    String source = "file " + file;
    List<Problem> problems = new ArrayList<>();
    byte[] bytes;
    try {
      if (!Files.isRegularFile(file)) {
        return Checked.failed(
            OfeCode.INVALID_KEY, source, "the key file does not exist or is not a regular file");
      }
      Problem permissions = KeyFilePermissions.check(file);
      if (permissions != null) {
        problems.add(permissions);
      }
      if (Files.size(file) > MAX_KEY_FILE_SIZE) {
        problems.add(new Problem(OfeCode.INVALID_KEY, source, "the key file is too large"));
        return Checked.failed(problems);
      }
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      problems.add(new Problem(OfeCode.INVALID_KEY, source, "the key file cannot be read"));
      return Checked.failed(problems);
    }
    Checked<SigningKey> key = PrivateJwks.read(bytes, file, issuer);
    problems.addAll(key.problems());
    return problems.isEmpty() ? key : Checked.failed(problems);
  }

  /**
   * Loads and checks a test-only private key handed in by an off-conformance case (PROJ-10 AC-16).
   * The case dictates the {@code kid}; the key's own {@code kid}, the naming rule and the file
   * permission check do not apply (the suite copies its cases). Every other check of {@link
   * #loadSigningKey} does: P-256 JWK, {@code alg} ES256 if present, {@code d} matching {@code
   * x}/{@code y} and a verified test signature.
   *
   * @param bytes the key bytes, already verified against the case's digest
   * @param file the key file, for messages only
   * @param kid the key id the case dictates
   * @return the key, or every problem found
   */
  public Checked<SigningKey> loadCaseKey(byte[] bytes, Path file, String kid) {
    if (bytes.length > MAX_KEY_FILE_SIZE) {
      return Checked.failed(OfeCode.INVALID_KEY, "file " + file, "the key file is too large");
    }
    return PrivateJwks.readCaseKey(bytes, file, kid);
  }

  /**
   * Loads and checks the key history.
   *
   * @param file the history file, or {@code null} if none is configured (no previous keys)
   * @param issuer the configured issuer
   * @return the history; a configured but missing file is {@link OfeCode#INVALID_KEY_HISTORY}
   */
  public Checked<KeyHistory> loadHistory(@Nullable Path file, String issuer) {
    if (file == null) {
      return Checked.ok(KeyHistory.empty());
    }
    String source = "file " + file;
    try {
      if (Files.size(file) > MAX_HISTORY_FILE_SIZE) {
        return Checked.failed(
            OfeCode.INVALID_KEY_HISTORY, source, "the key history file is too large");
      }
      return HistoryFiles.read(Files.readAllBytes(file), file, issuer);
    } catch (NoSuchFileException e) {
      return Checked.failed(
          OfeCode.INVALID_KEY_HISTORY,
          source,
          "the key history file is configured but does not exist; a lost history would drop"
              + " earlier keys from the JWKS");
    } catch (IOException e) {
      return Checked.failed(
          OfeCode.INVALID_KEY_HISTORY, source, "the key history file cannot be read");
    }
  }

  /**
   * Generates a new key and writes it as a private JWK with mode {@code 0600}.
   *
   * @param issuer the issuer; the {@code kid} is {@code <issuer>#key-<yyyymmdd>-<4 hex>}
   * @param out the new key file; must not exist
   * @param avoid keys whose {@code kid}s must not be reused (usually the configured history)
   * @return the public facts of the new key, or {@link OfeCode#OUTPUT_EXISTS}
   * @throws UncheckedIOException if writing fails
   */
  public Checked<GeneratedKey> generate(String issuer, Path out, KeyHistory avoid) {
    if (exists(out)) {
      return outputExists(out);
    }
    KeyPair pair;
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"), random);
      pair = generator.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("P-256 key generation is not available", e);
    }
    SoftwareSigner signer = SoftwareSigner.fromPkcs8(pair.getPrivate().getEncoded());
    return write(
        issuer, out, avoid, signer.p256PublicKey(), ((ECPrivateKey) pair.getPrivate()).getS());
  }

  /**
   * Converts a PKCS#8 PEM key (a {@code BEGIN PRIVATE KEY} block) of P-256 into a private JWK with
   * a new {@code kid}, mode {@code 0600}.
   *
   * @param pem the PEM file
   * @param issuer the issuer
   * @param out the new key file; must not exist
   * @param avoid keys whose {@code kid}s must not be reused
   * @return the public facts of the key, {@link OfeCode#INVALID_KEY} for another key type or curve,
   *     or {@link OfeCode#OUTPUT_EXISTS}
   * @throws UncheckedIOException if writing fails
   */
  public Checked<GeneratedKey> importPem(Path pem, String issuer, Path out, KeyHistory avoid) {
    if (exists(out)) {
      return outputExists(out);
    }
    String source = "file " + pem;
    String text;
    try {
      if (Files.size(pem) > MAX_KEY_FILE_SIZE) {
        return Checked.failed(OfeCode.INVALID_KEY, source, "the PEM file is too large");
      }
      text = Files.readString(pem, StandardCharsets.US_ASCII);
    } catch (IOException | RuntimeException e) {
      return Checked.failed(OfeCode.INVALID_KEY, source, "the PEM file cannot be read");
    }
    if (text.contains(PEM_BEGIN + "EC " + PEM_LABEL)) {
      return Checked.failed(
          OfeCode.INVALID_KEY,
          source,
          "the file is a SEC 1 EC key; convert it to PKCS#8 first, e.g."
              + " openssl pkcs8 -topk8 -nocrypt -in <file>");
    }
    SoftwareSigner signer;
    BigInteger d;
    try {
      signer = SoftwareSigner.fromPkcs8Pem(text);
      String body =
          text.strip()
              .replace(PEM_BEGIN + PEM_LABEL + PEM_DASHES, "")
              .replace(PEM_END + PEM_LABEL + PEM_DASHES, "");
      byte[] der = Base64.getMimeDecoder().decode(body);
      ECPrivateKey key =
          (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
      d = key.getS();
    } catch (IllegalArgumentException | GeneralSecurityException | ClassCastException e) {
      return Checked.failed(
          OfeCode.INVALID_KEY,
          source,
          "the file is not an unencrypted PKCS#8 P-256 private key (a BEGIN PRIVATE KEY block)");
    }
    return write(issuer, out, avoid, signer.p256PublicKey(), d);
  }

  private Checked<GeneratedKey> write(
      String issuer, Path out, KeyHistory avoid, P256PublicKey publicKey, BigInteger d) {
    String kid = newKid(issuer, avoid);
    byte[] bytes = PrivateJwks.bytes(kid, publicKey, d);
    try {
      // Check what we are about to write exactly as startup will read it.
      Checked<SigningKey> check = PrivateJwks.read(bytes, out, issuer);
      if (!check.isOk()) {
        return Checked.failed(check.problems());
      }
      AtomicFiles.writeNew(out, bytes, true);
    } catch (FileAlreadyExistsException e) {
      return outputExists(out);
    } catch (IOException e) {
      throw new UncheckedIOException("the key file " + out + " cannot be written", e);
    } finally {
      java.util.Arrays.fill(bytes, (byte) 0);
    }
    return Checked.ok(new GeneratedKey(out, kid, publicKey));
  }

  private String newKid(String issuer, KeyHistory avoid) {
    String prefix = issuer + "#key-" + KID_DAY.format(clock.instant()) + "-";
    for (int attempt = 0; attempt < MAX_KID_ATTEMPTS; attempt++) {
      String kid = prefix + HexFormat.of().toHexDigits((short) random.nextInt(0x10000));
      if (!avoid.containsKid(kid)) {
        return kid;
      }
    }
    throw new IllegalStateException("no free kid suffix for " + prefix + "…");
  }

  /**
   * Rotates the signing key: adds the public part of the current key, with {@code createdAt} and
   * {@code retiredAt}, to the history (creating the file if it does not exist). The new key is the
   * one to configure next; the key files themselves are not changed.
   *
   * @param issuer the configured issuer
   * @param current the current key file
   * @param next the new key file
   * @param historyFile the history file
   * @return the rotation, or the problems; {@link OfeCode#ROTATION_INVALID} if the new key equals
   *     the current one, belongs to another issuer or is already in the history. Nothing is changed
   *     on a problem.
   * @throws UncheckedIOException if writing the history fails; its previous content is intact
   */
  public Checked<Rotation> rotate(String issuer, Path current, Path next, Path historyFile) {
    Checked<SigningKey> currentKey = loadSigningKey(current, issuer);
    Checked<SigningKey> nextKey = loadSigningKey(next, issuer);
    Checked<KeyHistory> history =
        exists(historyFile) ? loadHistory(historyFile, issuer) : Checked.ok(KeyHistory.empty());
    List<Problem> problems = new ArrayList<>(currentKey.problems());
    for (Problem problem : nextKey.problems()) {
      problems.add(
          problem.code() == OfeCode.KID_ISSUER_MISMATCH
              ? new Problem(
                  OfeCode.ROTATION_INVALID,
                  problem.source(),
                  "the new key belongs to another issuer: " + problem.message())
              : problem);
    }
    problems.addAll(history.problems());
    if (!problems.isEmpty()) {
      return Checked.failed(problems);
    }
    SigningKey old = currentKey.value();
    SigningKey replacement = nextKey.value();
    KeyHistory entries = history.value();
    Problem inHistory = kidInHistory(old, entries, historyFile);
    if (inHistory != null) {
      return Checked.failed(List.of(inHistory));
    }
    String nextSource = "file " + next;
    if (replacement.kid().equals(old.kid()) || replacement.publicKey().equals(old.publicKey())) {
      return Checked.failed(
          OfeCode.ROTATION_INVALID, nextSource, "the new key is the same as the current key");
    }
    if (entries.containsKid(replacement.kid()) || entries.containsKey(replacement.publicKey())) {
      return Checked.failed(
          OfeCode.ROTATION_INVALID,
          nextSource,
          "the new key is already in the history; a retired key must not come back");
    }
    if (entries.containsKey(old.publicKey())) {
      return Checked.failed(
          OfeCode.ROTATION_INVALID,
          "file " + current,
          "the public key of the current key is already in the history under another kid");
    }
    Instant retiredAt = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    Instant createdAt = createdAt(old, current);
    if (createdAt.isAfter(retiredAt)) {
      createdAt = retiredAt;
    }
    HistoryEntry retired = new HistoryEntry(old.kid(), old.publicKey(), createdAt, retiredAt);
    List<HistoryEntry> updated = new ArrayList<>(entries.entries());
    updated.add(retired);
    try {
      AtomicFiles.replace(historyFile, HistoryFiles.bytes(new KeyHistory(updated)), false);
    } catch (IOException e) {
      throw new UncheckedIOException("the key history " + historyFile + " cannot be written", e);
    }
    return Checked.ok(
        new Rotation(retired, replacement.kid(), replacement.thumbprint(), historyFile));
  }

  /**
   * Writes the JWKS to a new file.
   *
   * @param keys the loaded keys
   * @param out the JWKS file; must not exist
   * @return the file, or {@link OfeCode#OUTPUT_EXISTS}
   * @throws UncheckedIOException if writing fails
   */
  public Checked<Path> exportJwks(LoadedKeys keys, Path out) {
    try {
      AtomicFiles.writeNew(out, keys.jwksBytes(), false);
      return Checked.ok(out);
    } catch (FileAlreadyExistsException e) {
      return outputExists(out);
    } catch (IOException e) {
      throw new UncheckedIOException("the JWKS " + out + " cannot be written", e);
    }
  }

  /** {@code createdAt} of a key: the day in its {@code kid}, else the file's modification time. */
  static Instant createdAt(SigningKey key, Path file) {
    Matcher matcher = KID_DATE.matcher(key.kid());
    if (matcher.find()) {
      try {
        return LocalDate.parse(matcher.group(1), DateTimeFormatter.BASIC_ISO_DATE)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant();
      } catch (java.time.format.DateTimeParseException e) {
        // fall back to the file time
      }
    }
    try {
      return Files.getLastModifiedTime(file)
          .toInstant()
          .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    } catch (IOException e) {
      throw new UncheckedIOException("the key file " + file + " cannot be read", e);
    }
  }

  private static @Nullable Problem kidInHistory(
      SigningKey current, KeyHistory history, @Nullable Path historyFile) {
    if (!history.containsKid(current.kid())) {
      return null;
    }
    return new Problem(
        OfeCode.KID_IN_HISTORY,
        historyFile == null ? "file " + current.file() : "file " + historyFile,
        "the kid of the current key \""
            + JsonMembers.printable(current.kid())
            + "\" is also in the key history");
  }

  private static boolean exists(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
  }

  private static <T> Checked<T> outputExists(Path out) {
    return Checked.failed(
        OfeCode.OUTPUT_EXISTS, "file " + out, "the file exists; commands never overwrite files");
  }
}
