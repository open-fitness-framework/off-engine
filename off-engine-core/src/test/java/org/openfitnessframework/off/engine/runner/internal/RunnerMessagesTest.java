package org.openfitnessframework.off.engine.runner.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.runner.LaunchOutcome;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.spi.EvidenceFile;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/**
 * The four messages of runner protocol v2 (PROJ-14 AC-4, AC-6, AC-7; PROJ-15 AC-14) and the
 * response writer.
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
}
