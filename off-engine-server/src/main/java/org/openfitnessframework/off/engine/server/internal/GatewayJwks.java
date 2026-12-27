package org.openfitnessframework.off.engine.server.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.events.OfeEvent;

/**
 * The gateway's JWKS, fetched and cached (PROJ-13 AC-2): refreshed when the copy is older than
 * {@link #MAX_AGE}, or once when a token names an unknown {@code kid} (at most once per {@link
 * #UNKNOWN_KID_INTERVAL}); a failed fetch keeps the last good copy. Without any copy, nothing can
 * be verified and the job API answers {@code 503}; a new fetch is tried at most once per {@link
 * #RETRY_INTERVAL}.
 *
 * <p>Only signature keys the OFE accepts are kept: EC P-256 (ES256) and RSA with at least 2048 bits
 * (RS256); keys with another {@code use} or {@code alg} are ignored.
 */
public final class GatewayJwks {

  /** The longest time a fetched copy is used before it is refreshed. */
  public static final Duration MAX_AGE = Duration.ofMinutes(5);

  /** The shortest time between two refreshes caused by an unknown {@code kid}. */
  public static final Duration UNKNOWN_KID_INTERVAL = Duration.ofSeconds(30);

  /** The shortest time between two fetch attempts after a failure. */
  public static final Duration RETRY_INTERVAL = Duration.ofSeconds(10);

  /** The largest JWKS document accepted. */
  public static final int MAX_BYTES = 256 * 1024;

  private static final int MIN_RSA_BITS = 2048;
  private static final int P256_COORDINATE_BYTES = 32;

  /** Fetches the JWKS document. */
  @FunctionalInterface
  public interface Fetcher {
    /**
     * Fetches the document.
     *
     * @param url the URL
     * @return the bytes, at most {@link #MAX_BYTES}
     * @throws IOException if it cannot be fetched
     */
    byte[] fetch(URI url) throws IOException;
  }

  /**
   * One accepted key.
   *
   * @param kid the key id, or {@code null}
   * @param algorithm {@code ES256} or {@code RS256}
   * @param key the public key
   */
  public record Key(@Nullable String kid, String algorithm, PublicKey key) {}

  /**
   * A fetched copy.
   *
   * @param keys the accepted keys
   * @param fetchedAt when it was fetched
   */
  public record Snapshot(List<Key> keys, Instant fetchedAt) {
    /** Copies the keys. */
    public Snapshot {
      keys = List.copyOf(keys);
    }

    /**
     * The keys that may have signed a token.
     *
     * @param kid the token's {@code kid}, or {@code null}
     * @param algorithm the token's {@code alg}
     * @return the candidate keys
     */
    public List<Key> candidates(@Nullable String kid, String algorithm) {
      return keys.stream()
          .filter(k -> k.algorithm().equals(algorithm))
          .filter(k -> kid == null || kid.equals(k.kid()))
          .toList();
    }
  }

  private final URI url;
  private final Clock clock;
  private final Fetcher fetcher;
  private final ReentrantLock refreshing = new ReentrantLock();
  private volatile @Nullable Snapshot current;
  private volatile @Nullable Instant lastAttempt;
  private volatile @Nullable Instant lastUnknownKidRefresh;

  /**
   * Creates the cache.
   *
   * @param url the JWKS URL
   * @param clock the clock
   * @param fetcher the fetcher
   */
  public GatewayJwks(URI url, Clock clock, Fetcher fetcher) {
    this.url = Objects.requireNonNull(url, "url");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
  }

