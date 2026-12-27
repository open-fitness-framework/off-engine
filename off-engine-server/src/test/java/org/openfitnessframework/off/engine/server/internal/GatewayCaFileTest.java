package org.openfitnessframework.off.engine.server.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.download.TestTls;

/** PROJ-28: the gateway CA file and the trust of the JWKS client (test CAs made at test time). */
class GatewayCaFileTest {

  private static final byte[] JWKS = "{\"keys\":[]}".getBytes(UTF_8);

  /** A CA of its own whose server certificate names only another host. */
  private static TestTls otherHost;

  @TempDir Path dir;
  private final List<HttpsServer> servers = new ArrayList<>();
  private final AtomicInteger redirectTargetHits = new AtomicInteger();

  @BeforeAll
  static void material(@TempDir Path material) {
    otherHost = TestTls.create(material, "gateway.test");
  }

  @AfterEach
  void stop() {
    servers.forEach(s -> s.stop(0));
  }

  private static Checked<List<X509Certificate>> read(Path file) {
    return read(file.toString());
  }

  private static Checked<List<X509Certificate>> read(String path) {
    return GatewayCaFile.read(
        new Setting(ConfigKey.GATEWAY_CA_FILE, path, "environment OFE_GATEWAY_CA_FILE"));
  }

  private void assertRefused(Path file, String reason) {
    assertRefused(read(file), reason);
  }

