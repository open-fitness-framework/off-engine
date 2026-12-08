package org.openfitnessframework.off.engine.runner.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/**
 * The worker's side of the internal worker protocol (PROJ-20), run in this process against a socket
 * the test serves as the runner: startup, the JAR check before anything untrusted runs, and what it
 * answers to messages it cannot serve.
 */
class WorkerMainTest {

  @TempDir Path temp;

  private ServerSocketChannel server;
  private Path socket;

  @BeforeEach
  void setUp() throws Exception {
    socket = temp.resolve("w.sock");
    server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    server.bind(UnixDomainSocketAddress.of(socket));
  }

  @AfterEach
  void tearDown() throws Exception {
    server.close();
  }

  private static CompletableFuture<Integer> run(String startup) {
    InputStream in = new ByteArrayInputStream(startup.getBytes(StandardCharsets.UTF_8));
    CompletableFuture<Integer> exit = new CompletableFuture<>();
    Thread.ofPlatform().daemon().start(() -> exit.complete(WorkerMain.run(in)));
    return exit;
  }

  private String startup(String extra) {
    return "{\"token\":\"t-1\",\"socket\":\""
        + socket
        + "\",\"mode\":\"job\",\"artifactDirectories\":[\""
        + temp.resolve("no-artifacts")
        + "\"]"
        + extra
        + "}\n";
  }

  private MessageChannel connect() throws Exception {
    MessageChannel channel = new MessageChannel(server.accept());
    JsonObject hello = channel.read();
    assertThat(hello.members().get("type")).isEqualTo(new JsonString("hello"));
    assertThat(hello.members().get("token")).isEqualTo(new JsonString("t-1"));
    return channel;
  }

  private static JsonObject message(String type, Map<String, JsonValue> members) {
    return WorkerMessages.message(type, members);
  }

  private static List<Problem> load(MessageChannel channel) throws Exception {
    channel.send(message(WorkerMessages.LOAD, Map.of()));
    JsonObject loaded = channel.read();
    assertThat(WorkerMessages.type(loaded)).isEqualTo(WorkerMessages.LOADED);
    return WorkerMessages.readProblems(loaded);
  }

  @Test
  void anUnreadableStartupEndsTheWorker() throws Exception {
    assertThat(run("not json\n").get(10, TimeUnit.SECONDS)).isEqualTo(2);
    assertThat(run("[1]\n").get(10, TimeUnit.SECONDS)).isEqualTo(2);
    assertThat(run("{}\n").get(10, TimeUnit.SECONDS)).isEqualTo(2);
    assertThat(run("x".repeat((1 << 20) + 10)).get(10, TimeUnit.SECONDS)).isEqualTo(2);
  }

  @Test
  void noRunnerSocketEndsTheWorker() throws Exception {
    server.close();
    Files.deleteIfExists(socket);
    assertThat(run(startup("")).get(10, TimeUnit.SECONDS)).isEqualTo(2);
  }

  private static String jar(Path path, String sha256) {
    return ",\"jar\":{\"fileName\":\"p.jar\",\"path\":\""
        + path
        + "\",\"sha256\":\""
        + sha256
        + "\"}";
  }

  @Test
  void aJarWhoseBytesDifferFromTheRegisteredOnesIsNeverLoaded() throws Exception {
    // AC-4
    Path file = Files.writeString(temp.resolve("p.jar"), "not the registered bytes");
    CompletableFuture<Integer> exit = run(startup(jar(file, "0".repeat(64))));
    try (MessageChannel channel = connect()) {
      List<Problem> problems = load(channel);
      assertThat(problems).extracting(Problem::code).containsExactly(OfeCode.PLUGIN_LOAD_FAILED);
      assertThat(problems.get(0).message()).contains("differ");
    }
    assertThat(exit.get(10, TimeUnit.SECONDS)).isZero();
  }

  @Test
  void aJarThatCannotBeReadIsNeverLoaded() throws Exception {
    CompletableFuture<Integer> exit = run(startup(jar(temp.resolve("missing.jar"), "0")));
    try (MessageChannel channel = connect()) {
      assertThat(load(channel).get(0).message()).contains("cannot be read");
    }
    assertThat(exit.get(10, TimeUnit.SECONDS)).isZero();
  }

