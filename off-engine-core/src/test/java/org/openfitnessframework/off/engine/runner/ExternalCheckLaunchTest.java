package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.declaration;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.directory;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.python;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.runner.internal.Launcher;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.slf4j.LoggerFactory;

/**
 * External checks run through the execution API and the real launcher (PROJ-11 AC-2 to AC-6, AC-9,
 * AC-11, AC-13 to AC-16, EC-1 to EC-4, EC-7). Linux only: the process controls are Linux controls.
 */
@EnabledOnOs(OS.LINUX)
@SuppressWarnings("NullAway") // records of known kinds
class ExternalCheckLaunchTest {

  private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final Definition T1 = TestDefinitions.test("https://example.org/def/x-t1");
  private static final Definition M1 = TestDefinitions.measurement("https://example.org/def/x-m1");
  private static final JsonObject PARAMS = TestDefinitions.json("{\"layer\":\"roads\"}");
  private static final String ID = "https://example.org/checks/external";

  private static final String MEASURED =
      "respond({'protocol': P, 'result': {'kind': 'measurement', 'executionStatus': 'completed',"
          + " 'value': {'type': 'integer', 'value': '7', 'unit': '"
          + TestDefinitions.UNIT
          + "'}}, 'details': {'count': 7}, 'limitations': ['a note']})";

  @TempDir Path temp;
  private Path checks;
  private Path work;
  private Path data;
  private ListAppender<ILoggingEvent> log;

  @BeforeEach
  void setUp() throws IOException {
    checks = Files.createDirectories(temp.resolve("checks"));
    work = Files.createDirectories(temp.resolve("work"));
    data = Files.writeString(temp.resolve("data.csv"), "a,b\n1,2\n");
    log = new ListAppender<>();
    log.start();
    ((Logger) LoggerFactory.getLogger(Launcher.class)).addAppender(log);
  }

