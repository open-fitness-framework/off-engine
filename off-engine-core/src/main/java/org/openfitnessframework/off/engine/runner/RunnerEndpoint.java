package org.openfitnessframework.off.engine.runner;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * The runner's end of the Unix socket on the job volume.
 *
 * <p>Skeleton until PROJ-14: every connection may send one line. The line {@value
 * RunnerProtocol#PING} is answered with {@value RunnerProtocol#PONG}, every other line with {@value
 * RunnerProtocol#UNKNOWN_REQUEST}. The connection is closed after the answer.
 *
 * <p>Each connection is handled on its own virtual thread. {@link #close()} stops accepting
 * connections and removes the socket file.
 */
public final class RunnerEndpoint implements AutoCloseable {

  private final Path socket;
  private final ServerSocketChannel server;
  private final Thread acceptor;

  private RunnerEndpoint(Path socket, ServerSocketChannel server) {
    this.socket = socket;
    this.server = server;
    this.acceptor = Thread.ofVirtual().name("runner-acceptor").start(this::acceptLoop);
  }

  /**
   * Binds the socket and starts accepting connections.
   *
   * <p>A file left at {@code socket} by an earlier runner is replaced. The parent directory must
   * exist.
   *
   * @param socket path of the Unix socket, usually {@code <job directory>/runner.sock}
   * @return the running endpoint
   * @throws UncheckedIOException if the socket cannot be bound
   */
  public static RunnerEndpoint start(Path socket) {
    Objects.requireNonNull(socket, "socket");
    try {
      Files.deleteIfExists(socket);
      ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
      try {
        server.bind(UnixDomainSocketAddress.of(socket));
      } catch (IOException e) {
        server.close();
        throw e;
      }
      return new RunnerEndpoint(socket, server);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot bind the runner socket", e);
    }
  }

  /**
   * Returns the path of the socket this endpoint listens on.
   *
   * @return the socket path
   */
  public Path socket() {
    return socket;
  }

  /**
   * Blocks until the endpoint is closed.
   *
   * @throws InterruptedException if the calling thread is interrupted while waiting
   */
  public void awaitClose() throws InterruptedException {
    acceptor.join();
  }

  private void acceptLoop() {
    // Ends only through close(): accept() then throws ClosedChannelException (or its subclass
    // AsynchronousCloseException), whatever the timing.
    while (true) {
      try {
        SocketChannel connection = server.accept();
        Thread.ofVirtual().name("runner-connection").start(() -> answer(connection));
      } catch (ClosedChannelException e) {
        return;
      } catch (IOException e) {
        // A failed accept affects only that client; keep serving the others.
      }
    }
  }

  private static void answer(SocketChannel connection) {
    try (connection) {
      BufferedReader in =
          new BufferedReader(
              new InputStreamReader(Channels.newInputStream(connection), StandardCharsets.UTF_8),
              RunnerProtocol.MAX_LINE_LENGTH);
      String request = RunnerProtocol.readLine(in);
      String response =
          RunnerProtocol.PING.equals(request)
              ? RunnerProtocol.PONG
              : RunnerProtocol.UNKNOWN_REQUEST;
      Channels.newOutputStream(connection)
          .write((response + "\n").getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      // The client went away; nothing to answer.
    }
  }

  /** Stops accepting connections and removes the socket file. */
  @Override
  public void close() {
    try {
      server.close();
      acceptor.join();
      Files.deleteIfExists(socket);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot close the runner socket", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
