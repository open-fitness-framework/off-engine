package org.openfitnessframework.off.engine.checks.forbidden;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;

/** Code that a check must not contain (PROJ-9 AC-24); compiled only to be scanned, never run. */
final class Offenders {

  private Offenders() {}

  /** Opens a socket. */
  static final class UsesSocket {
    static void run() throws IOException {
      try (Socket socket = new Socket()) {
        socket.getInputStream().close();
      }
    }
  }

  /** Builds an HTTP client. */
  static final class UsesHttpClient {
    static Object run() {
      return HttpClient.newHttpClient();
    }
  }

  /** Opens a URL connection. */
  static final class UsesUrlConnection {
    static Object run() throws IOException {
      return URI.create("https://example.org/").toURL().openConnection();
    }
  }

  /** Starts a process with ProcessBuilder. */
  static final class UsesProcessBuilder {
    static Object run() throws IOException {
      return new ProcessBuilder("true").start();
    }
  }

  /** Starts a process with Runtime.exec. */
  static final class UsesRuntimeExec {
    @SuppressWarnings("deprecation")
    static Object run() throws IOException {
      return Runtime.getRuntime().exec("true");
    }
  }
}
