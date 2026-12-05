package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunnerEndpointTest {

  @TempDir Path jobs;

  @Test
  void answersPingWithPong() {
    Path socket = jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME);
    try (RunnerEndpoint endpoint = RunnerEndpoint.start(socket)) {
      assertThat(endpoint.socket()).isEqualTo(socket);
      assertThat(RunnerClient.ping(socket)).isTrue();
      assertThat(RunnerClient.ping(socket)).isTrue();
    }
  }

  @Test
  void answersUnknownRequests() throws IOException {
    Path socket = jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME);
    try (RunnerEndpoint endpoint = RunnerEndpoint.start(socket)) {
      assertThat(endpoint.socket()).exists();
      assertThat(send(socket, "hello\n")).isEqualTo(RunnerProtocol.UNKNOWN_REQUEST);
      assertThat(send(socket, "x".repeat(1000) + "\n")).isEqualTo(RunnerProtocol.UNKNOWN_REQUEST);
      assertThat(send(socket, "")).isEqualTo(RunnerProtocol.UNKNOWN_REQUEST);
    }
  }

  @Test
  void replacesStaleSocketFileAndRemovesItOnClose() throws IOException {
    Path socket = jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME);
    Files.writeString(socket, "left over");
    RunnerEndpoint endpoint = RunnerEndpoint.start(socket);
    assertThat(RunnerClient.ping(socket)).isTrue();
    endpoint.close();
    assertThat(socket).doesNotExist();
    assertThat(RunnerClient.ping(socket)).isFalse();
  }

  @Test
  void awaitCloseReturnsAfterClose() throws InterruptedException {
    RunnerEndpoint endpoint = RunnerEndpoint.start(jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME));
    Thread closer = Thread.ofVirtual().start(endpoint::close);
    endpoint.awaitClose();
    closer.join();
  }

  @Test
  void failsWhenTheDirectoryIsMissing() {
    Path socket = jobs.resolve("missing").resolve(RunnerProtocol.SOCKET_FILE_NAME);
    assertThatThrownBy(() -> RunnerEndpoint.start(socket))
        .isInstanceOf(UncheckedIOException.class)
        .hasMessage("cannot bind the runner socket");
  }

  @Test
  void pingIsFalseWithoutRunner() {
    assertThat(RunnerClient.ping(jobs.resolve(RunnerProtocol.SOCKET_FILE_NAME))).isFalse();
  }

  @Test
  void readLineStopsAtEndOfStream() throws IOException {
    assertThat(RunnerProtocol.readLine(new BufferedReader(new StringReader("ping"))))
        .isEqualTo("ping");
    assertThat(RunnerProtocol.readLine(new BufferedReader(new StringReader("")))).isEmpty();
  }

  private static String send(Path socket, String request) throws IOException {
    try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      channel.connect(UnixDomainSocketAddress.of(socket));
      Channels.newOutputStream(channel).write(request.getBytes(StandardCharsets.UTF_8));
      channel.shutdownOutput();
      BufferedReader in =
          new BufferedReader(
              new InputStreamReader(Channels.newInputStream(channel), StandardCharsets.UTF_8));
      String line = in.readLine();
      return line == null ? "" : line;
    }
  }
}
