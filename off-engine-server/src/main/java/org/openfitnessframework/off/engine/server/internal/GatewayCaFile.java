package org.openfitnessframework.off.engine.server.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.config.Setting;

/**
 * The extra CA certificates for the gateway's JWKS (PROJ-28, {@code gatewayCaFile}): read once at
 * startup from a PEM file and trusted, besides the JDK's CAs, only by the client that fetches the
 * JWKS. Problems never repeat anything from the file.
 */
public final class GatewayCaFile {

  /** The largest file accepted. */
  static final int MAX_BYTES = 1024 * 1024;

  private static final String PEM_BEGIN = "-----BEGIN ";
  private static final String PRIVATE_KEY = "PRIVATE KEY";

  private GatewayCaFile() {}

  /**
   * Reads and checks the file.
   *
   * @param setting the path and where it was set
   * @return the certificates (at least one), or an {@link OfeCode#INVALID_CONFIG} problem
   */
  public static Checked<List<X509Certificate>> read(Setting setting) {
    String value = setting.value().strip();
    byte[] bytes;
    try {
      Path file = Path.of(value);
      if (!Files.exists(file)) {
        return problem(setting, value + " does not exist");
      }
      if (!Files.isRegularFile(file)) {
        return problem(setting, value + " is not a regular file");
      }
      try (InputStream in = Files.newInputStream(file)) {
        bytes = in.readNBytes(MAX_BYTES + 1);
      }
    } catch (IOException | InvalidPathException e) {
      return problem(setting, value + " cannot be read");
    }
    if (bytes.length > MAX_BYTES) {
      return problem(setting, value + " is larger than " + MAX_BYTES + " bytes");
    }
    String text = new String(bytes, StandardCharsets.ISO_8859_1);
    if (text.contains(PRIVATE_KEY)) {
      return problem(
          setting, value + " contains private key material; it must hold CA certificates only");
    }
    if (text.isBlank()) {
      return problem(setting, value + " contains no certificate");
    }
    // the JDK also reads binary (DER) certificates; only PEM is accepted here
    if (!text.contains(PEM_BEGIN)) {
      return problem(setting, value + " is not a PEM file with X.509 certificates");
    }
    List<X509Certificate> certificates = new ArrayList<>();
    try {
      for (Certificate certificate :
          CertificateFactory.getInstance("X.509")
              .generateCertificates(new ByteArrayInputStream(bytes))) {
        if (certificate instanceof X509Certificate x509) {
          certificates.add(x509);
        }
      }
    } catch (CertificateException e) {
      return problem(setting, value + " is not a PEM file with X.509 certificates");
    }
    if (certificates.isEmpty()) {
      return problem(setting, value + " contains no certificate");
    }
    return Checked.ok(List.copyOf(certificates));
  }

  /**
   * A TLS context that trusts the JDK's CAs and the extra ones.
   *
   * @param extra the extra CA certificates
   * @return the context
   */
  static SSLContext sslContext(List<X509Certificate> extra) {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(null, trustManagers(extra), null);
      return context;
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("the TLS context for the gateway cannot be created", e);
    }
  }

  /** Trust managers for the JDK's CAs and the extra ones. */
  static TrustManager[] trustManagers(List<X509Certificate> extra)
      throws GeneralSecurityException, IOException {
    KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
    store.load(null, null);
    int i = 0;
    for (TrustManager manager : trustManagers((KeyStore) null)) {
      if (manager instanceof X509TrustManager x509) {
        for (X509Certificate certificate : x509.getAcceptedIssuers()) {
          store.setCertificateEntry("system-" + i++, certificate);
        }
      }
    }
    for (X509Certificate certificate : extra) {
      store.setCertificateEntry("extra-" + i++, certificate);
    }
    return trustManagers(store);
  }

  private static TrustManager[] trustManagers(@Nullable KeyStore store)
      throws GeneralSecurityException {
    TrustManagerFactory factory =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init(store);
    return factory.getTrustManagers();
  }

  private static Checked<List<X509Certificate>> problem(Setting setting, String reason) {
    return Checked.failed(
        OfeCode.INVALID_CONFIG, setting.source(), "the gateway CA file " + reason);
  }
}
