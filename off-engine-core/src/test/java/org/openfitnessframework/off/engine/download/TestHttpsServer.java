package org.openfitnessframework.off.engine.download;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;

/**
 * A local HTTPS test server on {@code 127.0.0.1} that answers raw HTTP/1.1, so tests control every
 * byte (status, headers, framing, encodings, stalls). Requests are recorded.
 */
public final class TestHttpsServer implements AutoCloseable {

  /** A received request. */
  public record Request(String method, String target, Map<String, String> headers) {
    /** A header by lower-case name, or {@code null}. */
    public @Nullable String header(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }
  }

  /** Answers one request by writing a raw response. */
  @FunctionalInterface
  public interface Handler {
    void handle(Request request, OutputStream out) throws Exception;
  }

  private final ServerSocket server;
  private final Map<String, Handler> routes = new ConcurrentHashMap<>();
  private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
  private final AtomicInteger connections = new AtomicInteger();
  private final AtomicInteger active = new AtomicInteger();
  private final AtomicInteger maxActive = new AtomicInteger();
  private final Thread acceptor;

  /** Starts a server with the certificate the test CA signed. */
  public TestHttpsServer() throws IOException {
    this(TestTls.get().trustedServer());
  }

  /**
   * Starts a server.
   *
   * @param context the server TLS context
   */
  public TestHttpsServer(SSLContext context) throws IOException {
    server =
        context
            .getServerSocketFactory()
            .createServerSocket(0, 50, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    acceptor = Thread.ofVirtual().start(this::acceptLoop);
  }

  /** The port. */
  public int port() {
    return server.getLocalPort();
  }

  /** {@code https://localhost:<port><path>}. */
  public String url(String path) {
    return "https://localhost:" + port() + path;
  }

  /** {@code https://<host>:<port><path>}. */
  public String url(String host, String path) {
    return "https://" + host + ":" + port() + path;
  }

  /** Routes a path (without query) to a handler. */
  public TestHttpsServer route(String path, Handler handler) {
    routes.put(path, handler);
    return this;
  }

  /** Routes a path to a 200 response with the body. */
  public TestHttpsServer ok(String path, byte[] body) {
    return route(path, (r, out) -> out.write(response(200, Map.of(), body)));
  }

  /** The recorded requests. */
  public List<Request> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  /** The number of requests for a path. */
  public long count(String path) {
    return requests().stream().filter(r -> path(r.target()).equals(path)).count();
  }

  /** The number of accepted TCP connections (also those whose handshake failed). */
  public int connections() {
    return connections.get();
  }

  /** The largest number of requests handled at the same time. */
  public int maxActive() {
    return maxActive.get();
  }

  // ------------------------------------------------------------------------------ responses

  /** A complete response with {@code Content-Length}. */
  public static byte[] response(int status, Map<String, String> headers, byte[] body) {
    Map<String, String> all = new LinkedHashMap<>(headers);
    all.putIfAbsent("Content-Length", Integer.toString(body.length));
    return concat(head(status, all), body);
  }

  /** A response head (status line, headers, empty line). */
  public static byte[] head(int status, Map<String, String> headers) {
    StringBuilder text = new StringBuilder("HTTP/1.1 " + status + " X\r\n");
    headers.forEach((k, v) -> text.append(k).append(": ").append(v).append("\r\n"));
    text.append("Connection: close\r\n\r\n");
    return text.toString().getBytes(StandardCharsets.ISO_8859_1);
  }

  /** A chunked body: the parts as chunks, then the last chunk. */
  public static byte[] chunked(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.writeBytes(
          (Integer.toHexString(part.length) + ";ext=1\r\n").getBytes(StandardCharsets.US_ASCII));
      out.writeBytes(part);
      out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
    }
    out.writeBytes("0\r\nTrailer: x\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
    return out.toByteArray();
  }

  /** Gzip of the bytes. */
  public static byte[] gzip(byte[] bytes) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      gz.write(bytes);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return out.toByteArray();
  }

  /** Concatenates byte arrays. */
  public static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      out.writeBytes(part);
    }
    return out.toByteArray();
  }

  // ------------------------------------------------------------------------------ server

  private void acceptLoop() {
    while (!server.isClosed()) {
      try {
        Socket socket = server.accept();
        connections.incrementAndGet();
        Thread.ofVirtual().start(() -> serve(socket));
      } catch (IOException e) {
        return;
      }
    }
  }

  private void serve(Socket socket) {
    try (socket) {
      socket.setSoTimeout(30_000);
      InputStream in = new BufferedInputStream(socket.getInputStream());
      String requestLine = line(in);
      String[] parts = requestLine.split(" ", -1);
      Map<String, String> headers = new LinkedHashMap<>();
      for (String line = line(in); !line.isEmpty(); line = line(in)) {
        int colon = line.indexOf(':');
        headers.put(
            line.substring(0, colon).strip().toLowerCase(Locale.ROOT),
            line.substring(colon + 1).strip());
      }
      Request request = new Request(parts[0], parts[1], headers);
      requests.add(request);
      int now = active.incrementAndGet();
      maxActive.accumulateAndGet(now, Math::max);
      try {
        Handler handler = routes.get(path(parts[1]));
        OutputStream out = socket.getOutputStream();
        if (handler == null) {
          out.write(response(404, Map.of(), "not found".getBytes(StandardCharsets.UTF_8)));
        } else {
          handler.handle(request, out);
        }
        out.flush();
      } finally {
        active.decrementAndGet();
      }
    } catch (Exception e) {
      // handshake failures and closed connections are part of the tests
    }
  }

  private static String path(String target) {
    int query = target.indexOf('?');
    return query < 0 ? target : target.substring(0, query);
  }

  private static String line(InputStream in) throws IOException {
    StringBuilder line = new StringBuilder();
    for (int c = in.read(); c >= 0 && c != '\n'; c = in.read()) {
      if (c != '\r') {
        line.append((char) c);
      }
    }
    return line.toString();
  }

  @Override
  public void close() throws IOException {
    server.close();
    acceptor.interrupt();
  }
}
