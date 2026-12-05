package org.openfitnessframework.off.engine.download.internal;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.channels.ClosedByInterruptException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.download.Allowlist;
import org.openfitnessframework.off.engine.download.DownloadSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A minimal HTTPS client for snapshot downloads (PROJ-12): one {@code GET} per hop over HTTP/1.1
 * with {@code Connection: close}. The host is resolved once per hop, every address is checked
 * against the blocked ranges and the allowlist, and the TCP connection goes to a checked address
 * only (no second lookup, so DNS rebinding cannot redirect it). TLS is always verified with the
 * host name. Redirects are followed at most {@value #MAX_REDIRECTS} times, each hop checked again;
 * connection errors, timeouts and HTTP 502/503/504 are retried {@value #MAX_RETRIES} times.
 */
public final class HttpsFetcher {

  /** The largest number of redirects followed. */
  public static final int MAX_REDIRECTS = 3;

  /** The number of retries after the first try. */
  public static final int MAX_RETRIES = 2;

  /** The longest {@code Retry-After} that is honoured; a longer one ends the retries. */
  public static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(60);

  /** The default delay before the first retry; doubled for the second. */
  public static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(1);

  private static final int MAX_HEAD_BYTES = 64 * 1024;
  private static final int MAX_HEADERS = 128;
  private static final Logger LOG = LoggerFactory.getLogger(HttpsFetcher.class);

  /** Opens TCP connections; replaceable in tests. */
  @FunctionalInterface
  public interface Connector {
    /**
     * Connects a socket.
     *
     * @param address the checked address and port
     * @param timeoutMillis the connect timeout
     * @return the connected socket
     * @throws IOException if the connection fails ({@link SocketTimeoutException} on timeout)
     */
    Socket connect(InetSocketAddress address, int timeoutMillis) throws IOException;
  }

  /** Waits between retries; replaceable in tests. */
  @FunctionalInterface
  public interface Sleeper {
    /**
     * Waits.
     *
     * @param delay the delay
     * @throws InterruptedException if interrupted
     */
    void sleep(Duration delay) throws InterruptedException;
  }

  /** Consumes the decoded body of a successful response. */
  @FunctionalInterface
  public interface BodyHandler {
    /**
     * Consumes one body. Called once per try; a retry calls it again from the first byte.
     *
     * @param body the decoded body
     * @param announcedLength the {@code Content-Length} of an unencoded body, or {@code -1}
     * @throws IOException if reading the body fails
     * @throws DownloadException if the body violates a limit or an expectation
     */
    void accept(InputStream body, long announcedLength) throws IOException, DownloadException;
  }

  /**
   * The default connector: a plain socket with a connect timeout, never through a proxy, so that
   * the connection goes to exactly the checked address.
   */
  public static final Connector PLAIN =
      (address, timeoutMillis) -> {
        Socket socket = new Socket(Proxy.NO_PROXY);
        try {
          socket.connect(address, timeoutMillis);
          return socket;
        } catch (IOException e) {
          socket.close();
          throw e;
        }
      };

  private final DownloadSettings settings;
  private final SSLSocketFactory tls;
  private final Connector connector;
  private final Sleeper sleeper;
  private final Duration retryDelay;
  private final Clock clock;
  private final String userAgent;

  /**
   * Creates the client with the default connector, sleeper and retry delay.
   *
   * @param settings the download settings
   */
  public HttpsFetcher(DownloadSettings settings) {
    this(settings, PLAIN, Thread::sleep, DEFAULT_RETRY_DELAY, Clock.systemUTC());
  }

  /**
   * Creates the client.
   *
   * @param settings the download settings
   * @param connector opens TCP connections
   * @param sleeper waits between retries
   * @param retryDelay the delay before the first retry (doubled for the next)
   * @param clock the clock for {@code Retry-After} dates
   */
  public HttpsFetcher(
      DownloadSettings settings,
      Connector connector,
      Sleeper sleeper,
      Duration retryDelay,
      Clock clock) {
    this.settings = settings;
    this.tls = socketFactory(settings.extraCertificates());
    this.connector = connector;
    this.sleeper = sleeper;
    this.retryDelay = retryDelay;
    this.clock = clock;
    this.userAgent = "off-engine/" + OffEngineInfo.version();
  }

  /**
   * The value of the {@code User-Agent} header.
   *
   * @return {@code off-engine/<version>}
   */
  public String userAgent() {
    return userAgent;
  }

  /**
   * Checks a URL without any network access: scheme {@code https}, no user info, and port 443 or a
   * port the allowlist can allow for this host.
   *
   * @param url the URL
   * @throws DownloadException {@code DOWNLOAD_BLOCKED} if it may not be fetched
   */
  public void checkUrl(TargetUrl url) throws DownloadException {
    if (!url.scheme().equals("https")) {
      throw blocked(url, "only https URLs are downloaded, not " + printable(url.scheme()));
    }
    if (url.userInfo()) {
      throw blocked(url, "URLs with user info are not downloaded");
    }
    int port = url.port();
    if (port == TargetUrl.HTTPS_PORT) {
      return;
    }
    Allowlist allowlist = settings.allowlist();
    InetAddress literal = url.address();
    boolean possible =
        allowlist.coversHost(url.host(), port)
            || (literal != null
                ? allowlist.coversAddress(literal, port)
                : allowlist.coversAnyAddressOn(port));
    if (!possible) {
      throw blocked(
          url, "the port is not allowed for this host (only 443 without an allowlist entry)");
    }
  }

  /**
   * Downloads a URL and passes the decoded body to the handler.
   *
   * @param url the URL
   * @param deadline the deadline of the order
   * @param handler consumes the body (once per try)
   * @throws DownloadException with the code the order is rejected with
   */
  public void fetch(String url, Deadline deadline, BodyHandler handler) throws DownloadException {
    TargetUrl start = TargetUrl.parse(url, OfeCode.DOWNLOAD_BLOCKED);
    for (int attempt = 0; ; attempt++) {
      try {
        fetchOnce(start, deadline, handler);
        return;
      } catch (DownloadException e) {
        if (!e.retryable() || attempt >= MAX_RETRIES) {
          throw e;
        }
        Duration delay = retryDelay.multipliedBy(1L << attempt);
        Duration asked = e.retryAfter();
        if (asked != null && asked.compareTo(delay) > 0) {
          delay = asked;
        }
        if (deadline.remaining().compareTo(delay) <= 0) {
          throw DownloadException.of(
              OfeCode.DOWNLOAD_TIMEOUT,
              start.describe() + ": the time limit of the order passed before the next try");
        }
        LOG.info(
            "download.retry: {} (try {} of {}, {})",
            start.describe(),
            attempt + 2,
            MAX_RETRIES + 1,
            e.code());
        try {
          sleeper.sleep(delay);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw DownloadException.of(
              OfeCode.DOWNLOAD_FAILED, start.describe() + ": the download was cancelled");
        }
      }
    }
  }

  private void fetchOnce(TargetUrl start, Deadline deadline, BodyHandler handler)
      throws DownloadException {
    TargetUrl url = start;
    for (int redirects = 0; ; redirects++) {
      Response response = request(url, deadline);
      try {
        int status = response.status();
        if (status == 200) {
          body(url, response, handler);
          return;
        }
        if (isRedirect(status)) {
          String location = response.header("location");
          if (location == null) {
            throw failed(url, "HTTP status " + status + " without a Location header");
          }
          if (redirects >= MAX_REDIRECTS) {
            throw failed(url, "more than " + MAX_REDIRECTS + " redirects");
          }
          TargetUrl next = url.resolve(location);
          checkUrl(next);
          url = next;
          continue;
        }
        if (status == 502 || status == 503 || status == 504) {
          Duration retryAfter = retryAfter(response.header("retry-after"));
          if (retryAfter != null && retryAfter.compareTo(MAX_RETRY_AFTER) > 0) {
            throw failed(
                url,
                "HTTP status "
                    + status
                    + " with Retry-After longer than "
                    + MAX_RETRY_AFTER.toSeconds()
                    + " s");
          }
          throw new DownloadException(
              OfeCode.DOWNLOAD_FAILED,
              url.describe() + ": HTTP status " + status,
              true,
              retryAfter);
        }
        throw failed(url, "HTTP status " + status);
      } finally {
        closeQuietly(response.socket());
      }
    }
  }

  private static boolean isRedirect(int status) {
    return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
  }

  // ------------------------------------------------------------------------------ connection

  /** A response head and the open socket. */
  private record Response(
      Socket socket, InputStream in, int status, Map<String, List<String>> headers) {
    @Nullable String header(String name) {
      List<String> values = headers.get(name);
      return values == null ? null : values.get(0);
    }
  }

  private Response request(TargetUrl url, Deadline deadline) throws DownloadException {
    checkUrl(url);
    List<InetAddress> addresses = checkedAddresses(url);
    SSLSocket socket = connect(url, addresses, deadline);
    boolean ok = false;
    try {
      String head =
          "GET "
              + url.requestTarget()
              + " HTTP/1.1\r\n"
              + "Host: "
              + url.hostHeader()
              + "\r\n"
              + "User-Agent: "
              + userAgent
              + "\r\n"
              + "Accept-Encoding: gzip, identity\r\n"
              + "Connection: close\r\n\r\n";
      OutputStream out = socket.getOutputStream();
      out.write(HttpStreams.ascii(head));
      out.flush();
      InputStream in =
          new BufferedInputStream(
              new HttpStreams.TimedInputStream(
                  socket, socket.getInputStream(), settings.idleTimeout(), deadline));
      Response response = readHead(url, socket, in);
      ok = true;
      return response;
    } catch (IOException e) {
      throw readFailure(url, e);
    } finally {
      if (!ok) {
        closeQuietly(socket);
      }
    }
  }

  private List<InetAddress> checkedAddresses(TargetUrl url) throws DownloadException {
    List<InetAddress> addresses;
    InetAddress literal = url.address();
    if (literal != null) {
      addresses = List.of(literal);
    } else {
      try {
        addresses = List.copyOf(settings.resolver().resolve(url.host()));
      } catch (UnknownHostException e) {
        throw new DownloadException(
            OfeCode.DOWNLOAD_FAILED,
            url.describe() + ": the host name cannot be resolved",
            true,
            null);
      }
      if (addresses.isEmpty()) {
        throw new DownloadException(
            OfeCode.DOWNLOAD_FAILED, url.describe() + ": the host has no address", true, null);
      }
    }
    Allowlist allowlist = settings.allowlist();
    int port = url.port();
    boolean hostCovered = allowlist.coversHost(url.host(), port);
    for (InetAddress address : addresses) {
      boolean ok =
          hostCovered
              || allowlist.coversAddress(address, port)
              || (port == TargetUrl.HTTPS_PORT && !AddressPolicy.isBlocked(address));
      if (!ok) {
        if (port != TargetUrl.HTTPS_PORT) {
          throw blocked(
              url, "the port is not allowed for this host (only 443 without an allowlist entry)");
        }
        throw blocked(
            url,
            literal != null
                ? "the address is in a blocked range"
                : "the host resolves to an address in a blocked range");
      }
    }
    return addresses;
  }

  private SSLSocket connect(TargetUrl url, List<InetAddress> addresses, Deadline deadline)
      throws DownloadException {
    IOException last = null;
    boolean deadlineBound = false;
    for (InetAddress address : addresses) {
      if (deadline.passed()) {
        break;
      }
      deadlineBound = deadline.bounds(settings.connectTimeout());
      Socket plain;
      try {
        plain =
            connector.connect(
                new InetSocketAddress(address, url.port()),
                deadline.timeoutMillis(settings.connectTimeout()));
      } catch (IOException e) {
        last = e;
        continue;
      }
      return handshake(url, plain, deadline);
    }
    if (deadline.passed() || (deadlineBound && last instanceof SocketTimeoutException)) {
      throw DownloadException.of(
          OfeCode.DOWNLOAD_TIMEOUT, url.describe() + ": the time limit of the order passed");
    }
    if (last instanceof SocketTimeoutException) {
      throw new DownloadException(
          OfeCode.DOWNLOAD_TIMEOUT, url.describe() + ": the connection timed out", true, null);
    }
    if (isInterrupt(last)) {
      throw cancelled(url);
    }
    throw new DownloadException(
        OfeCode.DOWNLOAD_FAILED,
        url.describe()
            + ": the connection failed"
            + (last == null ? "" : " (" + last.getClass().getSimpleName() + ")"),
        true,
        null);
  }

  private SSLSocket handshake(TargetUrl url, Socket plain, Deadline deadline)
      throws DownloadException {
    SSLSocket socket = null;
    boolean deadlineBound = deadline.bounds(settings.connectTimeout());
    try {
      socket = (SSLSocket) tls.createSocket(plain, url.host(), url.port(), true);
      SSLParameters parameters = socket.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      if (url.address() == null) {
        try {
          parameters.setServerNames(List.of(new SNIHostName(url.host())));
        } catch (IllegalArgumentException e) {
          // a name SNI cannot carry (e.g. with "_"); the certificate is still checked
        }
      }
      socket.setSSLParameters(parameters);
      socket.setSoTimeout(deadline.timeoutMillis(settings.connectTimeout()));
      socket.startHandshake();
      return socket;
    } catch (SocketTimeoutException e) {
      closeQuietly(socket == null ? plain : socket);
      if (deadlineBound) {
        throw DownloadException.of(
            OfeCode.DOWNLOAD_TIMEOUT, url.describe() + ": the time limit of the order passed");
      }
      throw new DownloadException(
          OfeCode.DOWNLOAD_TIMEOUT, url.describe() + ": the TLS handshake timed out", true, null);
    } catch (SSLException e) {
      closeQuietly(socket == null ? plain : socket);
      throw failed(url, "the TLS connection failed; the server certificate does not verify");
    } catch (IOException e) {
      closeQuietly(socket == null ? plain : socket);
      if (isInterrupt(e)) {
        throw cancelled(url);
      }
      throw new DownloadException(
          OfeCode.DOWNLOAD_FAILED,
          url.describe() + ": the connection failed (" + e.getClass().getSimpleName() + ")",
          true,
          null);
    }
  }

  private static Response readHead(TargetUrl url, Socket socket, InputStream in)
      throws IOException, DownloadException {
    int[] budget = {MAX_HEAD_BYTES};
    while (true) {
      String statusLine = HttpStreams.readLine(in, MAX_HEAD_BYTES, budget);
      int status = status(statusLine);
      if (status < 0) {
        throw failed(url, "the response is not HTTP/1.x");
      }
      Map<String, List<String>> headers = new LinkedHashMap<>();
      int count = 0;
      for (String line = HttpStreams.readLine(in, MAX_HEAD_BYTES, budget);
          !line.isEmpty();
          line = HttpStreams.readLine(in, MAX_HEAD_BYTES, budget)) {
        if (++count > MAX_HEADERS) {
          throw failed(url, "the response has too many header fields");
        }
        int colon = line.indexOf(':');
        if (colon <= 0) {
          throw failed(url, "the response has a malformed header field");
        }
        String name = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
        headers
            .computeIfAbsent(name, k -> new ArrayList<>())
            .add(line.substring(colon + 1).strip());
      }
      if (status >= 100 && status < 200) {
        if (status == 101) {
          throw failed(url, "the server switched protocols");
        }
        continue; // interim response
      }
      return new Response(socket, in, status, headers);
    }
  }

  private static int status(String line) {
    if (!line.startsWith("HTTP/1.") || line.length() < 12 || line.charAt(8) != ' ') {
      return -1;
    }
    String code = line.substring(9, 12);
    if (!code.chars().allMatch(c -> c >= '0' && c <= '9')
        || (line.length() > 12 && line.charAt(12) != ' ')) {
      return -1;
    }
    return Integer.parseInt(code);
  }

  // ------------------------------------------------------------------------------ body

  private void body(TargetUrl url, Response response, BodyHandler handler)
      throws DownloadException {
    long contentLength = -1;
    List<String> lengths = response.headers().get("content-length");
    if (lengths != null) {
      for (String value : lengths) {
        long parsed = parseLength(value);
        if (parsed < 0 || (contentLength >= 0 && parsed != contentLength)) {
          throw failed(url, "the response has an invalid Content-Length");
        }
        contentLength = parsed;
      }
    }
    String transfer = joined(response.headers().get("transfer-encoding"));
    String encoding = joined(response.headers().get("content-encoding"));
    boolean gzip;
    if (encoding == null || encoding.equals("identity")) {
      gzip = false;
    } else if (encoding.equals("gzip") || encoding.equals("x-gzip")) {
      gzip = true;
    } else {
      throw failed(url, "the content encoding " + printable(encoding) + " is not supported");
    }
    try {
      InputStream framed;
      if (transfer != null) {
        if (!transfer.equals("chunked")) {
          throw failed(url, "the transfer encoding " + printable(transfer) + " is not supported");
        }
        framed = new HttpStreams.ChunkedInputStream(response.in());
      } else if (contentLength >= 0) {
        framed = new HttpStreams.LengthInputStream(response.in(), contentLength);
      } else {
        framed = response.in();
      }
      InputStream decoded = gzip ? new GZIPInputStream(framed, 64 * 1024) : framed;
      handler.accept(decoded, gzip || transfer != null ? -1 : contentLength);
    } catch (ZipException e) {
      throw failed(url, "the gzip content cannot be decoded");
    } catch (IOException e) {
      throw readFailure(url, e);
    }
  }

  private static DownloadException readFailure(TargetUrl url, IOException e) {
    if (e instanceof HttpStreams.DeadlineExceeded) {
      return DownloadException.of(
          OfeCode.DOWNLOAD_TIMEOUT, url.describe() + ": the time limit of the order passed");
    }
    if (e instanceof HttpStreams.IdleTimeout) {
      return new DownloadException(
          OfeCode.DOWNLOAD_TIMEOUT,
          url.describe() + ": no data arrived within the idle timeout",
          true,
          null);
    }
    if (isInterrupt(e)) {
      return cancelled(url);
    }
    return new DownloadException(
        OfeCode.DOWNLOAD_FAILED,
        url.describe() + ": the connection broke off (" + e.getClass().getSimpleName() + ")",
        true,
        null);
  }

  private static boolean isInterrupt(@Nullable IOException e) {
    return Thread.currentThread().isInterrupted()
        || e instanceof ClosedByInterruptException
        || (e instanceof InterruptedIOException && !(e instanceof SocketTimeoutException));
  }

  private static long parseLength(String value) {
    if (value.isEmpty() || value.length() > 18 || !value.chars().allMatch(Character::isDigit)) {
      return -1;
    }
    return Long.parseLong(value);
  }

  private static @Nullable String joined(@Nullable List<String> values) {
    if (values == null) {
      return null;
    }
    String text = String.join(",", values).toLowerCase(Locale.ROOT).replace(" ", "");
    return text.isEmpty() ? null : text;
  }

  private @Nullable Duration retryAfter(@Nullable String value) {
    if (value == null) {
      return null;
    }
    String text = value.strip();
    if (!text.isEmpty() && text.length() < 12 && text.chars().allMatch(Character::isDigit)) {
      return Duration.ofSeconds(Long.parseLong(text));
    }
    try {
      ZonedDateTime date = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME);
      Duration delay = Duration.between(clock.instant(), date.toInstant());
      return delay.isNegative() ? Duration.ZERO : delay;
    } catch (DateTimeParseException e) {
      return null; // an unreadable value is ignored
    }
  }

  // ------------------------------------------------------------------------------ helpers

  private static DownloadException blocked(TargetUrl url, String reason) {
    return DownloadException.of(OfeCode.DOWNLOAD_BLOCKED, url.describe() + ": " + reason);
  }

  private static DownloadException failed(TargetUrl url, String reason) {
    return DownloadException.of(OfeCode.DOWNLOAD_FAILED, url.describe() + ": " + reason);
  }

  private static DownloadException cancelled(TargetUrl url) {
    return DownloadException.of(
        OfeCode.DOWNLOAD_FAILED, url.describe() + ": the download was cancelled");
  }

  private static String printable(String text) {
    String cut = text.length() > 32 ? text.substring(0, 32) + "…" : text;
    return cut.replaceAll("[^\\x21-\\x7e]", "?");
  }

  private static void closeQuietly(@Nullable Socket socket) {
    if (socket == null) {
      return;
    }
    try {
      socket.close();
    } catch (IOException e) {
      // nothing more to do
    }
  }

  /**
   * The TLS socket factory: the system trust store plus the extra CA certificates; host names are
   * verified on every connection.
   */
  private static SSLSocketFactory socketFactory(List<X509Certificate> extra) {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      if (extra.isEmpty()) {
        context.init(null, null, null);
        return context.getSocketFactory();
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
      return context.getSocketFactory();
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("the TLS context for downloads cannot be created", e);
    }
  }
}
