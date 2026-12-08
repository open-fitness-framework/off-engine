package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.runner.internal.Commands;
import org.slf4j.LoggerFactory;

/** PROJ-20 AC-6, AC-7, AC-21: the runner's host check and the wipe between jobs. */
class RunnerHostTest {

  @TempDir Path temp;

  private final ListAppender<ILoggingEvent> log = new ListAppender<>();

  @BeforeEach
  void setUp() {
    log.start();
    ((Logger) LoggerFactory.getLogger("ofe")).addAppender(log);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger("ofe")).detachAppender(log);
  }

  private List<String> lines() {
    return log.list.stream()
        .map(e -> e.getFormattedMessage() + " " + e.getKeyValuePairs())
        .toList();
  }

  private boolean scope(String value) throws Exception {
    Path file = Files.writeString(temp.resolve("ptrace_scope"), value, StandardCharsets.US_ASCII);
    return RunnerHost.checkIsolation(file);
  }

  @Test
  void yamaOneOrHigherIsIsolatedWithoutALogLine() throws Exception {
    assertThat(scope("1\n")).isTrue();
    assertThat(scope("3")).isTrue();
    assertThat(lines()).isEmpty();
  }

  @Test
  void yamaZeroGarbageOrMissingLogsExactlyOneWarnLineEach() throws Exception {
    assertThat(scope("0\n")).isFalse();
    assertThat(lines())
        .singleElement()
        .satisfies(l ->
            assertThat(l)
                .startsWith("runner.isolation_degraded")
                .contains("kernel.yama.ptrace_scope")
                .contains("value=\"0\""));
    assertThat(scope("x")).isFalse();
    assertThat(RunnerHost.checkIsolation(temp.resolve("missing"))).isFalse();
    assertThat(lines()).hasSize(3).last().asString().contains("missing (no Yama)");
  }

  @Test
  void theHostOfThisProcessIsChecked() {
    boolean isolated = RunnerHost.checkIsolation();
    assertThat(lines()).hasSize(isolated ? 0 : 1);
  }

  @Test
  void theWipeKeepsOnlyTheNamedEntriesAndEmptiesTheSharedLocations() throws Exception {
    Path state = Files.createDirectories(temp.resolve("run"));
    Files.writeString(state.resolve("ofe-runner.sock"), "s");
    Files.writeString(state.resolve("left.txt"), "x");
    Files.createDirectories(state.resolve("dir/deeper"));
    Files.writeString(state.resolve("dir/deeper/f"), "x");
    Path shm = Files.createDirectories(temp.resolve("shm"));
    Files.writeString(shm.resolve("segment"), "x");
    Path missing = temp.resolve("mqueue");

    RunnerHost.wipe(
        state, Set.of("ofe-runner.sock"), List.of(shm, missing), Commands.onPath("true"));

    try (var entries = Files.list(state)) {
      assertThat(entries.map(p -> p.getFileName().toString())).containsExactly("ofe-runner.sock");
    }
    assertThat(shm).isEmptyDirectory();
  }

  @Test
  void aStateDirectoryThatCannotBeListedIsLogged() {
    RunnerHost.wipe(temp.resolve("none"), Set.of(), List.of(), Optional.empty());
    assertThat(lines()).anySatisfy(l -> assertThat(l).startsWith("jobdir.cleanup_failed"));
  }

  @Test
  void thePublicWipeDoesNotTouchSharedLocationsOutsideAContainer() throws Exception {
    Path state = Files.createDirectories(temp.resolve("run"));
    Files.writeString(state.resolve("left.txt"), "x");
    RunnerHost.wipe(state, Set.of());
    assertThat(state).isEmptyDirectory();
  }
}
