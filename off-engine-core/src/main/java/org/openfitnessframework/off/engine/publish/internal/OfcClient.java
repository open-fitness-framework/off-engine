package org.openfitnessframework.off.engine.publish.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OffEngineInfo;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTPS client for the OFF Catalogue (PROJ-17, PROJ-18): {@code GET v1/publisher}, {@code POST
 * v1/artifacts}, {@code POST v1/reports}, {@code POST v1/definitions} and the public id lookup
 * {@code GET v1/artifacts?id=}, relative to the configured base URL only. HTTP/1.1, no redirects
 * (AC-4), no proxy; TLS with the JDK's trust store plus extra CA certificates and host name
 * verification. The token is sent only in {@code Authorization}, and never with the public lookup.
 * Response bodies are read up to {@value #MAX_BODY_BYTES} bytes and never logged.
 */
public final class OfcClient implements AutoCloseable {

  /** The connect timeout. */
  public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

  /** The time limit of one upload or report request. */
  public static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(2);

  /** The largest response body that is read. */
  static final int MAX_BODY_BYTES = 1024 * 1024;

  private static final ObjectMapper JSON = JsonMapper.builder().build();

  /** Why no answer came. */
  public enum Failure {
    /** Connection, TLS or I/O failure. */
    UNREACHABLE,
    /** The time limit passed. */
    TIMEOUT
  }

  /**
   * An answer of the OFC, or the failure to get one.
   *
   * @param status the HTTP status, or {@code 0} when no answer came
   * @param failure why no answer came, or {@code null} with an answer
   * @param body the JSON body, or {@code null} when there is none or it is not JSON
   * @param location the {@code Location} header, or {@code null}
   * @param retryAfter the {@code Retry-After} wait, or {@code null}
   */
  public record Answer(
      int status,
      @Nullable Failure failure,
      @Nullable JsonNode body,
      @Nullable String location,
      @Nullable Duration retryAfter) {

    /** The most violation codes {@link #violationCodes()} passes on (they reach a log line). */
    public static final int MAX_VIOLATION_CODES = 20;

    static Answer failed(Failure failure) {
      return new Answer(0, failure, null, null, null);
    }

    /**
     * Whether the OFC accepted the request ({@code 200} or {@code 201}).
     *
     * @return {@code true} for 200 and 201
     */
    public boolean ok() {
      return status == 200 || status == 201;
    }

    /**
     * The problem {@code code} of a problem body.
     *
     * @return the code, or {@code null}
     */
    public @Nullable String problemCode() {
      JsonNode b = body;
      JsonNode code = b == null ? null : b.get("code");
      if (code == null || !code.isString()) {
        return null;
      }
      String text = code.asString();
      // only a plain code is passed on (it reaches logs, metrics labels never)
      return plainCode(text) ? text : null;
    }

    /**
     * The {@code code} of each entry of a problem body's {@code violations}, in order and without
     * repeats; only plain codes, never pointers or messages (they may quote the document).
     *
     * @return the codes, at most {@value #MAX_VIOLATION_CODES}; empty when there are none
     */
    public List<String> violationCodes() {
      JsonNode b = body;
      JsonNode list = b == null ? null : b.get("violations");
      if (list == null || !list.isArray()) {
        return List.of();
      }
      Set<String> codes = new LinkedHashSet<>();
      for (JsonNode violation : list) {
        JsonNode code = violation.get("code");
        if (code != null && code.isString() && plainCode(code.asString())) {
          codes.add(code.asString());
          if (codes.size() == MAX_VIOLATION_CODES) {
            break;
          }
        }
      }
      return List.copyOf(codes);
    }

    private static boolean plainCode(String text) {
      return text.matches("[A-Z][A-Z0-9_]{0,63}");
    }
  }

  private final URI baseUrl;
  private final HttpClient http;
  private final Clock clock;
  private final String userAgent = "off-engine/" + OffEngineInfo.version();

  /**
   * Creates the client.
   *
   * @param baseUrl the OFC's base URL, ending with {@code /}
   * @param caCertificates extra trusted CA certificates
   * @param clock the clock (for {@code Retry-After} dates)
   */
  public OfcClient(URI baseUrl, List<X509Certificate> caCertificates, Clock clock) {
    this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(CONNECT_TIMEOUT)
            .sslContext(sslContext(caCertificates))
            .build();
  }

  /**
   * {@code GET v1/publisher}.
   *
   * @param token the bearer token
   * @param timeout the time limit
   * @return the answer
   * @throws InterruptedException if interrupted
   */
  public Answer publisher(String token, Duration timeout) throws InterruptedException {
    HttpRequest request =
        base("v1/publisher", token, timeout).header("Accept", "application/json").GET().build();
    return send(request);
  }

  /**
   * {@code POST v1/artifacts?artifactType=evidence} with the exact bytes.
   *
   * @param token the bearer token
   * @param bytes the evidence file
   * @param sha256 the SHA-256 of the bytes (raw, 32 bytes)
   * @param mediaType the media type from the sidecar
   * @return the answer
   * @throws InterruptedException if interrupted
   */
  public Answer uploadEvidence(String token, byte[] bytes, byte[] sha256, String mediaType)
      throws InterruptedException {
    HttpRequest request =
        base("v1/artifacts?artifactType=evidence", token, REQUEST_TIMEOUT)
            .header("Accept", "application/json, application/problem+json")
            .header("Content-Type", mediaType)
            .header("Content-Digest", contentDigest(sha256))
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build();
    return send(request);
  }

  /**
   * {@code POST v1/reports} with the exact JWS bytes as {@code application/vc+jwt}.
   *
   * @param token the bearer token
   * @param jws the compact JWS
   * @param sha256 the SHA-256 of the bytes (raw, 32 bytes)
   * @return the answer
   * @throws InterruptedException if interrupted
   */
  public Answer postReport(String token, byte[] jws, byte[] sha256) throws InterruptedException {
    HttpRequest request =
        base("v1/reports", token, REQUEST_TIMEOUT)
            .header("Accept", "application/json, application/problem+json")
            .header("Content-Type", "application/vc+jwt")
            .header("Content-Digest", contentDigest(sha256))
            .POST(HttpRequest.BodyPublishers.ofByteArray(jws))
            .build();
    return send(request);
  }

  /** The most pages of one id lookup that are read. */
  static final int MAX_LOOKUP_PAGES = 100;

  /**
   * The digests the OFC holds under an id, or the answer that stopped the lookup.
   *
   * @param digests the SHA-256 hex digests held under the id (empty when it holds none)
   * @param failure the answer that was not a page ({@code null} when the lookup succeeded)
   */
  public record Lookup(List<String> digests, @Nullable Answer failure) {
    /** Copies the digests. */
    public Lookup {
      digests = List.copyOf(digests);
    }
  }

  /**
   * The public lookup {@code GET v1/artifacts?id=} (OFC PROJ-4), every page, without the token.
   * Further pages are read only through a {@code next} link below the base URL.
   *
   * @param id the artifact id
   * @return the digests held under the id, or the failing answer
   * @throws InterruptedException if interrupted
   */
  public Lookup lookup(String id) throws InterruptedException {
    URI uri = baseUrl.resolve("v1/artifacts?id=" + encode(id) + "&limit=1000");
    List<String> digests = new ArrayList<>();
    for (int page = 0; page < MAX_LOOKUP_PAGES; page++) {
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(REQUEST_TIMEOUT)
              .header("User-Agent", userAgent)
              .header("Accept", "application/json, application/problem+json")
              .GET()
              .build();
      Answer answer = send(request);
      JsonNode body = answer.body();
      if (answer.status() != 200 || body == null || !body.path("items").isArray()) {
        return new Lookup(
            digests, answer.status() == 200 ? new Answer(502, null, null, null, null) : answer);
      }
      for (JsonNode item : body.path("items")) {
        JsonNode value = item.path("digest").path("value");
        if (id.equals(item.path("id").asString("")) && value.isString()) {
          digests.add(value.asString());
        }
      }
      JsonNode next = body.get("next");
      if (next == null || !next.isString()) {
        return new Lookup(digests, null);
      }
      String resolved = resolve(next.asString());
      if (resolved == null || !resolved.startsWith(baseUrl.toString())) {
        return new Lookup(digests, null);
      }
      uri = URI.create(resolved);
    }
    return new Lookup(digests, null);
  }

  /**
   * {@code POST v1/artifacts?artifactType=<type>&id=<id>} with the exact bytes.
   *
   * @param token the bearer token
   * @param artifactType the OFC artifact type ({@code method}, {@code schema}, {@code
   *     configuration})
   * @param id the artifact id
   * @param bytes the artifact
   * @param sha256 the SHA-256 of the bytes (raw, 32 bytes)
   * @param mediaType the media type
   * @return the answer
   * @throws InterruptedException if interrupted
   */
  public Answer uploadArtifact(
      String token, String artifactType, String id, byte[] bytes, byte[] sha256, String mediaType)
      throws InterruptedException {
    HttpRequest request =
        base(
                "v1/artifacts?artifactType=" + encode(artifactType) + "&id=" + encode(id),
                token,
                REQUEST_TIMEOUT)
            .header("Accept", "application/json, application/problem+json")
            .header("Content-Type", mediaType)
            .header("Content-Digest", contentDigest(sha256))
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build();
    return send(request);
  }

  /**
   * {@code POST v1/definitions} with the exact bytes of an assertion definition (OFC PROJ-6).
   *
   * @param token the bearer token
   * @param bytes the definition document
   * @param sha256 the SHA-256 of the bytes (raw, 32 bytes)
   * @return the answer
   * @throws InterruptedException if interrupted
   */
  public Answer postDefinition(String token, byte[] bytes, byte[] sha256)
      throws InterruptedException {
    HttpRequest request =
        base("v1/definitions", token, REQUEST_TIMEOUT)
            .header("Accept", "application/json, application/problem+json")
            .header("Content-Type", "application/json")
            .header("Content-Digest", contentDigest(sha256))
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build();
    return send(request);
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /**
   * Resolves a {@code Location} against the base URL.
   *
   * @param location the header value
   * @return the absolute URL, or {@code null} if it is not a valid URI reference
   */
  public @Nullable String resolve(String location) {
    try {
      URI resolved = baseUrl.resolve(location.strip());
      return resolved.isAbsolute() ? resolved.toString() : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  @Override
  public void close() {
    http.close();
  }

  private HttpRequest.Builder base(String path, String token, Duration timeout) {
    return HttpRequest.newBuilder(baseUrl.resolve(path))
        .timeout(timeout)
        .header("User-Agent", userAgent)
        .header("Authorization", "Bearer " + token);
  }

  private Answer send(HttpRequest request) throws InterruptedException {
    HttpResponse<InputStream> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    } catch (HttpTimeoutException e) {
      return Answer.failed(Failure.TIMEOUT);
    } catch (IOException e) {
      return Answer.failed(Failure.UNREACHABLE);
    }
    JsonNode body = null;
    try (InputStream in = response.body()) {
      byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
      String type = response.headers().firstValue("Content-Type").orElse("");
      if (bytes.length <= MAX_BODY_BYTES && bytes.length > 0 && type.contains("json")) {
        body = JSON.readTree(bytes);
      }
    } catch (HttpTimeoutException e) {
      return Answer.failed(Failure.TIMEOUT);
    } catch (IOException e) {
      return Answer.failed(Failure.UNREACHABLE);
    } catch (JacksonException e) {
      body = null;
    }
    return new Answer(
        response.statusCode(),
        null,
        body,
        response.headers().firstValue("Location").orElse(null),
        retryAfter(response.headers().firstValue("Retry-After").orElse(null)));
  }

  /**
   * Parses {@code Retry-After}: whole seconds or an HTTP date.
   *
   * @param value the header value, or {@code null}
   * @return the wait (not negative), or {@code null} when absent or invalid
   */
  @Nullable Duration retryAfter(@Nullable String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String v = value.strip();
    if (v.matches("\\d{1,9}")) {
      return Duration.ofSeconds(Long.parseLong(v));
    }
    try {
      Instant at = ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      Duration wait = Duration.between(clock.instant(), at);
      return wait.isNegative() ? Duration.ZERO : wait;
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  static String contentDigest(byte[] sha256) {
    return "sha-256=:" + Base64.getEncoder().encodeToString(sha256) + ":";
  }

  private static SSLContext sslContext(List<X509Certificate> extra) {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      if (extra.isEmpty()) {
        context.init(null, null, null);
        return context;
      }
      TrustManagerFactory system =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      system.init((KeyStore) null);
      KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
      store.load(null, null);
      int i = 0;
      for (var manager : system.getTrustManagers()) {
        if (manager instanceof X509TrustManager x509) {
          for (X509Certificate certificate : x509.getAcceptedIssuers()) {
            store.setCertificateEntry("system-" + i++, certificate);
          }
        }
      }
      for (X509Certificate certificate : extra) {
        store.setCertificateEntry("extra-" + i++, certificate);
      }
      TrustManagerFactory combined =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      combined.init(store);
      context.init(null, combined.getTrustManagers(), null);
      return context;
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("the TLS context for the OFC cannot be created", e);
    }
  }
}
