package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.runner.internal.RunnerMessages;

/** {@link RemoteChecks#probe(Duration)}, the runner component of the health check (PROJ-3 AC-7). */
class RunnerHealthProbeTest {

  private static final RunnerHello HELLO =
      new RunnerHello(
          RunnerProtocol.ID, "sha-256:" + "1".repeat(64), RunnerProtocol.NO_CHECK_CONFIGURATION);
  private static final RunnerHello OTHER =
      new RunnerHello(
          RunnerProtocol.ID, "sha-256:" + "0".repeat(64), RunnerProtocol.NO_CHECK_CONFIGURATION);
  private static final ExecutionSettings SETTINGS = new ExecutionSettings(1, Duration.ofSeconds(1));

  @TempDir Path volume;
  private @Nullable RemoteChecks remote;
  private @Nullable Fake fake;

  @AfterEach
  void tearDown() throws IOException {
    if (remote != null) {
      remote.close();
    }
    if (fake != null) {
      fake.close();
    }
  }

  private RemoteChecks remote() {
    RemoteChecks checks =
        RemoteChecks.start(volume, HELLO, Duration.ofSeconds(1), Clock.systemUTC());
    remote = checks;
    return checks;
  }

  @Test
  void withoutARunnerTheProbeSaysNotConnected() throws Exception {
    assertThat(remote().probe(Duration.ofMillis(200))).isEqualTo(RemoteChecks.Probe.NOT_CONNECTED);
  }

  @Test
  void aMatchingRunnerThatAnswersThePingIsReady() throws Exception {
    fake = new Fake(RunnerProtocol.socket(volume), HELLO);
    RemoteChecks checks = remote();
    RunnerFixture.await(checks::isReady, Duration.ofSeconds(10));

    long start = System.nanoTime();
    assertThat(checks.probe(Duration.ofSeconds(2))).isEqualTo(RemoteChecks.Probe.READY);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void aRunnerThatStopsAnsweringPingsIsReportedWithinTheTimeout() throws Exception {
    Fake runner = new Fake(RunnerProtocol.socket(volume), HELLO);
    fake = runner;
    RemoteChecks checks = remote();
    RunnerFixture.await(checks::isReady, Duration.ofSeconds(10));
    runner.answerPings.set(false);

    long start = System.nanoTime();
    assertThat(checks.probe(Duration.ofMillis(300))).isEqualTo(RemoteChecks.Probe.PING_UNANSWERED);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void aMismatchingHelloIsReportedAsSuch() throws Exception {
    fake = new Fake(RunnerProtocol.socket(volume), OTHER);
    RemoteChecks checks = remote();
    RunnerFixture.await(
        () -> {
          try {
            return checks.probe(Duration.ofMillis(50)) == RemoteChecks.Probe.HELLO_MISMATCH;
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
          }
        },
        Duration.ofSeconds(10));
    assertThat(checks.isReady()).isFalse();
  }

  /** A runner that answers {@code hello} with its hello and pings while {@link #answerPings}. */
  private static final class Fake implements AutoCloseable {

    final AtomicBoolean answerPings = new AtomicBoolean(true);
    private final ServerSocketChannel server;
    private final Thread thread;

    Fake(Path socket, RunnerHello hello) throws IOException {
      Files.createDirectories(socket.getParent());
      Files.deleteIfExists(socket);
      server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
      server.bind(UnixDomainSocketAddress.of(socket));
      thread =
          Thread.ofVirtual()
              .start(() -> {
                while (true) {
                  try {
                    SocketChannel connection = server.accept();
                    Thread.ofVirtual().start(() -> serve(new MessageChannel(connection), hello));
                  } catch (IOException e) {
                    return;
                  }
                }
              });
    }

    private void serve(MessageChannel channel, RunnerHello hello) {
      try (channel) {
        while (true) {
          JsonObject message = channel.read();
          switch (RunnerMessages.type(message)) {
            case RunnerProtocol.HELLO ->
                channel.send(RunnerMessages.hello(hello.withSettings(SETTINGS)));
            case RunnerProtocol.PING -> {
              if (answerPings.get()) {
                channel.send(RunnerMessages.ping());
              }
            }
            default -> throw new IOException("unexpected");
          }
        }
      } catch (IOException e) {
        // connection closed
      }
    }

    @Override
    public void close() throws IOException {
      server.close();
      try {
        thread.join(5000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