  /**
   * For tests about process trees, not about the process limit: RLIMIT_NPROC counts every thread of
   * the user (also the build's JVMs), so the default of 64 can be reached before the check forks.
   */
  private static final LaunchSettings MANY_PROCESSES =
      new LaunchSettings(
          LaunchSettings.defaults().maxMemoryBytes(),
          LaunchSettings.MAX_PROCESSES,
          LaunchSettings.defaults().maxFileBytes());

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(Launcher.class)).detachAppender(log);
  }

  private StatementResult run(
      String body, Definition definition, Duration timeout, LaunchSettings settings)
      throws IOException {
    return run(
        python(checks, "c", ID, List.of(definition), body), definition, timeout, settings, null);
  }

  private StatementResult run(String body, Definition definition) throws IOException {
    return run(body, definition, Duration.ofSeconds(30), LaunchSettings.defaults());
  }

  private StatementResult run(
      Path ignored,
      Definition definition,
      Duration timeout,
      LaunchSettings settings,
      JsonObject configuration) {
    ExternalCheck check = ExternalTestChecks.load(checks, settings);
    CheckRegistry registry =
        CheckRegistry.load(List.of(), null, List.of(check), java.util.Set.of()).value();
    CheckExecutor executor = new CheckExecutor(registry, new ExecutionSettings(1, timeout), CLOCK);
    Validation<List<StatementResult>> results =
        executor.execute(
            CheckSnapshot.file(data),
            List.of(
                new CheckStatement(
                    "r", definition.definition().kind(), definition.ref(), PARAMS, configuration)),
            work);
    assertThat(results.isValid()).as("%s", results).isTrue();
    return results.value().get(0);
  }

  private static JsonObject details(StatementResult result) {
    assertThat(result.record().limitations()).as("limitations").doesNotContain("CHECK_FAILED");
    return result.record().details();
  }

  private static String text(JsonObject object, String name) {
    return ((JsonString) object.get(name).orElseThrow()).value();
  }

  private static List<String> strings(JsonObject object, String name) {
    List<String> values = new ArrayList<>();
    for (JsonValue v : ((JsonArray) object.get(name).orElseThrow()).elements()) {
      values.add(((JsonString) v).value());
    }
    return values;
  }

  private static void assertReplaced(StatementResult result, String code) {
    AssertionRecord record = result.record();
    assertThat(record.limitations()).hasSize(1);
    assertThat(record.limitations().get(0)).startsWith(code + ":");
    assertThat(record.details()).isNull();
    assertThat(record.value()).isNull();
    assertThat(result.evidence()).isEmpty();
    if (record.result() != null) {
      assertThat(record.result().outcome()).isEqualTo(Outcome.CANT_TELL);
      assertThat(record.result().reason()).isEqualTo(ResultReason.EXECUTION_ERROR);
    } else {
      assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.ERROR);
    }
  }

  private void assertPrivateDirectoriesDeleted() throws IOException {
    try (Stream<Path> entries = Files.list(work)) {
      assertThat(entries.map(p -> p.getFileName().toString()))
          .noneMatch(n -> n.startsWith("external-"));
    }
  }

  private static void clear(Path directory) throws IOException {
    try (Stream<Path> paths = Files.walk(directory)) {
      paths
          .sorted(java.util.Comparator.reverseOrder())
          .filter(p -> !p.equals(directory))
          .forEach(p -> p.toFile().delete());
    }
  }

  private static boolean alive(long pid) {
    return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
  }

  // ------------------------------------------------------------------------------ AC-2, AC-3

  @Test
  void aValidResponseBecomesTheRecord() throws IOException {
    StatementResult result = run(MEASURED, M1);
    AssertionRecord record = result.record();
    assertThat(record.executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    assertThat(record.value().value()).isEqualTo("7");
    assertThat(record.limitations()).containsExactly("a note");
    assertThat(record.id()).isEqualTo("r");
    assertThat(record.parameters()).isEqualTo(PARAMS);
    assertPrivateDirectoriesDeleted();
  }

  @Test
  void theRequestCarriesEveryMemberAndValidatesAgainstTheSchema() throws IOException {
    StatementResult result =
        run(
            python(
                checks,
                "c",
                ID,
                List.of(T1),
                "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                    + " 'details': {'request': json.dumps(req)}})"),
            T1,
            Duration.ofSeconds(30),
            LaunchSettings.defaults(),
            TestDefinitions.json("{\"strict\":true}"));
    assertThat(result.record().result().outcome()).isEqualTo(Outcome.PASSED);
    String request = text(details(result), "request");
    assertThat(CheckProtocolTest.violations(request, "request")).isEmpty();
    JsonObject json = TestDefinitions.json(request);
    assertThat(json.members().keySet())
        .containsExactlyInAnyOrder(
            "protocol",
            "check",
            "definition",
            "definitionDocument",
            "parameters",
            "configuration",
            "snapshot",
            "outputDir",
            "deadline");
    assertThat(text(json, "protocol")).isEqualTo(CheckProtocol.ID);
    assertThat(json.get("definition")).hasValue(T1.ref().toJson());
    assertThat(json.get("definitionDocument"))
        .hasValue(TestDefinitions.json(new String(T1.bytes(), StandardCharsets.UTF_8)));
    assertThat(json.get("parameters")).hasValue(PARAMS);
    assertThat(json.get("configuration")).hasValue(TestDefinitions.json("{\"strict\":true}"));
    assertThat(json.get("snapshot"))
        .hasValue(
            TestDefinitions.json(
                "{\"digestKind\":\"content\",\"path\":\"" + data.toAbsolutePath() + "\"}"));
    assertThat(text(json, "outputDir"))
        .isEqualTo(work.resolve("statement-0").toAbsolutePath().toString());
    assertThat(text(json, "deadline")).isEqualTo("2026-12-06T10:00:30Z");
    JsonObject check = (JsonObject) json.get("check").orElseThrow();
    assertThat(text(check, "id")).isEqualTo(ID);
  }

  @Test
  void aConfigurationIsAbsentWithoutOneAndADirectorySnapshotIsAManifest() throws IOException {
    python(
        checks,
        "c",
        ID,
        List.of(T1),
        "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
            + " 'details': {'request': json.dumps(req)}})");
    ExternalCheck check = ExternalTestChecks.load(checks, LaunchSettings.defaults());
    CheckRegistry registry =
        CheckRegistry.load(List.of(), null, List.of(check), java.util.Set.of()).value();
    Path dir = Files.createDirectories(temp.resolve("snap"));
    Files.writeString(dir.resolve("a.csv"), "x\n");
    Validation<List<StatementResult>> results =
        new CheckExecutor(registry, new ExecutionSettings(1, Duration.ofSeconds(30)), CLOCK)
            .execute(
                new CheckSnapshot(dir, List.of("a.csv")),
                List.of(new CheckStatement("r", T1.definition().kind(), T1.ref(), PARAMS, null)),
                work);
    String request = text(results.value().get(0).record().details(), "request");
    assertThat(CheckProtocolTest.violations(request, "request")).isEmpty();
    JsonObject json = TestDefinitions.json(request);
    assertThat(json.members()).doesNotContainKey("configuration");
    assertThat(json.get("snapshot"))
        .hasValue(
            TestDefinitions.json(
                "{\"digestKind\":\"manifest\",\"root\":\""
                    + dir.toAbsolutePath()
                    + "\",\"files\":[\"a.csv\"]}"));
  }

  @Test
  void acceptedEvidenceIsKeptAndEvidenceOutsideTheOutputDirectoryIsInvalid() throws IOException {
    StatementResult ok =
        run(
            "open(os.path.join(req['outputDir'], 'log.json'), 'w').write('{}')\n"
                + "open(os.path.join(req['outputDir'], 'extra.txt'), 'w').write('x')\n"
                + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                + " 'evidence': [{'path': 'log.json', 'mediaType': 'application/json',"
                + " 'role': 'log', 'description': 'the log'}]})",
            T1);
    assertThat(ok.evidence()).hasSize(1);
    assertThat(ok.evidence().get(0).file()).exists();
    assertThat(ok.evidence().get(0).description()).isEqualTo("the log");
    assertThat(work.resolve("statement-0/extra.txt")).doesNotExist();

    // EC-4: absolute path, .. and a symbolic link out of the output directory
    for (String evidence : List.of("'/etc/hostname'", "'../x.json'", "'link.json'")) {
      clear(work);
      clear(checks);
      StatementResult invalid =
          run(
              "os.symlink('/etc/hostname', os.path.join(req['outputDir'], 'link.json'))\n"
                  + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                  + " 'evidence': [{'path': "
                  + evidence
                  + ", 'mediaType': 'application/json', 'role': 'log'}]})",
              T1);
      assertReplaced(invalid, "CHECK_OUTPUT_INVALID");
    }
  }

  // ------------------------------------------------------------------------------ AC-4, AC-5

  @Test
  void anyOtherExitCodeIsCheckFailedWhateverStdoutContains() throws IOException {
    StatementResult result =
        run(
            "sys.stdout.write(json.dumps({'protocol': P, 'result': {'kind': 'test', 'outcome':"
                + " 'earl:passed'}}))\nsys.stdout.flush()\nsys.exit(3)",
            T1);
    assertReplaced(result, "CHECK_FAILED");
  }

  @Test
  void aCheckKilledByASignalIsCheckFailed() throws IOException {
    assertReplaced(run("os.kill(os.getpid(), signal.SIGKILL)", T1), "CHECK_FAILED");
  }

  @Test
  void invalidResponsesAreCheckOutputInvalid() throws IOException {
    List<String> bodies =
        List.of(
            "sys.exit(0)",
            "sys.stdout.write('not json'); sys.exit(0)",
            "respond({'protocol': P})",
            "respond({'protocol': 'urn:other', 'result': {'kind': 'test', 'outcome': 'earl:passed'}})",
            // EC-7: a value for a test result, an outcome for a measurement
            "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed', 'value':"
                + " {'type': 'integer', 'value': '1'}}})",
            "respond({'protocol': P, 'result': {'kind': 'measurement', 'executionStatus':"
                + " 'completed', 'outcome': 'earl:passed'}})",
            // the wrong kind for the definition
            "respond({'protocol': P, 'result': {'kind': 'measurement', 'executionStatus':"
                + " 'inconclusive'}})");
    for (String body : bodies) {
      clear(checks);
      clear(work);
      assertReplaced(run(body, T1), "CHECK_OUTPUT_INVALID");
    }
  }

  @Test
  void aResultFailingTheGenericRecordChecksIsInvalid() throws IOException {
    // value out of range 0 … 100
    assertReplaced(run(MEASURED.replace("'7'", "'700'"), M1), "CHECK_OUTPUT_INVALID");
  }

  @Test
  void moreThanOneMebibyteOnStdoutKillsTheCheck() throws IOException {
    long start = System.nanoTime();
    StatementResult result =
        run(
            "while True:\n    sys.stdout.write('x' * 65536)\n",
            T1,
            Duration.ofSeconds(60),
            LaunchSettings.defaults());
    assertReplaced(result, "CHECK_OUTPUT_INVALID");
    assertThat(result.record().limitations().get(0)).contains("RESOURCE_LIMIT");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(30));
  }

  // ------------------------------------------------------------------------------------- AC-6

  @Test
  void stderrGoesToTheLogAndNeverToTheReport() throws IOException {
    StatementResult result =
        run(
            "sys.stderr.write('diagnostic-marker\\n2026 forged line\\x1b[31m ' + 'y' * 100000)\n"
                + "sys.stderr.flush()\n"
                + MEASURED,
            M1);
    assertThat(result.record().toString()).doesNotContain("diagnostic-marker");
    List<String> messages =
        log.list.stream()
            .map(ILoggingEvent::getFormattedMessage)
            .filter(m -> m.contains("stderr"))
            .toList();
    assertThat(messages).hasSize(1);
    // line breaks and control characters are escaped: a check cannot forge log lines
    assertThat(messages.get(0))
        .contains("diagnostic-marker\\n2026 forged line\\u001b[31m")
        .doesNotContain("\n")
        .contains("first 65536 logged");
    assertThat(messages.get(0).length()).isLessThan(67_000);
  }

  // ------------------------------------------------------------------------------------- AC-9

  @Test
  void argumentsArePassedUnchangedWithoutAShell() throws IOException {
    List<String> args = List.of("$HOME", "; touch /tmp/ofe-pwned", "*", "a b", "`id`", "");
    List<String> command = new ArrayList<>(List.of("./check.py"));
    command.addAll(args);
    directory(
        checks,
        "c",
        declaration(ID, List.of(T1), command),
        List.of(T1),
        ExternalTestChecks.HEAD
            + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
            + " 'details': {'args': sys.argv[1:]}})\n");
    StatementResult result = run(null, T1, Duration.ofSeconds(30), LaunchSettings.defaults(), null);
    assertThat(strings(details(result), "args")).isEqualTo(args);
  }

  // ------------------------------------------------------------------------- AC-13, AC-14

  @Test
  void theEnvironmentIsExactlyTheFixedOneAndNoSecretIsVisible() throws IOException {
    assertThat(System.getenv("OFE_TEST_SECRET")).as("set by the build").isNotBlank();
    StatementResult result =
        run(
            "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                + " 'details': {'env': json.dumps(dict(os.environ)), 'cwd': os.getcwd()}})",
            T1);
    JsonObject env = TestDefinitions.json(text(details(result), "env"));
    String cwd = text(details(result), "cwd");
    assertThat(env.members().keySet())
        .containsExactlyInAnyOrder("PATH", "LANG", "TZ", "HOME", "TMPDIR");
    assertThat(text(env, "PATH")).isEqualTo("/usr/local/bin:/usr/bin:/bin");
    assertThat(text(env, "LANG")).isEqualTo("C.UTF-8");
    assertThat(text(env, "TZ")).isEqualTo("UTC");
    assertThat(text(env, "HOME")).isEqualTo(cwd).isEqualTo(text(env, "TMPDIR"));
    assertThat(cwd).isEqualTo(work.resolve("external-0").toAbsolutePath().toString());
    assertThat(env.toString()).doesNotContain(System.getenv("OFE_TEST_SECRET"));
    assertPrivateDirectoriesDeleted();
  }

  @Test
  void noHandlesBesidesStdioAreInherited() throws IOException {
    StatementResult result =
        run(
            "fds = []\nfor fd in range(3, 1024):\n    try:\n        os.fstat(fd)\n"
                + "        fds.append(str(fd))\n    except OSError:\n        pass\n"
                + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                + " 'details': {'fds': fds}})",
            T1);
    assertThat(strings(details(result), "fds")).isEmpty();
  }

  @Test
  void thePrivateDirectoryIsDeletedEvenIfTheCheckLocksIt() throws IOException {
    StatementResult result =
        run(
            "os.makedirs('locked/inner')\nopen('locked/inner/f', 'w').write('x')\n"
                + "os.chmod('locked/inner', 0)\nos.chmod('locked', 0o500)\n"
                + MEASURED,
            M1);
    assertThat(result.record().executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    assertPrivateDirectoriesDeleted();
  }

  // ------------------------------------------------------------------- AC-15, EC-2, EC-3

  @Test
  void atTheDeadlineTheWholeTreeIsKilledEvenIfItIgnoresSigterm() throws IOException {
    Path pids = temp.resolve("pids");
    long start = System.nanoTime();
    StatementResult result =
        run(
            "signal.signal(signal.SIGTERM, signal.SIG_IGN)\n"
                + "child = os.fork()\n"
                + "if child == 0:\n"
                + "    signal.signal(signal.SIGTERM, signal.SIG_IGN)\n"
                + "    time.sleep(300)\n"
                + "    os._exit(0)\n"
                + "open('"
                + pids
                + "', 'w').write(f'{os.getpid()} {child}')\n"
                + "time.sleep(300)\n",
            T1,
            Duration.ofSeconds(2),
            MANY_PROCESSES);
    Duration took = Duration.ofNanos(System.nanoTime() - start);
    assertReplaced(result, "CHECK_TIMEOUT");
    assertThat(took)
        .isGreaterThanOrEqualTo(Duration.ofSeconds(7))
        .isLessThan(Duration.ofSeconds(25));
    for (String pid : Files.readString(pids).split(" ", -1)) {
      assertThat(alive(Long.parseLong(pid))).as("pid %s", pid).isFalse();
    }
    assertPrivateDirectoriesDeleted();
  }

  @Test
  void aCheckThatStopsOnSigtermIsGoneBeforeTheGracePeriod() throws IOException {
    long start = System.nanoTime();
    StatementResult result =
        run("time.sleep(300)", T1, Duration.ofSeconds(1), LaunchSettings.defaults());
    assertReplaced(result, "CHECK_TIMEOUT");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
  }

  @Test
  void aCheckThatNeverReadsStdinDoesNotBlockTheEngine() throws IOException {
    StringBuilder big = new StringBuilder("{\"blob\":\"");
    big.append("z".repeat(512 * 1024)).append("\"}");
    python(checks, "c", ID, List.of(T1), "");
    // the HEAD reads stdin; replace the program by one that never reads it
    Files.writeString(
        checks.resolve("c/check.py"), "#!/usr/bin/env python3\nimport time\ntime.sleep(300)\n");
    long start = System.nanoTime();
    StatementResult result =
        run(
            null,
            T1,
            Duration.ofSeconds(1),
            LaunchSettings.defaults(),
            TestDefinitions.json(big.toString()));
    assertReplaced(result, "CHECK_TIMEOUT");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
  }

  @Test
  void aDaemonLeftBehindIsKilledAfterTheResponse() throws IOException {
    Path pids = temp.resolve("daemon");
    StatementResult result =
        run(
            "if os.fork() == 0:\n"
                + "    if os.fork() == 0:\n"
                + "        sys.stdout.close(); sys.stderr.close()\n"
                + "        open('"
                + pids
                + "', 'w').write(str(os.getpid()))\n"
                + "        time.sleep(300)\n"
                + "    os._exit(0)\n"
                + "os.wait()\n"
                + "while not os.path.exists('"
                + pids
                + "'):\n    time.sleep(0.01)\n"
                + MEASURED,
            M1,
            Duration.ofSeconds(30),
            MANY_PROCESSES);
    assertThat(result.record().executionStatus()).isEqualTo(ExecutionStatus.COMPLETED);
    String pid = Files.readString(pids);
    assertThat(alive(Long.parseLong(pid))).isFalse();
  }

  // ------------------------------------------------------------------------------------ AC-16

  @Test
  void theLinuxLimitsAreApplied() throws IOException {
    StatementResult result =
        run(
            "lim = {n: resource.getrlimit(getattr(resource, n))[1] for n in"
                + " ['RLIMIT_AS', 'RLIMIT_CPU', 'RLIMIT_FSIZE', 'RLIMIT_NPROC']}\n"
                + "respond({'protocol': P, 'result': {'kind': 'test', 'outcome': 'earl:passed'},"
                + " 'details': {k: str(v) for k, v in lim.items()}})",
            T1,
            Duration.ofSeconds(20),
            new LaunchSettings(1L << 30, 64, 123_456));
    JsonObject details = details(result);
    assertThat(text(details, "RLIMIT_AS")).isEqualTo(Long.toString(1L << 30));
    assertThat(text(details, "RLIMIT_CPU")).isEqualTo("20");
    assertThat(text(details, "RLIMIT_FSIZE")).isEqualTo("123456");
    assertThat(Long.parseLong(text(details, "RLIMIT_NPROC"))).isGreaterThanOrEqualTo(64);
  }

  @Test
  void exceedingTheAddressSpaceIsCheckFailed() throws IOException {
    assertReplaced(
        run(
            "x = bytearray(1536 * 1024 * 1024)\n" + MEASURED,
            M1,
            Duration.ofSeconds(30),
            new LaunchSettings(1L << 30, 64, 1 << 20)),
        "CHECK_FAILED");
  }

  @Test
  void exceedingTheFileSizeIsCheckFailed() throws IOException {
    assertReplaced(
        run(
            // CPython ignores SIGXFSZ, so the limit surfaces as OSError (EFBIG); a check
            // that writes and closes its file normally fails with it
            "with open(os.path.join(req['outputDir'], 'big'), 'wb') as f:\n"
                + "    f.write(b'x' * 200000)\n"
                + MEASURED,
            M1,
            Duration.ofSeconds(30),
            new LaunchSettings(1L << 30, 64, 100_000)),
        "CHECK_FAILED");
  }

  @Test
  void exceedingTheProcessLimitIsCheckFailed() throws IOException {
    // Linux does not enforce RLIMIT_NPROC for root
    org.junit.jupiter.api.Assumptions.assumeFalse("root".equals(System.getProperty("user.name")));
    assertReplaced(
        run(
            "kids = []\n"
                + "for i in range(200):\n"
                + "    pid = os.fork()\n"
                + "    if pid == 0:\n"
                + "        time.sleep(30)\n"
                + "        os._exit(0)\n"
                + "    kids.append(pid)\n"
                + MEASURED,
            M1,
            Duration.ofSeconds(30),
            new LaunchSettings(1L << 30, 4, 1 << 20)),
        "CHECK_FAILED");
  }

  @Test
  void exceedingTheCpuTimeEndsTheCheck() throws IOException {
    StatementResult result =
        run("while True:\n    pass\n", M1, Duration.ofSeconds(1), LaunchSettings.defaults());
    String line = result.record().limitations().get(0);
    assertThat(line).matches("(CHECK_FAILED|CHECK_TIMEOUT):.*");
  }

  @Test
  void executeOutsideTheExecutionApiThrowsOnFailure() throws Exception {
    python(checks, "c", ID, List.of(M1), MEASURED);
    ExternalCheck check = ExternalTestChecks.load(checks, LaunchSettings.defaults());
    Path output = Files.createDirectories(work.resolve("out"));
    org.openfitnessframework.off.engine.spi.CheckContext context =
        new org.openfitnessframework.off.engine.spi.CheckContext(
            data,
            List.of(),
            PARAMS,
            M1.ref(),
            M1.definition(),
            null,
            output,
            Instant.now().plusSeconds(30));
    assertThat(check.execute(context))
        .isInstanceOf(org.openfitnessframework.off.engine.spi.CheckResult.Measurement.class);
    Files.writeString(checks.resolve("c/check.py"), "#!/bin/sh\nexit 4\n");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> check.execute(context))
        .isInstanceOf(ExternalCheck.ExternalCheckException.class);
    assertThat(Map.of()).isEmpty();
  }
}
