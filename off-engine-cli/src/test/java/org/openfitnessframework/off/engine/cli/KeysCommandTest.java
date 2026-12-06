package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

class KeysCommandTest {

  static final String ISSUER = "https://issuer.example";
  static final Instant NOW = Instant.parse("2026-12-05T10:15:30Z");

  @TempDir Path dir;

  private final Map<String, String> env = new HashMap<>();
  private final List<String> outputs = new ArrayList<>();
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private String out = "";
  private String err = "";

  @BeforeEach
  void captureLogs() {
    logs.start();
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
  }

  @AfterEach
  void releaseLogs() {
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
  }

  private Ofe ofe() {
    return new Ofe(env, Clock.fixed(NOW, ZoneOffset.UTC), new SecureRandom());
  }

  private int run(String... args) {
    StringWriter o = new StringWriter();
    StringWriter e = new StringWriter();
    CommandLine cli = Ofe.commandLine(ofe());
    cli.setOut(new PrintWriter(o, true));
    cli.setErr(new PrintWriter(e, true));
    int code = cli.execute(args);
    out = o.toString();
    err = e.toString();
    outputs.add(out);
    outputs.add(err);
    return code;
  }

  private String kidOf(String output) {
    Matcher m = Pattern.compile("kid: (\\S+)").matcher(output);
    assertThat(m.find()).isTrue();
    return m.group(1);
  }

  private static String d(Path keyFile) throws IOException {
    Matcher m = Pattern.compile("\"d\":\"([^\"]+)\"").matcher(Files.readString(keyFile));
    assertThat(m.find()).isTrue();
    return m.group(1);
  }

  // --- AC-1, AC-2, AC-7, AC-8 ---

  @Test
  void configurationPrecedenceIsTheSameForEveryCommand() throws IOException {
    Path yaml = dir.resolve("ofe.yaml");
    Files.writeString(yaml, "issuer: https://file.example\noperator: urn:file:op\nvalidFor: P1D\n");
    env.put("OFE_CONFIG", yaml.toString());
    env.put("OFE_ISSUER", ISSUER);
    env.put("OFE_VALID_FOR", "P2D");

    assertThat(run("config", "show", "--json", "--valid-for", "P3D")).isZero();
    assertThat(out)
        .contains("\"issuer\":{\"source\":\"environment OFE_ISSUER\",\"value\":\"" + ISSUER + "\"}")
        .contains(
            "\"operator\":{\"source\":\"file " + yaml + ": operator\",\"value\":\"urn:file:op\"}")
        .contains("\"validFor\":{\"source\":\"option --valid-for\",\"value\":\"P3D\"}")
        .contains("\"reportIdBase\":{\"source\":\"default (from issuer)\"")
        .contains("\"problems\":[]");

    // generate uses the same configuration: the kid has the environment's issuer
    assertThat(run("keys", "generate", "--out", dir.resolve("k.jwk").toString())).isZero();
    assertThat(kidOf(out)).startsWith(ISSUER + "#key-20261205-");
    // and options win there as well
    assertThat(
            run(
                "keys",
                "generate",
                "--issuer",
                "https://option.example",
                "--out",
                dir.resolve("o.jwk").toString()))
        .isZero();
    assertThat(kidOf(out)).startsWith("https://option.example#key-20261205-");
  }

  @Test
  void configShowTextListsEveryValueWithItsSource() {
    env.put("OFE_ISSUER", ISSUER);
    assertThat(run("config", "show")).isZero();
    assertThat(out)
        .contains("config file: (none)")
        .contains("issuer = " + ISSUER + "  [environment OFE_ISSUER]")
        .contains("reportIdBase = " + ISSUER + "/reports/  [default (from issuer)]")
        .contains("validFor = (not set)")
        .contains("signingKey = (not set)");
  }

  @Test
  void configShowWorksWithoutIssuerButReportsAllInvalidValues() {
    assertThat(run("config", "show")).isZero();
    assertThat(out).contains("issuer = (not set)");

    assertThat(
            run(
                "config",
                "show",
                "--issuer",
                "http://issuer.example",
                "--report-id-base",
                "https://issuer.example/r#x",
                "--operator",
                "nope",
                "--valid-for",
                "PT0S"))
        .isEqualTo(2);
    assertThat(err)
        .contains("INVALID_URI [option --issuer]")
        .contains("FRAGMENT_NOT_ALLOWED [option --report-id-base]")
        .contains("INVALID_URI [option --operator]")
        .contains("INVALID_DURATION [option --valid-for]");
  }

