package org.openfitnessframework.off.engine.runner.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/**
 * The six messages of runner protocol v3 (PROJ-14 AC-4, AC-6, AC-7; PROJ-15 AC-14; PROJ-19 AC-10,
 * AC-11, AC-15) and the response writer.
 */
class RunnerMessagesTest {

  private static final String JOB = "0b0e6a51-4b8a-4d37-9a54-6c1b2f0f9c11";
  private static final String P = RunnerProtocol.ID;

  private static JsonObject json(String text) {
    return (JsonObject) OffJson.parse(text.getBytes(StandardCharsets.UTF_8)).value();
  }

  @Test
  void helloAndPingRoundTrip() throws Exception {
    RunnerHello hello = new RunnerHello(P, "sha-256:ab", "none");
    JsonObject message = RunnerMessages.hello(hello);
    assertThat(RunnerMessages.type(message)).isEqualTo("hello");
    assertThat(RunnerMessages.readHello(message)).isEqualTo(hello);
    RunnerMessages.readPing(RunnerMessages.ping());
    assertThat(RunnerMessages.type(RunnerMessages.ping())).isEqualTo("ping");
  }

  @Test
  void aHelloOfAnotherVersionIsReadSoItCanBeCompared() throws Exception {
    JsonObject other =
        json(
            "{\"protocol\":\"https://open-fitness-framework.org/ofe/runner-protocol/v2\","
                + "\"type\":\"hello\",\"registryDigest\":\"x\",\"checkConfigurationDigest\":\"none\"}");
    assertThat(RunnerMessages.readHello(other).protocol()).endsWith("/v2");
    assertThatThrownBy(
            () -> RunnerMessages.type(json("{\"protocol\":\"urn:other\",\"type\":\"ping\"}")))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void runRoundTripsAndCarriesNoArtifactContents() throws Exception {
    RunnerMessages.Run run =
        new RunnerMessages.Run(
            JOB,
            "req-1.a_B",
            Instant.parse("2026-12-06T12:00:00Z"),
            JOB + "/in",
            List.of("a.csv", "docs/b.txt"),
            List.of(
                new RunnerMessages.RunStatement(
                    "r1",
                    TestDefinitions.test("https://example.org/def/t1").ref(),
                    TestDefinitions.json("{\"layer\":\"roads\"}"),
                    TestDefinitions.json("{\"threshold\":3}"),
                    JOB + "/out/r1")));
    JsonObject message = RunnerMessages.run(run);
    assertThat(message.members().keySet())
        .containsExactly(
            "protocol", "type", "jobId", "requestId", "deadline", "snapshot", "statements");
    assertThat(RunnerMessages.readRun(message)).isEqualTo(run);
  }

  @Test
  void malformedRunsAreProtocolErrors() {
    String base =
        "{\"protocol\":\""
            + P
            + "\",\"type\":\"run\",\"jobId\":\"%s\",\"requestId\":\"%s\",\"deadline\":\"%s\","
            + "\"snapshot\":{\"root\":\"x\",\"files\":[]},\"statements\":%s%s}";
    String ok = "r-1";
    for (String bad :
        List.of(
            base.formatted("not-a-uuid", ok, "2026-12-06T12:00:00Z", "[]", ""),
            base.formatted(JOB, ok, "tomorrow", "[]", ""),
            base.formatted(JOB, ok, "2026-12-06T12:00:00Z", "[1]", ""),
            base.formatted(JOB, ok, "2026-12-06T12:00:00Z", "[]", ",\"extra\":1"),
            base.formatted(JOB, "bad id", "2026-12-06T12:00:00Z", "[]", ""),
            base.formatted(JOB, "x".repeat(129), "2026-12-06T12:00:00Z", "[]", ""),
            base.formatted(
                JOB,
                ok,
                "2026-12-06T12:00:00Z",
                "[{\"id\":\"a\",\"definition\":{},\"parameters\":{},\"outputDir\":\"o\"}]",
                ""))) {
      assertThatThrownBy(() -> RunnerMessages.readRun(json(bad)))
          .as(bad)
          .isInstanceOf(ProtocolException.class);
    }
    assertThatThrownBy(() -> RunnerMessages.readRun(RunnerMessages.ping()))
        .isInstanceOf(ProtocolException.class);
    assertThatThrownBy(
            () -> RunnerMessages.type(json("{\"protocol\":\"" + P + "\",\"type\":\"x\"}")))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void resultEntriesThatAreNotWellFormedBecomeNoResult() throws Exception {
    JsonObject message =
        json(
            "{\"protocol\":\""
                + P
                + "\",\"type\":\"result\",\"jobId\":\""
                + JOB
                + "\",\"statements\":["
                + "{\"id\":\"a\",\"response\":{\"x\":1}},"
                + "{\"id\":\"b\",\"status\":\"timedOut\"},"
                + "{\"id\":\"c\",\"status\":\"exploded\"},"
                + "{\"id\":\"d\"},"
                + "{\"id\":\"e\",\"status\":\"crashed\",\"response\":{}}]}");
    RunnerMessages.Result result = RunnerMessages.readResult(message);
    assertThat(result.statements())
        .extracting(RunnerMessages.ResultEntry::status)
        .containsExactly(null, "timedOut", "noResult", "noResult", "noResult");
    assertThat(RunnerMessages.readResult(RunnerMessages.result(result))).isEqualTo(result);
    assertThatThrownBy(() ->
            RunnerMessages.readResult(
                json(
                    "{\"protocol\":\""
                        + P
                        + "\",\"type\":\"result\",\"jobId\":\""
                        + JOB
                        + "\",\"statements\":[\"a\"]}")))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void runTimesAreReadWhenPlausibleAndIgnoredOtherwise() throws Exception {
    JsonObject message =
        json(
            "{\"protocol\":\""
                + P
                + "\",\"type\":\"result\",\"jobId\":\""
                + JOB
                + "\",\"statements\":["
                + "{\"id\":\"a\",\"response\":{\"x\":1},\"runTimeMs\":12},"
                + "{\"id\":\"b\",\"status\":\"timedOut\",\"runTimeMs\":0},"
                + "{\"id\":\"c\",\"status\":\"crashed\",\"runTimeMs\":-1},"
                + "{\"id\":\"d\",\"status\":\"noResult\",\"runTimeMs\":1.5},"
                + "{\"id\":\"e\",\"status\":\"noResult\",\"runTimeMs\":\"7\"},"
                + "{\"id\":\"f\",\"status\":\"noResult\",\"runTimeMs\":1e300},"
                + "{\"id\":\"g\",\"status\":\"crashed\"},"
                + "{\"id\":\"h\",\"status\":\"crashed\",\"runTimeMs\":3,\"x\":1}]}");
    RunnerMessages.Result result = RunnerMessages.readResult(message);
    assertThat(result.statements())
        .extracting(RunnerMessages.ResultEntry::runTimeMs)
        .containsExactly(12L, 0L, null, null, null, null, null, 3L);
    assertThat(result.statements())
        .extracting(RunnerMessages.ResultEntry::status)
        .containsExactly(
            null, "timedOut", "crashed", "noResult", "noResult", "noResult", "crashed", "noResult");
    JsonObject written = RunnerMessages.result(result);
    assertThat(RunnerMessages.readResult(written)).isEqualTo(result);
  }

  private static final String HEX = "a".repeat(64);

  private static JsonObject result(String statements, String extra) {
    return json(
        "{\"protocol\":\""
            + P
            + "\",\"type\":\"result\",\"jobId\":\""
            + JOB
            + "\",\"statements\":["
            + statements
            + "]"
            + extra
            + "}");
  }

  @Test
  void evidenceSealsComeOnlyWithAResponse() throws Exception {
    // PROJ-20 AC-20
    RunnerMessages.Result result =
        RunnerMessages.readResult(
            result(
                "{\"id\":\"a\",\"response\":{},\"evidenceSha256\":{\"x.txt\":\""
                    + HEX
                    + "\"}},"
                    + "{\"id\":\"b\",\"response\":{}},"
                    + "{\"id\":\"c\",\"status\":\"crashed\",\"evidenceSha256\":{}},"
                    + "{\"id\":\"d\",\"response\":{},\"evidenceSha256\":{\"x\":\"ABC\"}},"
                    + "{\"id\":\"e\",\"response\":{},\"evidenceSha256\":{\"x\":1}},"
                    + "{\"id\":\"f\",\"response\":{},\"evidenceSha256\":[]},"
                    + "{\"id\":\"g\",\"response\":{},\"runTimeMs\":4,\"evidenceSha256\":{}}",
                ""));
    assertThat(result.statements())
        .extracting(RunnerMessages.ResultEntry::evidenceSha256)
        .containsExactly(
            java.util.Map.of("x.txt", HEX),
            java.util.Map.of(),
            null,
            null,
            null,
            null,
            java.util.Map.of());
    assertThat(result.statements())
        .extracting(RunnerMessages.ResultEntry::status)
        .containsExactly(null, null, "noResult", "noResult", "noResult", "noResult", null);
    assertThat(RunnerMessages.readResult(RunnerMessages.result(result))).isEqualTo(result);
  }

  @Test
  void workerStartsAreOptionalAndReadLeniently() throws Exception {
    // PROJ-20 AC-16
    RunnerMessages.Result result =
        RunnerMessages.readResult(
            result(
                "",
                ",\"workerStarts\":[{\"source\":\"built-in\",\"durationMs\":700},"
                    + "{\"source\":\"plug-in a.jar\",\"durationMs\":-1},"
                    + "{\"source\":\"\",\"durationMs\":1},"
                    + "{\"source\":\""
                    + "x".repeat(301)
                    + "\",\"durationMs\":1},"
                    + "{\"source\":7,\"durationMs\":1},"
                    + "{\"source\":\"a\",\"durationMs\":1,\"x\":1},"
                    + "\"x\"]"));
    assertThat(result.workerStarts())
        .containsExactly(new RunnerMessages.WorkerStart("built-in", 700));
    assertThat(RunnerMessages.readResult(RunnerMessages.result(result))).isEqualTo(result);
    assertThat(RunnerMessages.readResult(result("", ",\"workerStarts\":{}")).workerStarts())
        .isEmpty();
    assertThat(RunnerMessages.result(new RunnerMessages.Result(JOB, List.of())).members())
        .doesNotContainKey("workerStarts");
    assertThatThrownBy(() -> RunnerMessages.readResult(result("", ",\"other\":1")))
        .isInstanceOf(ProtocolException.class);
    assertThatThrownBy(() -> RunnerMessages.readResult(RunnerMessages.ping()))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void theResponseWriterProducesWhatTheStrictReaderAccepts() {
    List<CheckResult> results =
        List.of(
            new CheckResult.Test(
                Outcome.CANT_TELL, ResultReason.INCONCLUSIVE, null, List.of(), List.of()),
            new CheckResult.Measurement(
                ExecutionStatus.COMPLETED,
                new TypedValue(ValueType.INTEGER, "7", TestDefinitions.UNIT),
                TestDefinitions.json("{\"count\":7}"),
                List.of(new EvidenceFile("e/log.txt", "text/plain", EvidenceRole.LOG, "log")),
                List.of("only roads")),
            new CheckResult.Measurement(
                ExecutionStatus.COMPLETED,
                new TypedValue(ValueType.BOOLEAN, "true", null),
                null,
                List.of(),
                List.of()),
            new CheckResult.Measurement(
                ExecutionStatus.NOT_EXECUTED, null, null, List.of(), List.of()));
    for (CheckResult result : results) {
      JsonValue written = Responses.write(result);
      byte[] bytes = org.openfitnessframework.off.core.canon.Jcs.write(written).value();
      LaunchOutcome read = Responses.read(bytes);
      assertThat(read).as("%s", written).isEqualTo(new LaunchOutcome.Completed(result));
    }
  }

  @Test
  void theProtocolIsV5() {
    assertThat(P).isEqualTo("https://open-fitness-framework.org/ofe/runner-protocol/v5");
  }

  // ------------------------------------------------------------------- v5 runner hello (PROJ-27)

  private static final ExecutionSettings RUNNER =
      new ExecutionSettings(2, java.time.Duration.ofSeconds(90));

  private static String runnerHello(String protocol, String extra) {
    return "{\"protocol\":\""
        + protocol
        + "\",\"type\":\"hello\",\"registryDigest\":\"sha-256:ab\","
        + "\"checkConfigurationDigest\":\"none\""
        + extra
        + "}";
  }

  @Test
  void theRunnersHelloCarriesItsParallelismAndTimeout() throws Exception {
    RunnerHello hello = new RunnerHello(P, "sha-256:ab", "none").withSettings(RUNNER);
    JsonObject message = RunnerMessages.hello(hello);
    assertThat(message.members().keySet())
        .containsExactlyInAnyOrder(
            "protocol",
            "type",
            "registryDigest",
            "checkConfigurationDigest",
            "checkParallelism",
            "checkTimeout");
    assertThat(message.members().get("checkTimeout")).isEqualTo(new JsonString("PT1M30S"));
    RunnerHello read = RunnerMessages.readRunnerHello(message);
    assertThat(read).isEqualTo(hello);
    assertThat(read.settings()).isEqualTo(RUNNER);
  }

  @Test
  void theOfesHelloKeepsTheMembersOfV4() throws Exception {
    RunnerHello hello = new RunnerHello(P, "sha-256:ab", "none");
    JsonObject message = RunnerMessages.hello(hello);
    assertThat(message.members().keySet())
        .containsExactlyInAnyOrder(
            "protocol", "type", "registryDigest", "checkConfigurationDigest");
    // the runner reads an OFE hello strictly: execution settings in it are unknown members
    assertThatThrownBy(
            () -> RunnerMessages.readHello(RunnerMessages.hello(hello.withSettings(RUNNER))))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void aDifferenceInTheSettingsIsNeverAMismatch() {
    RunnerHello ofe = new RunnerHello(P, "sha-256:ab", "none");
    assertThat(ofe.withSettings(RUNNER).matches(ofe)).isTrue();
    assertThat(
            ofe.matches(ofe.withSettings(new ExecutionSettings(64, java.time.Duration.ofDays(1)))))
        .isTrue();
    assertThat(ofe.matches(new RunnerHello(P, "sha-256:cd", "none"))).isFalse();
    assertThat(ofe.matches(new RunnerHello(P, "sha-256:ab", "sha-256:ef"))).isFalse();
    assertThat(ofe.matches(new RunnerHello(P + "x", "sha-256:ab", "none"))).isFalse();
  }

  @Test
  void aV4RunnerHelloWithoutTheSettingsIsReadAsAnotherVersion() throws Exception {
    String v4 = "https://open-fitness-framework.org/ofe/runner-protocol/v4";
    RunnerHello read = RunnerMessages.readRunnerHello(json(runnerHello(v4, "")));
    assertThat(read.protocol()).isEqualTo(v4);
    assertThat(read.settings()).isNull();
    assertThat(read.matches(new RunnerHello(P, "sha-256:ab", "none"))).isFalse();
  }

  @Test
  void aV5RunnerHelloWithAMissingOrBadValueNamesTheMember() {
    String timeout = ",\"checkTimeout\":\"PT10M\"";
    String parallelism = ",\"checkParallelism\":4";
    java.util.Map<String, String> bad = new java.util.LinkedHashMap<>();
    bad.put(timeout, "checkParallelism");
    bad.put(parallelism, "checkTimeout");
    bad.put(",\"checkParallelism\":0" + timeout, "checkParallelism");
    bad.put(",\"checkParallelism\":-2" + timeout, "checkParallelism");
    bad.put(",\"checkParallelism\":1.5" + timeout, "checkParallelism");
    bad.put(",\"checkParallelism\":1025" + timeout, "checkParallelism");
    bad.put(",\"checkParallelism\":\"4\"" + timeout, "checkParallelism");
    bad.put(",\"checkParallelism\":99999999999999999999" + timeout, "checkParallelism");
    bad.put(parallelism + ",\"checkTimeout\":\"PT0S\"", "checkTimeout");
    bad.put(parallelism + ",\"checkTimeout\":\"-PT5S\"", "checkTimeout");
    bad.put(parallelism + ",\"checkTimeout\":\"ten minutes\"", "checkTimeout");
    bad.put(parallelism + ",\"checkTimeout\":600", "checkTimeout");
    bad.forEach((members, name) ->
        assertThatThrownBy(() -> RunnerMessages.readRunnerHello(json(runnerHello(P, members))))
            .as(members)
            .isInstanceOf(ProtocolException.class)
            .hasMessageStartingWith(name));
    assertThatThrownBy(() ->
            RunnerMessages.readRunnerHello(
                json(runnerHello(P, parallelism + timeout + ",\"extra\":1"))))
        .isInstanceOf(ProtocolException.class)
        .hasMessage("unknown member");
    assertThatThrownBy(() ->
            RunnerMessages.readRunnerHello(json("{\"protocol\":\"" + P + "\",\"type\":\"ping\"}")))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void aV5RunnerHelloWithGoodValuesIsRead() throws Exception {
    RunnerHello read =
        RunnerMessages.readRunnerHello(
            json(runnerHello(P, ",\"checkParallelism\":1024,\"checkTimeout\":\"PT0.5S\"")));
    assertThat(read.settings())
        .isEqualTo(new ExecutionSettings(1024, java.time.Duration.ofMillis(500)));
  }

  private static String validated(String records) {
    return "{\"protocol\":\""
        + P
        + "\",\"type\":\"validated\",\"jobId\":\""
        + JOB
        + "\",\"records\":"
        + records
        + "}";
  }

  @Test
  void validatedRoundTripsAndIsReadStrictly() throws Exception {
    RunnerMessages.Validated answer =
        new RunnerMessages.Validated(
            JOB,
            List.of(
                new RunnerMessages.Verdict("a", List.of()),
                new RunnerMessages.Verdict("b", List.of("DEFINITION_PLUGIN_FAILED")),
                new RunnerMessages.Verdict("c", List.of("INVALID_VALUE", "OUT_OF_RANGE"))));
    JsonObject message = RunnerMessages.validated(answer);
    assertThat(RunnerMessages.type(message)).isEqualTo("validated");
    assertThat(RunnerMessages.readValidated(message)).isEqualTo(answer);
    assertThat(RunnerMessages.readValidated(json(validated("[]"))).records()).isEmpty();
    for (String bad :
        List.of(
            "[{\"id\":\"a\",\"verdict\":\"accepted\",\"violations\":[]}]",
            "[{\"id\":\"a\",\"verdict\":\"rejected\",\"violations\":[]}]",
            "[{\"id\":\"a\",\"verdict\":\"rejected\"}]",
            "[{\"id\":\"a\",\"verdict\":\"rejected\",\"violations\":[\"NOT_A_CODE\"]}]",
            "[{\"id\":\"a\",\"verdict\":\"rejected\","
                + "\"violations\":[\"INVALID_VALUE\",\"INVALID_VALUE\"]}]",
            "[{\"id\":\"a\",\"verdict\":\"maybe\"}]",
            "[{\"id\":\"a\",\"verdict\":\"accepted\"},{\"id\":\"a\",\"verdict\":\"accepted\"}]",
            "[{\"verdict\":\"accepted\"}]",
            "[\"a\"]",
            "{}")) {
      assertThatThrownBy(() -> RunnerMessages.readValidated(json(validated(bad))))
          .as(bad)
          .isInstanceOf(ProtocolException.class);
    }
    assertThatThrownBy(
            () -> RunnerMessages.readValidated(json(validated("[]").replace("}", ",\"x\":1}"))))
        .isInstanceOf(ProtocolException.class);
  }

  @Test
  void malformedValidatesAreProtocolErrors() {
    String frame =
        "{\"protocol\":\""
            + P
            + "\",\"type\":\"validate\",\"jobId\":\""
            + JOB
            + "\",\"subject\":{},\"assessment\":{},\"evidence\":[],\"records\":[]}";
    assertThatThrownBy(() -> RunnerMessages.readValidate(json(frame)))
        .isInstanceOf(ProtocolException.class);
    assertThatThrownBy(() -> RunnerMessages.readValidate(json(frame.replace(JOB, "not-a-uuid"))))
        .isInstanceOf(ProtocolException.class);
    assertThatThrownBy(
            () -> RunnerMessages.readValidate(json(frame.replace("\"records\":[]", "\"x\":[]"))))
        .isInstanceOf(ProtocolException.class);
  }
}
