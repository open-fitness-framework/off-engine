package org.openfitnessframework.off.engine.runner;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/** The OFE's end of the runner socket. Skeleton until PROJ-14: only {@link #ping(Path)}. */
public final class RunnerClient {

  private RunnerClient() {}

  /**
   * Asks the runner listening on {@code socket} whether it is alive.
   *
   * @param socket path of the runner's Unix socket
   * @return {@code true} if a runner answered with {@value RunnerProtocol#PONG}; {@code false} if
   *     nothing listens on the socket or the answer is different
   */
  public static boolean ping(Path socket) {
    Objects.requireNonNull(socket, "socket");
    try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      channel.connect(UnixDomainSocketAddress.of(socket));
      Channels.newOutputStream(channel)
          .write((RunnerProtocol.PING + "\n").getBytes(StandardCharsets.UTF_8));
      BufferedReader in =
          new BufferedReader(
              new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8),
              RunnerProtocol.MAX_LINE_LENGTH);
      return RunnerProtocol.PONG.equals(RunnerProtocol.readLine(in));
    } catch (IOException e) {
      return false;
    }
  }
}