  @Test
  void keyCommandsNeedAnHttpsIssuer() {
    for (String[] command :
        List.of(
            new String[] {"keys", "generate", "--out", dir.resolve("a.jwk").toString()},
            new String[] {"keys", "export-jwks"},
            new String[] {"keys", "show"},
            new String[] {"keys", "rotate", "--new", "x"},
            new String[] {"keys", "import", "--pem", "x", "--out", "y"})) {
      assertThat(run(command)).isEqualTo(2);
      assertThat(err).contains("ISSUER_MISSING");
    }
    env.put("OFE_ISSUER", "http://issuer.example");
    assertThat(run("keys", "generate", "--out", dir.resolve("a.jwk").toString())).isEqualTo(2);
    assertThat(err).contains("INVALID_URI [environment OFE_ISSUER]");
    assertThat(dir.resolve("a.jwk")).doesNotExist();
  }

  // --- AC-14 to AC-19 ---

  @Test
  void generateRotateExportAndShow() throws IOException {
    env.put("OFE_ISSUER", ISSUER);
    Path first = dir.resolve("first.jwk");
    assertThat(run("keys", "generate", "--out", first.toString())).isZero();
    String firstKid = kidOf(out);
    assertThat(out).contains("thumbprint: ").contains("public JWK: {\"alg\":\"ES256\"");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(first)))
        .isEqualTo("rw-------");

    assertThat(run("keys", "generate", "--out", first.toString())).isEqualTo(2);
    assertThat(err).contains("OUTPUT_EXISTS");

    Path second = dir.resolve("second.jwk");
    assertThat(run("keys", "generate", "--json", "--out", second.toString())).isZero();
    assertThat(out)
        .startsWith("{\"file\":")
        .contains("\"publicJwk\":{")
        .contains("\"thumbprint\":");
    String secondKid = kidOf(out.replace("\"kid\":\"", "kid: ").replace("\",", " "));

    Path history = dir.resolve("history.json");
    assertThat(
            run(
                "keys",
                "rotate",
                "--current",
                first.toString(),
                "--new",
                second.toString(),
                "--history",
                history.toString()))
        .isZero();
    assertThat(out).contains("old kid: " + firstKid).contains("new kid: " + secondKid);
    assertThat(history).exists();

    env.put("OFE_SIGNING_KEY_FILE", second.toString());
    env.put("OFE_KEY_HISTORY_FILE", history.toString());

    assertThat(run("keys", "export-jwks")).isZero();
    String jwks = out;
    assertThat(jwks).startsWith("{\"keys\":[").contains(firstKid).contains(secondKid);
    assertThat(run("keys", "export-jwks")).isZero();
    assertThat(out).isEqualTo(jwks);
    Path jwksFile = dir.resolve("jwks.json");
    assertThat(run("keys", "export-jwks", "--out", jwksFile.toString())).isZero();
    assertThat(Files.readString(jwksFile)).isEqualTo(jwks);
    assertThat(run("keys", "export-jwks", "--out", jwksFile.toString())).isEqualTo(2);

    assertThat(run("keys", "show")).isZero();
    assertThat(out)
        .contains("current kid: " + secondKid)
        .contains("history: 1 previous key(s)")
        .contains("  kid " + firstKid + ", thumbprint ");
    assertThat(run("keys", "show", "--json")).isZero();
    assertThat(out).contains("\"current\":{\"kid\":\"" + secondKid).contains("\"history\":[{");

    assertThat(run("config", "show")).isZero();
    assertThat(out).contains("signing key: kid " + secondKid).contains("kid " + firstKid);
    assertThat(run("config", "show", "--json")).isZero();
    assertThat(out).contains("\"signingKey\":{").contains("\"keyHistory\":{\"keys\":[{");

    // AC-17: rotating to a key that is already in the history
    Path third = dir.resolve("third.jwk");
    assertThat(run("keys", "generate", "--out", third.toString())).isZero();
    byte[] before = Files.readAllBytes(history);
    assertThat(run("keys", "rotate", "--current", third.toString(), "--new", first.toString()))
        .isEqualTo(2);
    assertThat(err).contains("ROTATION_INVALID");
    assertThat(Files.readAllBytes(history)).isEqualTo(before);

    // rotate with configured current key and history, as JSON
    assertThat(run("keys", "rotate", "--json", "--new", third.toString())).isZero();
    assertThat(out).contains("\"old\":{\"kid\":\"" + secondKid).contains("\"new\":{\"kid\":");
  }

  @Test
  void rotateNeedsCurrentAndHistory() {
    env.put("OFE_ISSUER", ISSUER);
    assertThat(run("keys", "rotate", "--new", "x.jwk")).isEqualTo(2);
    assertThat(err)
        .contains("ROTATION_INVALID [option --current]")
        .contains("ROTATION_INVALID [option --history]");
  }

  @Test
  void importConvertsPkcs8() throws Exception {
    env.put("OFE_ISSUER", ISSUER);
    Path pem = dir.resolve("key.pem");
    Files.writeString(pem, pem(p256()));
    Path out1 = dir.resolve("imported.jwk");
    assertThat(run("keys", "import", "--pem", pem.toString(), "--out", out1.toString())).isZero();
    assertThat(kidOf(out)).startsWith(ISSUER + "#key-20261205-");
    KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
    rsa.initialize(2048);
    Files.writeString(pem, pem(rsa.generateKeyPair()));
    assertThat(
            run(
                "keys",
                "import",
                "--pem",
                pem.toString(),
                "--out",
                dir.resolve("r.jwk").toString()))
        .isEqualTo(2);
    assertThat(err).contains("INVALID_KEY");
  }

  @Test
  void generateAvoidsKidsOfTheConfiguredHistory() throws IOException {
    env.put("OFE_ISSUER", ISSUER);
    env.put("OFE_KEY_HISTORY_FILE", dir.resolve("absent.json").toString());
    assertThat(run("keys", "generate", "--out", dir.resolve("k.jwk").toString())).isZero();
    Files.writeString(dir.resolve("broken.json"), "[]");
    env.put("OFE_KEY_HISTORY_FILE", dir.resolve("broken.json").toString());
    assertThat(run("keys", "generate", "--out", dir.resolve("k2.jwk").toString())).isEqualTo(2);
    assertThat(err).contains("INVALID_KEY_HISTORY");
  }

  // --- serve (AC-1, AC-12, AC-13) ---

  private ServeCommand serve(String... args) {
    CommandLine cli = Ofe.commandLine(ofe());
    CommandLine.ParseResult parsed = cli.parseArgs(args);
    return (ServeCommand) parsed.subcommand().commandSpec().userObject();
  }

  @Test
  void serveChecksTheKeyBeforeStarting() throws IOException {
    serve("serve").checkIssuerConfiguration(); // nothing configured: starts as before

    env.put("OFE_ISSUER", ISSUER);
    serve("serve").checkIssuerConfiguration(); // issuer without key

    Path key = dir.resolve("current.jwk");
    assertThat(run("keys", "generate", "--out", key.toString())).isZero();
    serve("serve", "--signing-key", key.toString()).checkIssuerConfiguration();
    assertThat(logs.list)
        .anySatisfy(e -> assertThat(e.getFormattedMessage()).startsWith("keys.loaded"));

    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
    assertThat(run("serve", "--signing-key", key.toString())).isEqualTo(2);
    assertThat(err).contains("KEY_FILE_PERMISSIONS [file " + key + "]");

    env.put("OFE_ISSUER", "https://new-issuer.example");
    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"));
    assertThat(run("serve", "--signing-key", key.toString())).isEqualTo(2);
    assertThat(err).contains("KID_ISSUER_MISMATCH");

    env.put("OFE_VALID_FOR", "P0D");
    assertThat(run("serve")).isEqualTo(2);
    assertThat(err).contains("INVALID_DURATION");
  }

  // --- AC-20: no output path contains d ---

  @Test
  void noOutputPathEverContainsThePrivateMember() throws Exception {
    env.put("OFE_ISSUER", ISSUER);
    Path current = dir.resolve("current.jwk");
    Path next = dir.resolve("next.jwk");
    Path history = dir.resolve("history.json");
    run("keys", "generate", "--out", current.toString());
    run("keys", "generate", "--json", "--out", next.toString());
    KeyPair imported = p256();
    Path pem = Files.writeString(dir.resolve("key.pem"), pem(imported));
    Path importedJwk = dir.resolve("imported.jwk");
    run("keys", "import", "--pem", pem.toString(), "--out", importedJwk.toString());
    run(
        "keys",
        "import",
        "--json",
        "--pem",
        pem.toString(),
        "--out",
        dir.resolve("i2.jwk").toString());
    List<String> secrets = List.of(d(current), d(next), d(importedJwk), d(dir.resolve("i2.jwk")));

    run(
        "keys",
        "rotate",
        "--current",
        current.toString(),
        "--new",
        next.toString(),
        "--history",
        history.toString());
    env.put("OFE_SIGNING_KEY_FILE", next.toString());
    env.put("OFE_KEY_HISTORY_FILE", history.toString());
    run("keys", "export-jwks");
    run("keys", "export-jwks", "--out", dir.resolve("jwks.json").toString());
    run("keys", "show");
    run("keys", "show", "--json");
    run("config", "show");
    run("config", "show", "--json");
    serve("serve").checkIssuerConfiguration();
    // error paths: overwrite, wrong permissions, wrong issuer, rotation errors, broken key
    run("keys", "generate", "--out", next.toString());
    Files.setPosixFilePermissions(next, PosixFilePermissions.fromString("rw-r--r--"));
    run("keys", "show");
    run("config", "show", "--json");
    Files.setPosixFilePermissions(next, PosixFilePermissions.fromString("rw-------"));
    run("keys", "show", "--issuer", "https://other.example");
    run(
        "keys",
        "rotate",
        "--current",
        next.toString(),
        "--new",
        next.toString(),
        "--history",
        history.toString());
    run(
        "keys",
        "rotate",
        "--current",
        importedJwk.toString(),
        "--new",
        current.toString(),
        "--history",
        history.toString());
    Path broken = dir.resolve("broken.jwk");
    Files.writeString(broken, Files.readString(importedJwk).replace("ES256", "ES512"));
    Files.setPosixFilePermissions(broken, PosixFilePermissions.fromString("rw-------"));
    run("keys", "show", "--signing-key", broken.toString());
    run("config", "show", "--signing-key", broken.toString());
    Path mismatched = dir.resolve("mismatched.jwk");
    Files.writeString(
        mismatched, Files.readString(importedJwk).replace(d(importedJwk), d(current)));
    Files.setPosixFilePermissions(mismatched, PosixFilePermissions.fromString("rw-------"));
    run("keys", "show", "--signing-key", mismatched.toString());
    assertThat(err).contains("INVALID_KEY");

    // engine objects
    KeyStore store = new KeyStore(Clock.systemUTC(), new SecureRandom());
    IssuerConfig config =
        IssuerConfig.from(
                ConfigLoader.load(env, null, Map.of(ConfigKey.SIGNING_KEY, next.toString()))
                    .value())
            .value();
    var loaded = store.load(config).value();
    outputs.add(loaded.toString());
    outputs.add(loaded.current().toString());
    outputs.add(loaded.history().toString());
    outputs.add(config.toString());
    outputs.add(Files.readString(history));
    outputs.add(Files.readString(dir.resolve("jwks.json")));
    logs.list.forEach(e -> outputs.add(e.getFormattedMessage() + " " + e.getKeyValuePairs()));

    assertThat(outputs).hasSizeGreaterThan(40);
    for (String secret : secrets) {
      assertThat(secret).hasSize(43);
      assertThat(outputs).noneSatisfy(o -> assertThat(o).contains(secret));
    }
    assertThat(outputs).noneSatisfy(o -> assertThat(o).contains("\"d\":"));
  }

  private static KeyPair p256() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    return generator.generateKeyPair();
  }

  private static String pem(KeyPair pair) {
    return "-----BEGIN "
        + "PRIVATE KEY-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(pair.getPrivate().getEncoded())
        + "\n-----END "
        + "PRIVATE KEY-----\n";
  }
}