  private static void assertRefused(Checked<List<X509Certificate>> checked, String reason) {
    assertThat(checked.isOk()).as(reason).isFalse();
    assertThat(checked.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.INVALID_CONFIG);
          assertThat(p.source()).isEqualTo("environment OFE_GATEWAY_CA_FILE");
          assertThat(p.message()).contains("gateway CA file").contains(reason);
          assertThat(p.message()).doesNotContain("marker-in-the-file");
        });
  }

  private int serve(SSLContext context, int port) throws IOException {
    HttpsServer server =
        HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(context));
    server.createContext(
        "/jwks",
        exchange -> {
          redirectTargetHits.incrementAndGet();
          exchange.sendResponseHeaders(200, JWKS.length);
          exchange.getResponseBody().write(JWKS);
          exchange.close();
        });
    server.createContext(
        "/moved",
        exchange -> {
          exchange.getResponseHeaders().set("Location", "/jwks");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.start();
    servers.add(server);
    return server.getAddress().getPort();
  }

  private static GatewayJwks jwks(int port, String path, List<X509Certificate> ca) {
    return GatewayJwks.http(URI.create("https://localhost:" + port + path), ca, Clock.systemUTC());
  }

  @Test
  void readsEveryCertificateOfAPemFile() throws IOException {
    assertThat(read(TestTls.get().caPem()).value()).containsExactly(TestTls.get().ca());
    Path bundle =
        Files.writeString(
            dir.resolve("bundle.pem"),
            "# internal CAs\n"
                + Files.readString(otherHost.caPem())
                + "\n"
                + Files.readString(TestTls.get().caPem()));
    assertThat(read(bundle).value()).containsExactly(otherHost.ca(), TestTls.get().ca());
  }

  @Test
  void refusesFilesThatAreNotPemCertificates() throws Exception {
    String pem = Files.readString(TestTls.get().caPem());
    assertRefused(dir.resolve("missing.pem"), "does not exist");
    assertRefused(dir, "is not a regular file");
    assertRefused(read("a\0b"), "cannot be read");
    assertRefused(
        Files.writeString(dir.resolve("text.pem"), "marker-in-the-file"), "is not a PEM file");
    assertRefused(Files.writeString(dir.resolve("empty.pem"), "\n"), "contains no certificate");
    assertRefused(
        Files.write(dir.resolve("binary.der"), TestTls.get().ca().getEncoded()),
        "is not a PEM file");
    assertRefused(
        Files.writeString(
            dir.resolve("broken.pem"),
            pem + "-----BEGIN CERTIFICATE-----\nmarker-in-the-file\n-----END CERTIFICATE-----\n"),
        "is not a PEM file");
    assertRefused(
        Files.writeString(dir.resolve("cut.pem"), pem.substring(0, pem.length() / 2)),
        "is not a PEM file");
    // only the marker, no key: the secret scan forbids key material in the repository
    assertRefused(
        Files.writeString(dir.resolve("key.pem"), pem + "-----BEGIN " + "PRIVATE KEY-----\n"),
        "private key material");
  }

  @Test
  void refusesMoreThanOneMebibyte() throws IOException {
    String pem = Files.readString(TestTls.get().caPem());
    Path file = dir.resolve("big.pem");
    Files.writeString(file, pem + "\n".repeat(GatewayCaFile.MAX_BYTES - pem.length()));
    assertThat(Files.size(file)).isEqualTo(GatewayCaFile.MAX_BYTES);
    assertThat(read(file).isOk()).isTrue();
    Files.writeString(file, pem + "\n".repeat(GatewayCaFile.MAX_BYTES - pem.length() + 1));
    assertRefused(file, "is larger than 1048576 bytes");
  }

  @Test
  void refusesAnUnreadableFile() throws IOException {
    Path file = Files.copy(TestTls.get().caPem(), dir.resolve("closed.pem"));
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("---------"));
    assumeTrue(!Files.isReadable(file), "root reads every file");
    assertRefused(file, "cannot be read");
  }

  @Test
  void trustsTheCasOfTheFileInAdditionToTheJdks() throws Exception {
    // AC-5, EC-5
    X509Certificate known = issuers(systemTrust()).getFirst();
    List<X509Certificate> extra = List.of(otherHost.ca(), TestTls.get().ca(), known);
    assertThat(issuers(GatewayCaFile.trustManagers(extra)))
        .containsAll(issuers(systemTrust()))
        .containsAll(extra);

    int port = serve(TestTls.get().trustedServer(), 0);
    assertThat(jwks(port, "/jwks", List.of(TestTls.get().ca())).refresh()).isTrue();
    assertThat(jwks(port, "/jwks", extra).refresh()).isTrue();
  }

  @Test
  void refusesAGatewayWithoutATrustedCa() throws IOException {
    // AC-4
    int port = serve(TestTls.get().trustedServer(), 0);
    assertThat(jwks(port, "/jwks", List.of()).refresh()).isFalse();
    assertThat(jwks(port, "/jwks", List.of(otherHost.ca())).refresh()).isFalse();
  }

  @Test
  void refusesACertificateForAnotherHost() throws IOException {
    // AC-6
    int port = serve(otherHost.trustedServer(), 0);
    assertThat(jwks(port, "/jwks", List.of(otherHost.ca())).refresh()).isFalse();
  }

  @Test
  void doesNotFollowRedirects() throws IOException {
    // AC-8
    int port = serve(TestTls.get().trustedServer(), 0);
    assertThat(jwks(port, "/moved", List.of(TestTls.get().ca())).refresh()).isFalse();
    assertThat(redirectTargetHits).hasValue(0);
  }

  @Test
  void keepsTheCachedKeysWhenTheGatewayMovesToAnUntrustedCa() throws IOException {
    // EC-4
    MutableClock clock = new MutableClock(Instant.parse("2026-12-27T10:00:00Z"));
    int port = serve(TestTls.get().trustedServer(), 0);
    GatewayJwks jwks =
        GatewayJwks.http(
            URI.create("https://localhost:" + port + "/jwks"), List.of(TestTls.get().ca()), clock);
    assertThat(jwks.checkHealth()).isTrue();
    servers.removeFirst().stop(0);
    serve(TestTls.get().untrustedServer(), port);
    clock.advance(Duration.ofMinutes(6));
    assertThat(jwks.checkHealth()).isFalse();
    assertThat(jwks.keys()).isNotNull();
  }

  private static TrustManager[] systemTrust() throws Exception {
    TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init((@Nullable KeyStore) null);
    return factory.getTrustManagers();
  }

  private static List<X509Certificate> issuers(TrustManager[] managers) {
    return Arrays.stream(managers)
        .flatMap(m -> Arrays.stream(((X509TrustManager) m).getAcceptedIssuers()))
        .toList();
  }
}