  /**
   * The cache with an HTTP fetcher: no proxy, no redirects, 5 s connect and 10 s request timeout.
   * Certificates and host names are always verified, against the JDK's CAs and the extra ones.
   *
   * @param url the JWKS URL
   * @param caCertificates extra trusted CA certificates (PROJ-28); may be empty
   * @param clock the clock
   * @return the cache
   */
  public static GatewayJwks http(URI url, List<X509Certificate> caCertificates, Clock clock) {
    HttpClient.Builder client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5));
    if (!caCertificates.isEmpty()) {
      client.sslContext(GatewayCaFile.sslContext(caCertificates));
    }
    HttpClient http = client.build();
    return new GatewayJwks(url, clock, target -> fetch(http, target));
  }

  /** Fetches the JWKS on a background thread, so that startup never waits for the gateway. */
  public void refreshInBackground() {
    Thread.ofVirtual().name("ofe-gateway-jwks").start(this::refresh);
  }

  /**
   * The current copy; fetched first when there is none or it is older than {@link #MAX_AGE} (unless
   * a fetch was tried within {@link #RETRY_INTERVAL}). While another thread refreshes, the old copy
   * is returned.
   *
   * @return the copy, or {@code null} if the JWKS has never been fetched
   */
  public @Nullable Snapshot keys() {
    Snapshot snapshot = current;
    Instant now = clock.instant();
    boolean stale = snapshot == null || !now.isBefore(snapshot.fetchedAt().plus(MAX_AGE));
    Instant attempted = lastAttempt;
    if (stale && (attempted == null || !now.isBefore(attempted.plus(RETRY_INTERVAL)))) {
      if (snapshot == null) {
        refresh();
      } else if (refreshing.tryLock()) {
        try {
          fetchNow();
        } finally {
          refreshing.unlock();
        }
      }
    }
    return current;
  }

  /**
   * Refreshes the copy because a token named an unknown {@code kid}, unless that was done within
   * {@link #UNKNOWN_KID_INTERVAL}.
   *
   * @return whether a refresh succeeded
   */
  public boolean refreshForUnknownKid() {
    Instant now = clock.instant();
    synchronized (this) {
      Instant last = lastUnknownKidRefresh;
      if (last != null && now.isBefore(last.plus(UNKNOWN_KID_INTERVAL))) {
        return false;
      }
      lastUnknownKidRefresh = now;
    }
    return refresh();
  }

  /**
   * Fetches the JWKS now (waiting for a refresh in progress).
   *
   * @return whether the fetch succeeded
   */
  public boolean refresh() {
    refreshing.lock();
    try {
      return fetchNow();
    } finally {
      refreshing.unlock();
    }
  }

  /**
   * The health check of the gateway's JWKS (PROJ-3 AC-8): healthy with a copy younger than {@link
   * #MAX_AGE}; otherwise the copy is refreshed now, unless a fetch was tried within {@link
   * #RETRY_INTERVAL} (then that failed fetch counts), so health requests never hammer the gateway.
   * The cached copy is kept either way, so tokens keep working with it.
   *
   * @return whether the copy is fresh or the refresh succeeded
   */
  public boolean checkHealth() {
    if (isFresh()) {
      return true;
    }
    Instant attempted = lastAttempt;
    if (attempted != null && clock.instant().isBefore(attempted.plus(RETRY_INTERVAL))) {
      return false;
    }
    refreshing.lock();
    try {
      return isFresh() || fetchNow();
    } finally {
      refreshing.unlock();
    }
  }

  private boolean isFresh() {
    Snapshot snapshot = current;
    return snapshot != null && clock.instant().isBefore(snapshot.fetchedAt().plus(MAX_AGE));
  }

  /**
   * When the JWKS was last fetched successfully.
   *
   * @return the time, or {@code null}
   */
  public @Nullable Instant fetchedAt() {
    Snapshot snapshot = current;
    return snapshot == null ? null : snapshot.fetchedAt();
  }

  private boolean fetchNow() {
    Instant now = clock.instant();
    lastAttempt = now;
    try {
      byte[] bytes = fetcher.fetch(url);
      List<Key> keys = parse(bytes);
      current = new Snapshot(keys, now);
      OfeEvent.GATEWAY_JWKS_FETCHED
          .line()
          .with("keys", keys.size())
          .with("url", describe(url))
          .log();
      return true;
    } catch (IOException | RuntimeException e) {
      OfeEvent.GATEWAY_JWKS_FETCH_FAILED
          .line()
          .with("url", describe(url))
          .exception(e)
          .with("keysAvailable", current != null)
          .log();
      return false;
    }
  }

  /** Scheme, host, port and path only: never a query. */
  static String describe(URI url) {
    return url.getScheme()
        + "://"
        + url.getHost()
        + (url.getPort() >= 0 ? ":" + url.getPort() : "")
        + (url.getRawPath() == null ? "" : url.getRawPath());
  }

  private static byte[] fetch(HttpClient client, URI url) throws IOException {
    HttpRequest request =
        HttpRequest.newBuilder(url)
            .timeout(Duration.ofSeconds(10))
            .header("Accept", "application/jwk-set+json, application/json")
            .GET()
            .build();
    HttpResponse<InputStream> response;
    try {
      response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    }
    try (InputStream in = response.body()) {
      if (response.statusCode() != 200) {
        throw new IOException("status " + response.statusCode());
      }
      return readLimited(in);
    }
  }

  static byte[] readLimited(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int n;
    while ((n = in.read(buffer)) >= 0) {
      out.write(buffer, 0, n);
      if (out.size() > MAX_BYTES) {
        throw new IOException("the JWKS is larger than " + MAX_BYTES + " bytes");
      }
    }
    return out.toByteArray();
  }

  /**
   * Reads a JWKS and keeps the keys the OFE accepts.
   *
   * @param bytes the document
   * @return the keys
   * @throws IOException if the document is not a JWKS
   */
  static List<Key> parse(byte[] bytes) throws IOException {
    Validation<JsonValue> json = OffJson.parse(bytes);
    if (!json.isValid()
        || !(json.value() instanceof JsonObject document)
        || !(document.get("keys").orElse(null) instanceof JsonArray array)) {
      throw new IOException("not a JWKS");
    }
    List<Key> keys = new ArrayList<>();
    for (JsonValue element : array.elements()) {
      if (element instanceof JsonObject jwk) {
        Key key = key(jwk);
        if (key != null) {
          keys.add(key);
        }
      }
    }
    return keys;
  }

  private static @Nullable Key key(JsonObject jwk) {
    String use = string(jwk, "use");
    if (use != null && !use.equals("sig")) {
      return null;
    }
    String kty = string(jwk, "kty");
    String alg = string(jwk, "alg");
    String kid = string(jwk, "kid");
    try {
      if ("EC".equals(kty) && (alg == null || alg.equals("ES256"))) {
        PublicKey key = ecKey(jwk);
        return key == null ? null : new Key(kid, "ES256", key);
      }
      if ("RSA".equals(kty) && (alg == null || alg.equals("RS256"))) {
        PublicKey key = rsaKey(jwk);
        return key == null ? null : new Key(kid, "RS256", key);
      }
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      return null;
    }
    return null;
  }

  private static @Nullable PublicKey ecKey(JsonObject jwk) throws GeneralSecurityException {
    if (!"P-256".equals(string(jwk, "crv"))) {
      return null;
    }
    byte[] x = base64url(string(jwk, "x"));
    byte[] y = base64url(string(jwk, "y"));
    if (x == null
        || y == null
        || x.length != P256_COORDINATE_BYTES
        || y.length != P256_COORDINATE_BYTES) {
      return null;
    }
    AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
    parameters.init(new ECGenParameterSpec("secp256r1"));
    ECParameterSpec spec = parameters.getParameterSpec(ECParameterSpec.class);
    ECPoint point = new ECPoint(new BigInteger(1, x), new BigInteger(1, y));
    if (!onCurve(point, spec.getCurve())) {
      return null;
    }
    return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
  }

  /** y² = x³ + ax + b (mod p), with both coordinates below p. */
  static boolean onCurve(ECPoint point, EllipticCurve curve) {
    BigInteger p = ((java.security.spec.ECFieldFp) curve.getField()).getP();
    BigInteger x = point.getAffineX();
    BigInteger y = point.getAffineY();
    if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
      return false;
    }
    BigInteger left = y.pow(2).mod(p);
    BigInteger right = x.pow(3).add(curve.getA().multiply(x)).add(curve.getB()).mod(p);
    return left.equals(right);
  }

  private static @Nullable PublicKey rsaKey(JsonObject jwk) throws GeneralSecurityException {
    byte[] n = base64url(string(jwk, "n"));
    byte[] e = base64url(string(jwk, "e"));
    if (n == null || e == null) {
      return null;
    }
    BigInteger modulus = new BigInteger(1, n);
    BigInteger exponent = new BigInteger(1, e);
    if (modulus.bitLength() < MIN_RSA_BITS || exponent.signum() <= 0) {
      return null;
    }
    return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
  }

  private static @Nullable String string(JsonObject object, String name) {
    return object.get(name).orElse(null) instanceof JsonString s ? s.value() : null;
  }

  /**
   * Decodes unpadded base64url.
   *
   * @param text the text, or {@code null}
   * @return the bytes, or {@code null} if the text is missing or not unpadded base64url
   */
  static byte @Nullable [] base64url(@Nullable String text) {
    if (text == null || text.isEmpty()) {
      return null;
    }
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      boolean ok =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_';
      if (!ok) {
        return null;
      }
    }
    try {
      return Base64.getUrlDecoder().decode(text);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
