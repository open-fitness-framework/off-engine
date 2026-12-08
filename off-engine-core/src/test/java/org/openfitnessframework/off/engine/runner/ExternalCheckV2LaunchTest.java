package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks.Artifacts;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/**
 * Protocol v2 through the execution API and the real launcher, as {@code ofe assess} runs it
 * (PROJ-24 AC-5 to AC-9, AC-11 to AC-13, EC-1 to EC-7). Linux only, as the PROJ-11 launch tests.
 */
@EnabledOnOs(OS.LINUX)
@SuppressWarnings("NullAway") // records of known kinds
class ExternalCheckV2LaunchTest {

  private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final ExecutionSettings SETTINGS =
      new ExecutionSettings(2, Duration.ofSeconds(60));

  @TempDir static Path shared;
  private static Artifacts artifacts;
  private static ArtifactAccess access;

  @TempDir Path temp;
  private Path checks;
  private Path work;
  private Path data;

  @BeforeAll
  static void artifactDirectory() throws IOException {
    artifacts = ArtifactReaderChecks.artifacts(shared.resolve("artifacts"));
    access =
        ArtifactDirectories.open(List.of(artifacts.directory()), "test").value().artifactAccess();
  }

  @BeforeEach
  void setUp() throws IOException {
    checks = Files.createDirectories(temp.resolve("checks"));
    work = Files.createDirectories(temp.resolve("work"));
    data = Files.writeString(temp.resolve("data.csv"), "a,b\n1,2\n");
  }

  private List<StatementResult> run(ArtifactAccess artifactAccess, CheckStatement... statements) {
    List<ExternalCheck> external = ExternalChecks.load(checks, LaunchSettings.defaults()).value();
    CheckRegistry registry =
        CheckRegistry.load(List.of(new ArtifactReaderChecks.JavaReader()), null, external, Set.of())
            .value();
    Validation<List<StatementResult>> results =
        new CheckExecutor(registry, SETTINGS, CLOCK, artifactAccess)
            .execute(CheckSnapshot.file(data), List.of(statements), work);
    assertThat(results.isValid()).as("%s", results).isTrue();
    return results.value();
  }

  private static CheckStatement statement(String id, Definition d, JsonObject parameters) {
    return new CheckStatement(id, d.definition().kind(), d.ref(), parameters, null);
  }

  private static JsonObject details(StatementResult result) {
    assertThat(result.record().limitations()).as("%s", result.record()).isEmpty();
    assertThat(result.record().result().outcome()).isEqualTo(Outcome.PASSED);
    return result.record().details();
  }

  private static Map<String, Object> entry(ArtifactRef ref, boolean available) {
    Map<String, Object> map = new java.util.TreeMap<>();
    map.put("id", ref.id());
    map.put("digest", ref.digest().value());
    map.put("available", available);
    if (available) {
      map.put("sha256", ref.digest().value());
    }
    return map;
  }

  private void assertPrivateDirectoriesDeleted() throws IOException {
    try (Stream<Path> entries = Files.list(work)) {
      assertThat(entries.map(p -> p.getFileName().toString()))
          .noneMatch(n -> n.startsWith("external-"));
    }
  }

  // ------------------------------------------------------------------------------ AC-12, AC-13

  @Test
  void theTestCheckSeesExactlyWhatAJavaCheckSees() throws IOException {
    ArtifactReaderChecks.v2Check(checks);
    JsonObject parameters = artifacts.parameters();
    List<StatementResult> results =
        run(
            access,
            statement("v2", ArtifactReaderChecks.V2, parameters),
            statement("java", ArtifactReaderChecks.JAVA, parameters));
    JsonObject v2 = details(results.get(0));
    JsonObject java = details(results.get(1));

    assertThat(v2.get("protocol")).hasValue(new JsonString(CheckProtocol.V2_ID));
    assertThat(v2.get("hasArtifacts")).hasValue(JsonBoolean.TRUE);
    // AC-12: available with the expected digest; missing, mismatching and oversized not
    // available; both references under * listed; the schema (also under *) listed once (AC-7);
    // exactly at the limit available (EC-5)
    List<Map<String, Object>> expected =
        new ArrayList<>(
            List.of(
                entry(artifacts.codelistA(), true),
                entry(artifacts.codelistB(), true),
                entry(artifacts.exact(), true),
                entry(artifacts.large(), false),
                entry(artifacts.mismatch(), false),
                entry(artifacts.missing(), false),
                entry(artifacts.schema(), true)));
    assertThat(ArtifactReaderChecks.reported(v2)).isEqualTo(expected);
    // AC-13: the Java check through CheckContext.artifact sees the same
    assertThat(ArtifactReaderChecks.reported(java)).isEqualTo(expected);
    // AC-7: the request lists them sorted by id, then digest value
    List<String> order = new ArrayList<>();
    for (JsonValue item : ((JsonArray) v2.get("artifacts").orElseThrow()).elements()) {
      order.add(((JsonString) ((JsonObject) item).get("id").orElseThrow()).value());
    }
    assertThat(order).isSorted().hasSize(7);
    // AC-6, AC-8: absolute paths inside the private directory, read-only, deleted afterwards
    JsonArray copies = (JsonArray) v2.get("copies").orElseThrow();
    assertThat(copies.elements()).hasSize(4);
    for (JsonValue value : copies.elements()) {
      JsonObject copy = (JsonObject) value;
      assertThat(copy.get("absolute")).hasValue(JsonBoolean.TRUE);
      assertThat(copy.get("inside")).hasValue(JsonBoolean.TRUE);
      assertThat(copy.get("writable"))
          .as("modifying a copy is refused")
          .hasValue(JsonBoolean.FALSE);
    }
    assertPrivateDirectoriesDeleted();
    // the artifact directory is unchanged
    assertThat(
            Digests.sha256(
                    Files.readAllBytes(
                        artifacts
                            .directory()
                            .resolve("sha-256")
                            .resolve(artifacts.schema().digest().value())))
                .value())
        .isEqualTo(artifacts.schema().digest().value());
  }

