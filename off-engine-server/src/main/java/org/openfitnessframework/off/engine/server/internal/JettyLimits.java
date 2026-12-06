package org.openfitnessframework.off.engine.server.internal;

import io.javalin.config.JavalinConfig;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.jetty.io.Connection;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ErrorHandler;
import org.eclipse.jetty.util.Callback;

/**
 * The connection limits of the service (PROJ-13 AC-22, AC-23): request headers up to {@value
 * #MAX_HEADER_BYTES} bytes (Jetty answers {@code 431} above), {@value #IDLE_TIMEOUT_MILLIS} ms
 * without data closes the connection, at most {@value #MAX_CONNECTIONS} open connections (a further
 * connection is closed at once), no {@code Server} header and {@code X-Content-Type-Options:
 * nosniff} on every response Jetty writes.
 */
public final class JettyLimits {

  /** Largest request header block, in bytes. */
  public static final int MAX_HEADER_BYTES = 16 * 1024;

  /** Idle timeout of a connection (a client sending slower than this is closed). */
  public static final long IDLE_TIMEOUT_MILLIS = 30_000;

  /** Largest number of open connections. */
  public static final int MAX_CONNECTIONS = 200;

  private JettyLimits() {}

  /**
   * Configures the connector of a Javalin application.
   *
   * @param cfg the configuration
   * @param host the address to bind
   * @param port the port, {@code 0} for a free one
   * @param maxConnections the largest number of open connections
   */
  public static void apply(JavalinConfig cfg, String host, int port, int maxConnections) {
    apply(cfg, host, port, maxConnections, IDLE_TIMEOUT_MILLIS);
  }

  /** As {@link #apply(JavalinConfig, String, int, int)} with another idle timeout (tests). */
  static void apply(
      JavalinConfig cfg, String host, int port, int maxConnections, long idleTimeoutMillis) {
    cfg.jetty.modifyHttpConfiguration(http -> configure(http, idleTimeoutMillis));
    cfg.jetty.modifyServer(server -> server.setErrorHandler(new NosniffErrorHandler()));
    cfg.jetty.addConnector((server, http) -> {
      ServerConnector connector = new ServerConnector(server, new HttpConnectionFactory(http));
      connector.setHost(host);
      connector.setPort(port);
      connector.setIdleTimeout(idleTimeoutMillis);
      connector.addBean(new ConnectionCap(maxConnections));
      return connector;
    });
  }

  static void configure(HttpConfiguration http, long idleTimeoutMillis) {
    http.setSendServerVersion(false);
    http.setSendXPoweredBy(false);
    http.setRequestHeaderSize(MAX_HEADER_BYTES);
    http.setIdleTimeout(idleTimeoutMillis);
    http.addCustomizer((request, responseHeaders) -> {
      responseHeaders.put("X-Content-Type-Options", "nosniff");
      return request;
    });
  }

  /** Jetty's own error answers (e.g. {@code 431}) carry {@code nosniff} and no stack details. */
  static final class NosniffErrorHandler extends ErrorHandler {
    NosniffErrorHandler() {
      setShowStacks(false);
      setShowMessageInTitle(false);
    }

    @Override
    public boolean handle(Request request, Response response, Callback callback) throws Exception {
      response.getHeaders().put("X-Content-Type-Options", "nosniff");
      return super.handle(request, response, callback);
    }
  }

  /** Closes every connection beyond the limit as soon as it is opened. */
  static final class ConnectionCap implements Connection.Listener {

    private final int max;
    private final AtomicInteger open = new AtomicInteger();

    ConnectionCap(int max) {
      this.max = max;
    }

    @Override
    public void onOpened(Connection connection) {
      if (open.incrementAndGet() > max) {
        connection.getEndPoint().close();
      }
    }

    @Override
    public void onClosed(Connection connection) {
      open.decrementAndGet();
    }

    int open() {
      return open.get();
    }
  }
}
