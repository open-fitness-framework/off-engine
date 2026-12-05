package org.openfitnessframework.off.engine.download.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.chunked;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.concat;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.gzip;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.head;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.response;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.download.Allowlist;
import org.openfitnessframework.off.engine.download.DownloadSettings;
import org.openfitnessframework.off.engine.download.HostResolver;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;

/** The HTTPS client against a local test server: AC-6 to AC-13, AC-16, AC-18, AC-23. */
class HttpsFetcherTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC);

  private TestHttpsServer server;
  private final List<InetSocketAddress> connected = Collections.synchronizedList(new ArrayList<>());
  private final List<Duration> sleeps = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void start() throws IOException {
    server = new TestHttpsServer();
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
  }

  // ------------------------------------------------------------------------------ helpers

  private static DownloadSettings settings(List<String> allow, HostResolver resolver) {
    return settings(allow, resolver, Duration.ofSeconds(10), Duration.ofMinutes(5));
  }

  private static DownloadSettings settings(
      List<String> allow, HostResolver resolver, Duration idle, Duration total) {
    return new DownloadSettings(
        Allowlist.of(allow),
        List.of(TestTls.get().ca()),
        1 << 20,
        4 << 20,
        Duration.ofSeconds(5),
        idle,
        total,
        4,
        resolver);
  }

  private HttpsFetcher fetcher(DownloadSettings settings) {
    return fetcher(settings, HttpsFetcher.PLAIN);
  }

  private HttpsFetcher fetcher(DownloadSettings settings, HttpsFetcher.Connector connector) {
    return new HttpsFetcher(
        settings,
        (address, timeout) -> {
          connected.add(address);
          return connector.connect(address, timeout);
        },
        sleeps::add,
        Duration.ofMillis(1),
        CLOCK);
  }

  private HttpsFetcher local() {
    return fetcher(settings(List.of("localhost"), HostResolver.SYSTEM));
  }

  private static String fetch(HttpsFetcher fetcher, String url) throws DownloadException {
    return fetch(fetcher, url, Deadline.after(Duration.ofMinutes(5)));
  }

  private static String fetch(HttpsFetcher fetcher, String url, Deadline deadline)
      throws DownloadException {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    fetcher.fetch(
        url,
        deadline,
        (in, announced) -> {
          body.reset();
          in.transferTo(body);
        });
    return body.toString(UTF_8);
  }

  private static OfeCode code(HttpsFetcher fetcher, String url) {
    try {
      fetch(fetcher, url);
    } catch (DownloadException e) {
      return e.code();
    }
    throw new AssertionError("the download succeeded");
  }

  private static DownloadException failure(HttpsFetcher fetcher, String url) {
    try {
      fetch(fetcher, url);
    } catch (DownloadException e) {
      return e;
    }
    throw new AssertionError("the download succeeded");
  }

  private static HostResolver resolvesTo(String... addresses) {
    return host -> {
      List<InetAddress> out = new ArrayList<>();
      for (String a : addresses) {
        out.add(InetAddress.getAllByName(a)[0]);
      }
      return out;
    };
  }

  // ------------------------------------------------------------------------------ AC-12, AC-13

  @Test
  void sendsOnlyNeutralHeaders() throws Exception {
    server.ok("/data.csv", "a,b\n1,2\n".getBytes(UTF_8));
    assertThat(fetch(local(), server.url("/data.csv?token=secret"))).isEqualTo("a,b\n1,2\n");
    TestHttpsServer.Request request = server.requests().get(0);
    assertThat(request.method()).isEqualTo("GET");
    assertThat(request.target()).isEqualTo("/data.csv?token=secret");
    assertThat(request.headers())
        .containsOnlyKeys("host", "user-agent", "accept-encoding", "connection");
    assertThat(request.header("user-agent")).isEqualTo("off-engine/" + OffEngineInfo.version());
    assertThat(request.header("accept-encoding")).isEqualTo("gzip, identity");
    assertThat(request.header("host")).isEqualTo("localhost:" + server.port());
    assertThat(local().userAgent()).startsWith("off-engine/");
  }

  @Test
  void decodesGzipBeforeHandingOverTheBody() throws Exception {
    byte[] body = "decoded content".getBytes(UTF_8);
    server.route(
        "/g", (r, out) -> out.write(response(200, Map.of("Content-Encoding", "gzip"), gzip(body))));
    server.route(
        "/gc",
        (r, out) ->
            out.write(
                concat(
                    head(200, Map.of("Content-Encoding", "x-gzip", "Transfer-Encoding", "chunked")),
                    chunked(gzip(body)))));
    server.route(
        "/id", (r, out) -> out.write(response(200, Map.of("Content-Encoding", "identity"), body)));
    AtomicLong announced = new AtomicLong(-2);
    local()
        .fetch(
            server.url("/g"),
            Deadline.after(Duration.ofMinutes(1)),
            (in, length) -> {
              announced.set(length);
              in.readAllBytes();
            });
    assertThat(announced).hasValue(-1); // the compressed length says nothing about the data
    assertThat(fetch(local(), server.url("/g"))).isEqualTo("decoded content");
    assertThat(fetch(local(), server.url("/gc"))).isEqualTo("decoded content");
    assertThat(fetch(local(), server.url("/id"))).isEqualTo("decoded content");
  }

  @Test
  void otherContentEncodingsFail() {
    server.route(
        "/br", (r, out) -> out.write(response(200, Map.of("Content-Encoding", "br"), new byte[3])));
    server.route(
        "/bad",
        (r, out) -> out.write(response(200, Map.of("Content-Encoding", "gzip"), new byte[20])));
    server.route(
        "/te",
        (r, out) -> out.write(response(200, Map.of("Transfer-Encoding", "gzip"), new byte[3])));
    assertThat(failure(local(), server.url("/br")).getMessage())
        .contains("content encoding br is not supported");
    assertThat(code(local(), server.url("/bad"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(local(), server.url("/te"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(server.count("/bad")).isEqualTo(1); // not retried
  }

  @Test
  void readsChunkedAndUnframedBodiesAndSkipsInterimResponses() throws Exception {
    server.route(
        "/c",
        (r, out) ->
            out.write(
                concat(
                    head(200, Map.of("Transfer-Encoding", "chunked")),
                    chunked("ab".getBytes(UTF_8), "cde".getBytes(UTF_8)))));
    server.route(
        "/raw",
        (r, out) ->
            out.write(
                concat(head(100, Map.of()), head(200, Map.of()), "until close".getBytes(UTF_8))));
    assertThat(fetch(local(), server.url("/c"))).isEqualTo("abcde");
    assertThat(fetch(local(), server.url("/raw"))).isEqualTo("until close");
  }

  @Test
  void malformedResponsesFail() {
    server.route("/junk", (r, out) -> out.write("SPDY/9 nonsense\r\n\r\n".getBytes(UTF_8)));
    server.route(
        "/header", (r, out) -> out.write("HTTP/1.1 200 OK\r\nno colon\r\n\r\n".getBytes(UTF_8)));
    server.route(
        "/length",
        (r, out) -> out.write(head(200, Map.of("Content-Length", "1", "content-length", "2"))));
    server.route("/switch", (r, out) -> out.write(head(101, Map.of())));
    server.route(
        "/chunk",
        (r, out) ->
            out.write(
                concat(
                    head(200, Map.of("Transfer-Encoding", "chunked")), "zz\r\n".getBytes(UTF_8))));
    assertThat(code(local(), server.url("/junk"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(local(), server.url("/header"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(local(), server.url("/length"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(local(), server.url("/switch"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(local(), server.url("/chunk"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
  }

  @Test
  void aBodyThatEndsBeforeContentLengthIsRetriedAndThenFails() {
    server.route(
        "/short",
        (r, out) -> out.write(concat(head(200, Map.of("Content-Length", "100")), new byte[10])));
    DownloadException e = failure(local(), server.url("/short"));
    assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(e.getMessage()).contains("broke off");
    assertThat(server.count("/short")).isEqualTo(3);
  }

  // ------------------------------------------------------------------------------ AC-6

  @Test
  void blocksOtherSchemesUserInfoAndPortsWithoutConnecting() {
    HttpsFetcher fetcher = fetcher(settings(List.of(), HostResolver.SYSTEM));
    assertThat(code(fetcher, "http://localhost:" + server.port() + "/a"))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher, "ftp://files.example.org/a")).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher, "https://user:pw@files.example.org/a"))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher, server.url("/a"))).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher, "not a url")).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(failure(fetcher, "https://user:pw@files.example.org/a?q=1").getMessage())
        .isEqualTo("https://files.example.org/a: URLs with user info are not downloaded");
    assertThat(failure(fetcher, server.url("/a")).getMessage())
        .isEqualTo(
            "https://localhost/a: the port is not allowed for this host (only 443 without an"
                + " allowlist entry)");
    assertThat(connected).isEmpty();
    assertThat(server.connections()).isZero();
  }

  // ------------------------------------------------------------------------------ AC-7, EC-4, EC-5

  @Test
  void blocksHostsResolvingToBlockedAddressesWithoutConnecting() {
    for (String address :
        List.of(
            "127.0.0.1", "10.1.2.3", "169.254.169.254", "::1", "fd00::1", "::ffff:192.168.1.1")) {
      HttpsFetcher fetcher = fetcher(settings(List.of(), resolvesTo(address)));
      DownloadException e = failure(fetcher, "https://internal.example.org/x?secret=1");
      assertThat(e.code()).as(address).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
      assertThat(e.getMessage())
          .isEqualTo(
              "https://internal.example.org/x: the host resolves to an address in a blocked range")
          .doesNotContain(address);
    }
    assertThat(connected).isEmpty();
  }

  @Test
  void blocksWhenAnyResolvedAddressIsBlocked() {
    HttpsFetcher fetcher = fetcher(settings(List.of(), resolvesTo("8.8.8.8", "10.0.0.1")));
    assertThat(code(fetcher, "https://mixed.example.org/x")).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(connected).isEmpty();
  }

  @Test
  void normalisesNumericHostsBeforeChecking() {
    AtomicInteger lookups = new AtomicInteger();
    HttpsFetcher fetcher =
        fetcher(
            settings(
                List.of(),
                host -> {
                  lookups.incrementAndGet();
                  return List.of(InetAddress.getAllByName("8.8.8.8")[0]);
                }));
    for (String url :
        List.of(
            "https://2130706433/",
            "https://0x7f.1/",
            "https://0177.0.0.1/",
            "https://127.1/",
            "https://[::1]/",
            "https://[::ffff:7f00:1]/",
            "https://0.0.0.0/",
            "https://255.255.255.255/")) {
      DownloadException e = failure(fetcher, url);
      assertThat(e.code()).as(url).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
      assertThat(e.getMessage()).as(url).contains("the address is in a blocked range");
    }
    assertThat(lookups).hasValue(0);
    assertThat(connected).isEmpty();
  }

  // ------------------------------------------------------------------------------ AC-8

  @Test
  void connectsOnlyToTheCheckedAddress() throws Exception {
    server.ok("/r", "pinned".getBytes(UTF_8));
    AtomicInteger lookups = new AtomicInteger();
    HostResolver rebinding =
        host ->
            List.of(
                InetAddress.getAllByName(
                    lookups.getAndIncrement() == 0 ? "127.0.0.1" : "192.0.2.10")[0]);
    HttpsFetcher fetcher = fetcher(settings(List.of("127.0.0.1/32"), rebinding));
    assertThat(fetch(fetcher, server.url("rebind.test", "/r"))).isEqualTo("pinned");
    assertThat(lookups).hasValue(1);
    assertThat(connected)
        .extracting(a -> a.getAddress().getHostAddress())
        .containsExactly("127.0.0.1");
    assertThat(server.requests().get(0).header("host")).isEqualTo("rebind.test:" + server.port());
  }

  // ------------------------------------------------------------------------------ AC-9

  @Test
  void allowlistReopensExactlyTheListedDestinations() throws Exception {
    server.ok("/a", "ok".getBytes(UTF_8));
    String url = server.url("/a");
    HostResolver system = HostResolver.SYSTEM;
    assertThat(fetch(fetcher(settings(List.of("localhost"), system)), url)).isEqualTo("ok");
    assertThat(fetch(fetcher(settings(List.of("LOCALHOST:" + server.port()), system)), url))
        .isEqualTo("ok");
    assertThat(fetch(fetcher(settings(List.of("127.0.0.0/8"), resolvesTo("127.0.0.1"))), url))
        .isEqualTo("ok");
    assertThat(
            fetch(
                fetcher(settings(List.of("127.0.0.1:" + server.port()), system)),
                server.url("127.0.0.1", "/a")))
        .isEqualTo("ok");
    int other = server.port() == 65000 ? 65001 : 65000;
    connected.clear();
    assertThat(code(fetcher(settings(List.of("localhost:" + other), system)), url))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher(settings(List.of("other.test"), system)), url))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher(settings(List.of("10.0.0.0/8"), resolvesTo("127.0.0.1"))), url))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(code(fetcher(settings(List.of("127.0.0.1:" + other), resolvesTo("127.0.0.1"))), url))
        .isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(connected).isEmpty();
  }

  // ------------------------------------------------------------------------------ AC-10

  @Test
  void followsUpToThreeRedirectsAndChecksEveryHop() throws Exception {
    server.route(
        "/r1", (r, out) -> out.write(response(301, Map.of("Location", "/r2"), new byte[0])));
    server.route(
        "/r2",
        (r, out) -> out.write(response(302, Map.of("Location", server.url("/r3")), new byte[0])));
    server.route(
        "/r3", (r, out) -> out.write(response(307, Map.of("Location", "r4"), new byte[0])));
    server.route(
        "/r4", (r, out) -> out.write(response(308, Map.of("Location", "/end"), new byte[0])));
    server.ok("/end", "end".getBytes(UTF_8));
    assertThat(fetch(local(), server.url("/r2"))).isEqualTo("end");
    DownloadException tooMany = failure(local(), server.url("/r1"));
    assertThat(tooMany.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(tooMany.getMessage()).contains("more than 3 redirects");
    assertThat(server.count("/r1")).isEqualTo(1); // not retried
  }

  @Test
  void refusesRedirectsToHttpOrBlockedDestinations() {
    server.route(
        "/to-http",
        (r, out) ->
            out.write(response(302, Map.of("Location", "http://localhost/x"), new byte[0])));
    server.route(
        "/to-metadata",
        (r, out) ->
            out.write(
                response(
                    303,
                    Map.of("Location", "https://169.254.169.254/latest/meta-data?x=1"),
                    new byte[0])));
    server.route(
        "/to-name",
        (r, out) ->
            out.write(response(303, Map.of("Location", "https://evil.test/y"), new byte[0])));
    server.route("/no-location", (r, out) -> out.write(response(302, Map.of(), new byte[0])));
    server.route(
        "/bad-location",
        (r, out) -> out.write(response(302, Map.of("Location", "https://[bad/"), new byte[0])));
    HttpsFetcher fetcher =
        fetcher(
            settings(
                List.of("localhost"),
                host ->
                    host.equals("localhost")
                        ? List.of(InetAddress.getAllByName("127.0.0.1")[0])
                        : List.of(InetAddress.getAllByName("10.9.9.9")[0])));
    assertThat(code(fetcher, server.url("/to-http"))).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    DownloadException metadata = failure(fetcher, server.url("/to-metadata"));
    assertThat(metadata.code()).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(metadata.getMessage()).startsWith("https://169.254.169.254/latest/meta-data:");
    DownloadException name = failure(fetcher, server.url("/to-name"));
    assertThat(name.code()).isEqualTo(OfeCode.DOWNLOAD_BLOCKED);
    assertThat(name.getMessage()).doesNotContain("10.9.9.9");
    assertThat(code(fetcher, server.url("/no-location"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(code(fetcher, server.url("/bad-location"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(connected)
        .extracting(a -> a.getAddress().getHostAddress())
        .containsOnly("127.0.0.1");
  }

  // ------------------------------------------------------------------------------ AC-11

  @Test
  void certificatesAreAlwaysVerified() throws Exception {
    try (TestHttpsServer untrusted = new TestHttpsServer(TestTls.get().untrustedServer())) {
      untrusted.ok("/a", "x".getBytes(UTF_8));
      DownloadException e = failure(local(), untrusted.url("/a"));
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
      assertThat(e.getMessage()).contains("certificate does not verify");
      assertThat(untrusted.connections()).isEqualTo(1); // not retried
      assertThat(untrusted.requests()).isEmpty();
    }
    // without the test CA the trusted test server is not trusted either
    server.ok("/a", "x".getBytes(UTF_8));
    DownloadSettings noCa =
        new DownloadSettings(
            Allowlist.of(List.of("localhost")),
            List.of(),
            1000,
            1000,
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            1,
            HostResolver.SYSTEM);
    assertThat(code(fetcher(noCa), server.url("/a"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    // the certificate must name the host
    assertThat(
            code(
                fetcher(settings(List.of("other.test"), resolvesTo("127.0.0.1"))),
                server.url("other.test", "/a")))
        .isEqualTo(OfeCode.DOWNLOAD_FAILED);
  }

  // ------------------------------------------------------------------------------ AC-18, EC-7

  @Test
  void retriesGatewayErrorsTwiceWithIncreasingDelay() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    server.route(
        "/flaky",
        (r, out) ->
            out.write(
                calls.incrementAndGet() < 3
                    ? response(503, Map.of(), new byte[0])
                    : response(200, Map.of(), "third time".getBytes(UTF_8))));
    assertThat(fetch(local(), server.url("/flaky"))).isEqualTo("third time");
    assertThat(sleeps).containsExactly(Duration.ofMillis(1), Duration.ofMillis(2));
    for (int status : new int[] {502, 504}) {
      server.route("/down", (r, out) -> out.write(response(status, Map.of(), new byte[0])));
      long before = server.count("/down");
      DownloadException e = failure(local(), server.url("/down"));
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
      assertThat(e.getMessage()).contains("HTTP status " + status);
      assertThat(server.count("/down") - before).isEqualTo(3);
    }
  }

  @Test
  void otherErrorStatusesFailImmediately() {
    for (int status : new int[] {204, 400, 403, 404, 410, 500, 501}) {
      server.route("/e" + status, (r, out) -> out.write(response(status, Map.of(), new byte[0])));
      assertThat(code(local(), server.url("/e" + status))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
      assertThat(server.count("/e" + status)).isEqualTo(1);
    }
  }

  @Test
  void honoursRetryAfterUpToSixtySeconds() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    String date =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(
            CLOCK.instant().plusSeconds(30).atZone(ZoneOffset.UTC));
    server.route(
        "/later",
        (r, out) ->
            out.write(
                switch (calls.incrementAndGet()) {
                  case 1 -> response(503, Map.of("Retry-After", "5"), new byte[0]);
                  case 2 -> response(503, Map.of("Retry-After", date), new byte[0]);
                  default -> response(200, Map.of(), "ok".getBytes(UTF_8));
                }));
    assertThat(fetch(local(), server.url("/later"))).isEqualTo("ok");
    assertThat(sleeps).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(30));

    server.route(
        "/never", (r, out) -> out.write(response(503, Map.of("Retry-After", "61"), new byte[0])));
    DownloadException e = failure(local(), server.url("/never"));
    assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(e.getMessage()).contains("Retry-After longer than 60 s");
    assertThat(server.count("/never")).isEqualTo(1);

    server.route(
        "/garbage",
        (r, out) -> out.write(response(503, Map.of("Retry-After", "soon"), new byte[0])));
    assertThat(code(local(), server.url("/garbage"))).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(server.count("/garbage")).isEqualTo(3);
  }

  @Test
  void aRetryThatWouldPassTheDeadlineIsATimeout() {
    server.route(
        "/slow", (r, out) -> out.write(response(503, Map.of("Retry-After", "30"), new byte[0])));
    DownloadException e;
    try {
      fetch(local(), server.url("/slow"), Deadline.after(Duration.ofSeconds(10)));
      throw new AssertionError("succeeded");
    } catch (DownloadException x) {
      e = x;
    }
    assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
    assertThat(server.count("/slow")).isEqualTo(1);
  }

  @Test
  void connectionErrorsAndTimeoutsAreRetried() {
    HttpsFetcher refused =
        fetcher(
            settings(List.of("localhost"), resolvesTo("127.0.0.1")),
            (a, t) -> {
              throw new ConnectException("refused");
            });
    DownloadException failed = failure(refused, server.url("/a"));
    assertThat(failed.code()).isEqualTo(OfeCode.DOWNLOAD_FAILED);
    assertThat(failed.getMessage()).contains("the connection failed (ConnectException)");
    assertThat(connected).hasSize(3);

    connected.clear();
    HttpsFetcher slow =
        fetcher(
            settings(List.of("localhost"), resolvesTo("127.0.0.1")),
            (a, t) -> {
              throw new SocketTimeoutException("connect timed out");
            });
    assertThat(code(slow, server.url("/a"))).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
    assertThat(connected).hasSize(3);

    HttpsFetcher unknown =
        fetcher(
            settings(
                List.of("localhost"),
                host -> {
                  throw new UnknownHostException(host);
                }));
    assertThat(failure(unknown, server.url("/a")).getMessage()).contains("cannot be resolved");
    HttpsFetcher empty = fetcher(settings(List.of("localhost"), host -> List.of()));
    assertThat(failure(empty, server.url("/a")).getMessage()).contains("has no address");
  }

  @Test
  void triesTheNextCheckedAddressWhenOneFails() throws Exception {
    server.ok("/a", "second".getBytes(UTF_8));
    HttpsFetcher fetcher =
        fetcher(
            settings(List.of("localhost"), resolvesTo("127.0.0.2", "127.0.0.1")),
            (a, t) -> {
              if (a.getAddress().getHostAddress().equals("127.0.0.2")) {
                throw new ConnectException("refused");
              }
              return HttpsFetcher.PLAIN.connect(a, t);
            });
    assertThat(fetch(fetcher, server.url("/a"))).isEqualTo("second");
  }

  // ------------------------------------------------------------------------------ AC-16

  @Test
  void idleTimeoutIsRetriedAndThenATimeout() {
    server.route(
        "/stall",
        (r, out) -> {
          out.write(head(200, Map.of("Content-Length", "10")));
          out.flush();
          Thread.sleep(2_000);
        });
    HttpsFetcher fetcher =
        fetcher(
            settings(
                List.of("localhost"),
                HostResolver.SYSTEM,
                Duration.ofMillis(150),
                Duration.ofMinutes(1)));
    DownloadException e = failure(fetcher, server.url("/stall"));
    assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
    assertThat(e.getMessage()).contains("idle timeout");
    assertThat(server.count("/stall")).isEqualTo(3);
  }

  @Test
  void theOrderDeadlineStopsADownload() {
    server.route(
        "/trickle",
        (r, out) -> {
          out.write(head(200, Map.of()));
          for (int i = 0; i < 40; i++) {
            out.write('x');
            out.flush();
            Thread.sleep(50);
          }
        });
    HttpsFetcher fetcher = local();
    DownloadException e;
    try {
      fetch(fetcher, server.url("/trickle"), Deadline.after(Duration.ofMillis(400)));
      throw new AssertionError("succeeded");
    } catch (DownloadException x) {
      e = x;
    }
    assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
    assertThat(e.getMessage()).contains("time limit of the order");
    assertThat(e.retryable()).isFalse();
    assertThat(server.count("/trickle")).isEqualTo(1);
  }

  @Test
  void aConnectCutShortByTheDeadlineIsATimeoutWithoutRetry() {
    HttpsFetcher slow =
        fetcher(
            settings(List.of("localhost"), resolvesTo("127.0.0.1")),
            (a, t) -> {
              throw new SocketTimeoutException("connect timed out");
            });
    try {
      fetch(slow, server.url("/a"), Deadline.after(Duration.ofSeconds(2)));
      throw new AssertionError("succeeded");
    } catch (DownloadException e) {
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
      assertThat(e.getMessage()).contains("time limit of the order");
    }
    assertThat(connected).hasSize(1);
  }

  @Test
  void aStalledTlsHandshakeIsATimeout() throws Exception {
    try (java.net.ServerSocket silent =
        new java.net.ServerSocket(0, 5, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      DownloadSettings quick =
          new DownloadSettings(
              Allowlist.of(List.of("localhost")),
              List.of(TestTls.get().ca()),
              1000,
              1000,
              Duration.ofMillis(200),
              Duration.ofSeconds(5),
              Duration.ofMinutes(1),
              1,
              resolvesTo("127.0.0.1"));
      DownloadException e =
          failure(fetcher(quick), "https://localhost:" + silent.getLocalPort() + "/a");
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
      assertThat(e.getMessage()).contains("TLS handshake timed out");
      try {
        fetch(
            fetcher(quick),
            "https://localhost:" + silent.getLocalPort() + "/a",
            Deadline.after(Duration.ofMillis(100)));
        throw new AssertionError("succeeded");
      } catch (DownloadException x) {
        assertThat(x.getMessage()).contains("time limit of the order");
      }
    }
  }

  @Test
  void aPassedDeadlineStopsBeforeConnecting() {
    Deadline passed = Deadline.after(Duration.ofNanos(1));
    assertThat(passed.passed()).isTrue();
    assertThat(passed.remaining()).isEqualTo(Duration.ZERO);
    assertThat(passed.timeoutMillis(Duration.ofSeconds(5))).isEqualTo(1);
    try {
      fetch(local(), server.url("/a"), passed);
      throw new AssertionError("succeeded");
    } catch (DownloadException e) {
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TIMEOUT);
    }
    assertThat(connected).isEmpty();
    assertThat(Deadline.after(Duration.ofDays(1000)).passed()).isFalse();
  }

  @Test
  void handlerFailuresAreNotRetried() {
    server.ok("/a", "data".getBytes(UTF_8));
    AtomicInteger calls = new AtomicInteger();
    try {
      local()
          .fetch(
              server.url("/a"),
              Deadline.after(Duration.ofMinutes(1)),
              (in, length) -> {
                calls.incrementAndGet();
                throw DownloadException.of(OfeCode.DOWNLOAD_TOO_LARGE, "too large");
              });
      throw new AssertionError("succeeded");
    } catch (DownloadException e) {
      assertThat(e.code()).isEqualTo(OfeCode.DOWNLOAD_TOO_LARGE);
    }
    assertThat(calls).hasValue(1);
  }

  @Test
  void anInterruptedRetryIsCancelled() {
    server.route("/busy", (r, out) -> out.write(response(503, Map.of(), new byte[0])));
    HttpsFetcher fetcher =
        new HttpsFetcher(
            settings(List.of("localhost"), HostResolver.SYSTEM),
            HttpsFetcher.PLAIN,
            d -> {
              throw new InterruptedException();
            },
            Duration.ofMillis(1),
            CLOCK);
    DownloadException e = failure(fetcher, server.url("/busy"));
    assertThat(e.getMessage()).contains("cancelled");
    assertThat(Thread.interrupted()).isTrue(); // clears the flag for the next tests
  }

  @Test
  void defaultConstructorUsesTheSettings() {
    HttpsFetcher fetcher = new HttpsFetcher(DownloadSettings.defaults());
    assertThatThrownBy(
            () -> fetcher.checkUrl(TargetUrl.parse("http://x.example/", OfeCode.DOWNLOAD_BLOCKED)))
        .isInstanceOf(DownloadException.class);
  }
}