  @Test
  void withoutArtifactDirectoriesEveryMatchedReferenceIsNotAvailable() throws IOException {
    // EC-4, and AC-13 again
    ArtifactReaderChecks.v2Check(checks);
    JsonObject parameters = artifacts.parameters();
    List<StatementResult> results =
        run(
            ArtifactAccess.none(),
            statement("v2", ArtifactReaderChecks.V2, parameters),
            statement("java", ArtifactReaderChecks.JAVA, parameters));
    List<Map<String, Object>> v2 = ArtifactReaderChecks.reported(details(results.get(0)));
    assertThat(v2).hasSize(7).allSatisfy(m -> assertThat(m.get("available")).isEqualTo(false));
    assertThat(ArtifactReaderChecks.reported(details(results.get(1)))).isEqualTo(v2);
  }

  @Test
  void pointersMatchingNothingGiveAnEmptyList() throws IOException {
    // EC-1, EC-2, AC-7
    ArtifactReaderChecks.v2Check(checks);
    JsonObject details =
        details(
            run(
                    access,
                    statement(
                        "v2",
                        ArtifactReaderChecks.V2,
                        TestDefinitions.json("{\"schema\":\"not a reference\",\"codelists\":{}}")))
                .get(0));
    assertThat(details.get("hasArtifacts")).hasValue(JsonBoolean.TRUE);
    assertThat(details.get("artifacts")).hasValue(new JsonArray(List.of()));
  }

  @Test
  void eachStatementGetsItsOwnCopyAndTheCopiesAreDeleted() throws IOException {
    // EC-6, AC-8
    echoCheck(CheckProtocol.V2_ID, ",\"artifactParameters\":[\"/s\"]");
    JsonObject parameters = TestDefinitions.json("{\"s\":" + json(artifacts.schema()) + "}");
    List<StatementResult> results =
        run(access, statement("a", ECHO, parameters), statement("b", ECHO, parameters));
    Path first = copyPath(request(results.get(0)));
    Path second = copyPath(request(results.get(1)));
    assertThat(first).isNotEqualTo(second);
    assertThat(first.getParent().getParent()).isNotEqualTo(second.getParent().getParent());
    for (Path copy : List.of(first, second)) {
      assertThat(copy).isAbsolute().doesNotExist();
      assertThat(copy.startsWith(artifacts.directory())).isFalse();
    }
    assertPrivateDirectoriesDeleted();
  }

  private static Path copyPath(JsonObject request) {
    JsonObject entry =
        (JsonObject) ((JsonArray) request.get("artifacts").orElseThrow()).elements().get(0);
    return Path.of(((JsonString) entry.get("path").orElseThrow()).value());
  }

