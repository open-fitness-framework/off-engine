package org.openfitnessframework.off.engine.server.internal;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

import io.javalin.Javalin;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jetty.server.HttpConfiguration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The connection limits of PROJ-13 AC-22 with small values: slow clients and the connection cap.
 */
class JettyLimitsTest {

  private @Nullable Javalin app;
  private final List<Socket> sockets = new ArrayList<>();

  private int start(int maxConnections, long idleMillis) {
    Javalin started =
        Javalin.create(cfg -> {
          cfg.startup.showJavalinBanner = false;
          JettyLimits.apply(cfg, "127.0.0.1", 0, maxConnections, idleMillis);
          cfg.routes.get("/ok", ctx -> ctx.result("ok"));
        });
    started.start();
    app = started;
    return started.port();
  }

  @AfterEach
  void tearDown() throws IOException {
    for (Socket socket : sockets) {
      socket.close();
    }
    if (app != null) {
      app.stop();
    }
  }

  private Socket open(int port) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
    socket.setSoTimeout(10_000);
    sockets.add(socket);
    return socket;
  }

  private static String get(Socket socket) throws IOException {
    socket
        .getOutputStream()
        .write(
            "GET /ok HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(US_ASCII));
    return new String(socket.getInputStream().readAllBytes(), US_ASCII);
  }

  /** Reads until the server closes the connection; true if it did. */
  private static boolean closedByServer(Socket socket) throws IOException {
    InputStream in = socket.getInputStream();
    try {
      while (in.read() >= 0) {
        // drain whatever Jetty answers before closing
      }
      return true;
    } catch (SocketException e) {
      return true; // reset by the server
    }
  }

  @Test
  void aSlowClientIsClosedWithoutAffectingOthers() throws IOException {
    int port = start(10, 500);
    Socket slow = open(port);
    slow.getOutputStream().write("GET /ok HTTP/1.1\r\nHost: loc".getBytes(US_ASCII));

    assertThat(get(open(port))).startsWith("HTTP/1.1 200").endsWith("ok");
    long started = System.nanoTime();
    assertThat(closedByServer(slow)).isTrue();
    assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(9_000);
  }

  @Test
  void connectionsBeyondTheCapAreClosedAndTheOthersKeepWorking() throws Exception {
    int port = start(2, 30_000);
    Socket first = open(port);
    Socket second = open(port);
    first.getOutputStream().write("GET /ok HTTP/1.1\r\n".getBytes(US_ASCII));
    second.getOutputStream().write("GET /ok HTTP/1.1\r\n".getBytes(US_ASCII));
    Thread.sleep(200);

    Socket third = open(port);
    assertThat(closedByServer(third)).isTrue();

    first
        .getOutputStream()
        .write("Host: localhost\r\nConnection: close\r\n\r\n".getBytes(US_ASCII));
    assertThat(new String(first.getInputStream().readAllBytes(), US_ASCII))
        .startsWith("HTTP/1.1 200");
  }

  @Test
  void theDefaultsAreTheSpecsLimits() {
    HttpConfiguration http = new HttpConfiguration();
    JettyLimits.configure(http, JettyLimits.IDLE_TIMEOUT_MILLIS);
    assertThat(http.getRequestHeaderSize()).isEqualTo(16 * 1024);
    assertThat(http.getIdleTimeout()).isEqualTo(30_000);
    assertThat(http.getSendServerVersion()).isFalse();
    assertThat(JettyLimits.MAX_CONNECTIONS).isEqualTo(200);
  }
}
