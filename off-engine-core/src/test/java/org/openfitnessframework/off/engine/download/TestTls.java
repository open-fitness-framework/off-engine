package org.openfitnessframework.off.engine.download;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;

/**
 * TLS material for the local test servers, generated at test time with the JDK's {@code keytool}
 * and never committed: a test CA, a server certificate it signed (for {@code localhost}, {@code
 * 127.0.0.1} and a few {@code .test} names), and a self-signed server certificate that no trust
 * store accepts.
 */
public final class TestTls {

  /** Host names in the server certificate besides {@code localhost}. */
  public static final List<String> TEST_NAMES = List.of("rebind.test", "files.test");

  private static @Nullable TestTls instance;

  private final Path caPem;
  private final X509Certificate ca;
  private final SSLContext trustedServer;
  private final SSLContext untrustedServer;

  private TestTls(Path dir, String san) throws Exception {
    String password = UUID.randomUUID().toString();
    Path caStore = dir.resolve("ca.p12");
    Path serverStore = dir.resolve("server.p12");
    Path selfStore = dir.resolve("self.p12");
    caPem = dir.resolve("ca.pem");
    Path csr = dir.resolve("server.csr");
    Path serverPem = dir.resolve("server.pem");
    keytool(
        "-genkeypair",
        "-alias",
        "ca",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=OFE Test CA",
        "-ext",
        "bc:c",
        "-validity",
        "2",
        "-keystore",
        caStore.toString(),
        "-storetype",
        "PKCS12",
        "-storepass",
        password);
    keytool(
        "-exportcert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        caStore.toString(),
        "-storepass",
        password,
        "-file",
        caPem.toString());
    keytool(
        "-genkeypair",
        "-alias",
        "server",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=localhost",
        "-validity",
        "2",
        "-keystore",
        serverStore.toString(),
        "-storetype",
        "PKCS12",
        "-storepass",
        password);
    keytool(
        "-certreq",
        "-alias",
        "server",
        "-keystore",
        serverStore.toString(),
        "-storepass",
        password,
        "-file",
        csr.toString());
    keytool(
        "-gencert",
        "-rfc",
        "-alias",
        "ca",
        "-keystore",
        caStore.toString(),
        "-storepass",
        password,
        "-infile",
        csr.toString(),
        "-outfile",
        serverPem.toString(),
        "-ext",
        san,
        "-ext",
        "EKU=serverAuth",
        "-validity",
        "2");
    keytool(
        "-importcert",
        "-noprompt",
        "-alias",
        "ca",
        "-file",
        caPem.toString(),
        "-keystore",
        serverStore.toString(),
        "-storepass",
        password);
    keytool(
        "-importcert",
        "-alias",
        "server",
        "-file",
        serverPem.toString(),
        "-keystore",
        serverStore.toString(),
        "-storepass",
        password);
    keytool(
        "-genkeypair",
        "-alias",
        "self",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=localhost",
        "-ext",
        san,
        "-validity",
        "2",
        "-keystore",
        selfStore.toString(),
        "-storetype",
        "PKCS12",
        "-storepass",
        password);
    try (InputStream in = Files.newInputStream(caPem)) {
      ca = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
    }
    trustedServer = serverContext(serverStore, password);
    untrustedServer = serverContext(selfStore, password);
  }

  /**
   * The shared material, generated once per test JVM.
   *
   * @return the material
   */
  public static synchronized TestTls get() {
    TestTls current = instance;
    if (current == null) {
      try {
        Path dir = Files.createTempDirectory("ofe-test-tls-");
        dir.toFile().deleteOnExit();
        current =
            new TestTls(
                dir,
                "SAN=dns:localhost,"
                    + String.join(",", TEST_NAMES.stream().map(n -> "dns:" + n).toList())
                    + ",ip:127.0.0.1");
        instance = current;
      } catch (Exception e) {
        throw new IllegalStateException("cannot generate the test TLS material", e);
      }
    }
    return current;
  }

  /**
   * Separate material with a CA of its own (PROJ-28).
   *
   * @param dir an empty directory for the files
   * @param host the only host name in the server certificate
   * @return the material
   */
  public static TestTls create(Path dir, String host) {
    try {
      return new TestTls(dir, "SAN=dns:" + host);
    } catch (Exception e) {
      throw new IllegalStateException("cannot generate the test TLS material", e);
    }
  }

  /** The PEM file of the test CA (for {@code downloadCaFile}). */
  public Path caPem() {
    return caPem;
  }

  /** The test CA certificate. */
  public X509Certificate ca() {
    return ca;
  }

  /** The server context with the certificate the test CA signed. */
  public SSLContext trustedServer() {
    return trustedServer;
  }

  /** The server context with a self-signed certificate. */
  public SSLContext untrustedServer() {
    return untrustedServer;
  }

  private static SSLContext serverContext(Path store, String password) throws Exception {
    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(store)) {
      keys.load(in, password.toCharArray());
    }
    KeyManagerFactory factory =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    factory.init(keys, password.toCharArray());
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(factory.getKeyManagers(), null, null);
    return context;
  }

  private static void keytool(String... args) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    byte[] output = process.getInputStream().readAllBytes();
    if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
      throw new UncheckedIOException(
          new IOException(
              "keytool " + args[0] + " failed: " + new String(output, StandardCharsets.UTF_8)));
    }
  }
}