  private static String json(ArtifactRef ref) {
    return "{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  // ------------------------------------------------------------------------------ request shape

  private static final Definition ECHO = TestDefinitions.open("https://example.org/def/v2-echo");

  private static final String ECHO_PROGRAM =
      """
      #!/usr/bin/env python3
      import json, os, sys
      req = json.loads(sys.stdin.buffer.read())
      proto = req['parameters'].get('answerWith', req['protocol'])
      out = {'request': json.dumps(req)}
      if req['parameters'].get('tamper'):
          for e in req.get('artifacts', []):
              if 'path' in e:
                  os.chmod(os.path.dirname(e['path']), 0o700)
                  os.chmod(e['path'], 0o600)
                  with open(e['path'], 'wb') as f:
                      f.write(b'changed')
                  os.rename(e['path'], e['path'] + '.moved')
                  out['tampered'] = True
      sys.stdout.write(json.dumps({'protocol': proto,
                                   'result': {'kind': 'test', 'outcome': 'earl:passed'},
                                   'details': out}))
      """;

  private void echoCheck(String protocol, String extra) throws IOException {
    ExternalTestChecks.directory(
        checks,
        "echo",
        "{\"id\":\"https://example.org/checks/v2-echo\",\"version\":\"1\",\"protocol\":\""
            + protocol
            + "\",\"definitions\":["
            + ExternalTestChecks.ref(ECHO)
            + "],\"command\":[\"./check.py\"]"
            + extra
            + "}",
        List.of(ECHO),
        ECHO_PROGRAM);
  }

  private JsonObject request(StatementResult result) {
    String text = ((JsonString) details(result).get("request").orElseThrow()).value();
    return TestDefinitions.json(text);
  }

  @Test
  void theRequestValidatesAgainstV2AndCarriesNoContents() throws IOException {
    // AC-2, AC-6, AC-10: paths and "available": false only, never contents
    echoCheck(CheckProtocol.V2_ID, ",\"artifactParameters\":[\"/s\",\"/m\"]");
    JsonObject parameters =
        TestDefinitions.json(
            "{\"s\":" + json(artifacts.schema()) + ",\"m\":" + json(artifacts.missing()) + "}");
    StatementResult result = run(access, statement("r", ECHO, parameters)).get(0);
    JsonObject request = request(result);
    String text = ((JsonString) details(result).get("request").orElseThrow()).value();
    assertThat(CheckProtocolV2Test.violations(text, "request")).isEmpty();
    assertThat(request.get("protocol")).hasValue(new JsonString(CheckProtocol.V2_ID));
    JsonArray list = (JsonArray) request.get("artifacts").orElseThrow();
    assertThat(list.elements()).hasSize(2);
    JsonObject missing = (JsonObject) list.elements().get(0);
    assertThat(missing.members().keySet()).containsExactly("artifact", "available");
    JsonObject schema = (JsonObject) list.elements().get(1);
    assertThat(schema.members().keySet()).containsExactlyInAnyOrder("artifact", "path");
    assertThat(text).doesNotContain("\\\"type\\\":\\\"object\\\"");
  }

  @Test
  void aV2CheckWithoutPointersGetsNoArtifactsMember() throws IOException {
    // AC-2: artifacts if and only if the declaration has artifactParameters
    echoCheck(CheckProtocol.V2_ID, "");
    JsonObject request =
        request(
            run(
                    access,
                    statement(
                        "r",
                        ECHO,
                        TestDefinitions.json("{\"s\":" + json(artifacts.schema()) + "}")))
                .get(0));
    assertThat(request.members()).doesNotContainKey("artifacts");
    assertThat(request.get("protocol")).hasValue(new JsonString(CheckProtocol.V2_ID));
  }

  @Test
  void aV1CheckIsUnchanged() throws IOException {
    // AC-3
    echoCheck(CheckProtocol.ID, "");
    StatementResult result =
        run(
                access,
                statement(
                    "r", ECHO, TestDefinitions.json("{\"s\":" + json(artifacts.schema()) + "}")))
            .get(0);
    String text = ((JsonString) details(result).get("request").orElseThrow()).value();
    assertThat(CheckProtocolTest.violations(text, "request")).isEmpty();
    assertThat(request(result).members()).doesNotContainKey("artifacts");
  }

  @Test
  void aV2ResponseWithAnotherIdIsCheckOutputInvalid() throws IOException {
    // AC-11
    echoCheck(CheckProtocol.V2_ID, ",\"artifactParameters\":[\"/s\"]");
    StatementResult result =
        run(
                access,
                statement(
                    "r",
                    ECHO,
                    TestDefinitions.json("{\"answerWith\":\"" + CheckProtocol.ID + "\"}")))
            .get(0);
    assertThat(result.record().limitations())
        .singleElement()
        .asString()
        .startsWith("CHECK_OUTPUT_INVALID:");
    assertThat(result.record().result().outcome()).isEqualTo(Outcome.CANT_TELL);
  }

  @Test
  void whatAProcessDoesToItsCopyStaysInItsPrivateDirectory() throws IOException {
    // EC-7, AC-8: even a check that unlocks, changes and renames its copy changes nothing outside
    echoCheck(CheckProtocol.V2_ID, ",\"artifactParameters\":[\"/s\"]");
    StatementResult result =
        run(
                access,
                statement(
                    "r",
                    ECHO,
                    TestDefinitions.json(
                        "{\"tamper\":true,\"s\":" + json(artifacts.schema()) + "}")))
            .get(0);
    assertThat(details(result).get("tampered")).hasValue(JsonBoolean.TRUE);
    Path original =
        artifacts.directory().resolve("sha-256").resolve(artifacts.schema().digest().value());
    assertThat(Digests.sha256(Files.readAllBytes(original))).isEqualTo(artifacts.schema().digest());
    assertThat(Files.readString(original, StandardCharsets.UTF_8))
        .isEqualTo("{\"type\":\"object\"}");
    assertPrivateDirectoriesDeleted();
    // and the next statement gets the verified bytes again
    ArtifactReaderChecks.v2Check(checks);
    JsonObject again =
        details(
            run(
                    access,
                    statement(
                        "v2",
                        ArtifactReaderChecks.V2,
                        TestDefinitions.json("{\"schema\":" + json(artifacts.schema()) + "}")))
                .get(0));
    assertThat(ArtifactReaderChecks.reported(again))
        .containsExactly(entry(artifacts.schema(), true));
  }
}