  @Test
  void aWorkerWithoutChecksAnswersEveryStatementAndRecordAsFailed() throws Exception {
    CompletableFuture<Integer> exit = run(startup(",\"builtIn\":[\"org.example.Missing\"]"));
    try (MessageChannel channel = connect()) {
      assertThat(load(channel))
          .extracting(Problem::code)
          .containsExactly(OfeCode.PLUGIN_LOAD_FAILED);

      Map<String, JsonValue> statement = new LinkedHashMap<>();
      statement.put("definition", TestDefinitions.test("https://example.org/w/x").ref().toJson());
      statement.put("parameters", new JsonObject(Map.of()));
      Map<String, JsonValue> execute = new LinkedHashMap<>();
      execute.put("id", new JsonString("1"));
      execute.put("statement", new JsonObject(statement));
      execute.put("outputDir", new JsonString(temp.toString()));
      execute.put("deadline", new JsonString(Instant.now().plusSeconds(60).toString()));
      channel.send(message(WorkerMessages.EXECUTE, execute));
      JsonObject result = channel.read();
      assertThat(result.members())
          .containsEntry("status", new JsonString("crashed"))
          .containsEntry("cause", new JsonString("no check for the definition"));

      // a cancel of a statement that is not running is ignored
      channel.send(message(WorkerMessages.CANCEL, Map.of("id", new JsonString("9"))));
      // a message the worker does not know ends it
      channel.send(message("other", Map.of()));
      assertThat(exit.get(10, TimeUnit.SECONDS)).isEqualTo(2);
    }
  }

  @Test
  void anExecuteWithoutADefinitionOrDeadlineEndsTheWorker() throws Exception {
    for (String bad : List.of("{\"parameters\":{}}", "{\"definition\":1,\"parameters\":{}}")) {
      CompletableFuture<Integer> exit = run(startup(",\"builtIn\":[]"));
      try (MessageChannel channel = connect()) {
        assertThat(load(channel)).isEmpty();
        Map<String, JsonValue> execute = new LinkedHashMap<>();
        execute.put("id", new JsonString("1"));
        execute.put("statement", TestDefinitions.json(bad));
        channel.send(message(WorkerMessages.EXECUTE, execute));
        assertThat(exit.get(10, TimeUnit.SECONDS)).isEqualTo(2);
      }
    }
    CompletableFuture<Integer> exit = run(startup(",\"builtIn\":[]"));
    try (MessageChannel channel = connect()) {
      load(channel);
      Map<String, JsonValue> statement = new LinkedHashMap<>();
      statement.put("definition", TestDefinitions.test("https://example.org/w/x").ref().toJson());
      statement.put("parameters", new JsonObject(Map.of()));
      statement.put("configuration", new JsonObject(Map.of()));
      Map<String, JsonValue> execute = new LinkedHashMap<>();
      execute.put("id", new JsonString("1"));
      execute.put("statement", new JsonObject(statement));
      execute.put("outputDir", new JsonString(temp.toString()));
      execute.put("deadline", new JsonString("tomorrow"));
      channel.send(message(WorkerMessages.EXECUTE, execute));
      assertThat(exit.get(10, TimeUnit.SECONDS)).isEqualTo(2);
    }
  }

  @Test
  void aValidateOfARecordTheWorkerCannotJudgeIsAPluginFailure() throws Exception {
    CompletableFuture<Integer> exit = run(startup(",\"builtIn\":[\"org.example.Missing\"]"));
    try (MessageChannel channel = connect()) {
      load(channel);
      Map<String, JsonValue> validate = new LinkedHashMap<>();
      validate.put("id", new JsonString("v"));
      validate.put("body", new JsonObject(Map.of("records", new JsonArray(List.of()))));
      channel.send(message(WorkerMessages.VALIDATE, validate));
      // the body is not a valid validate: the worker ends
      assertThat(exit.get(10, TimeUnit.SECONDS)).isEqualTo(2);
    }
  }
}
