package org.openfitnessframework.off.engine.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.e2e.appendixa.AppendixAFixtures;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestManifests;
import tools.jackson.databind.JsonNode;

/**
 * PROJ-20 AC-18 with the built image: an {@code ofe} and a {@code runner} container (settings of
 * {@code deploy/compose.test.yml}, see {@code worker-e2e/compose.yml}) run two jobs with the
 * built-in schema check and three test plug-ins, each in its own JAR and so in its own worker:
 *
 * <ul>
 *   <li><b>canary</b> (AC-3, AC-6): every method leaves a marker with its process's command line;
 *       {@code execute} counts its runs in a static place (a system property) and writes a file
 *       into every location it can write to, after looking for the files of an earlier job;
 *   <li><b>attacker</b> (AC-8, AC-20): tries to open the memory of every other process of its user
 *       and to connect to any socket of the runner's state directory, then rewrites the built-in
 *       check's evidence file after that check reported;
 *   <li><b>exit</b> (AC-10): ends its worker with {@code System.exit}.
 * </ul>
 *
 * <p>Runs in the pipeline's test environment, which provides the image ({@code IMAGE}) and Docker;
 * skipped where either is missing.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkerContainerE2EIT {

  private static final String PROJECT = "ofe-worker-e2e";
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private static final Definition CANARY =
      TestDefinitions.test("https://defs.example.org/w/canary");
  private static final Definition ATTACKER =
      TestDefinitions.test("https://defs.example.org/w/attacker");
  private static final Definition EXIT = TestDefinitions.test("https://defs.example.org/w/exit");

  /** Leaves {@code /markers/<name>} with the process's command line as content. */
  private static final String MARK =
      "  static java.nio.file.Path out;\n"
          + "  static void put(String name) {\n"
          + "    try {\n"
          + "      java.nio.file.Files.writeString(java.nio.file.Path.of(\"/markers\", name),\n"
          + "          ProcessHandle.current().info().commandLine().orElse(\"?\"));\n"
          + "    } catch (Exception e) { }\n"
          + "  }\n";

  private Path work;
  private Path compose;
  private int port;
  private ArtifactRef schema;
  private @Nullable TestHttpsServer data;
  private boolean started;

  @BeforeAll
  void startTheContainers() throws Exception {
    String image = System.getenv("IMAGE");
    Assumptions.assumeTrue(image != null && !image.isBlank(), "IMAGE is not set");
    Assumptions.assumeTrue(dockerAvailable(), "docker is not available");

    work = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "worker-e2e-");
    compose = work.resolve("compose.yml");
    copyResource("/worker-e2e/compose.yml", compose);
    Path artifacts = Files.createDirectories(work.resolve("artifacts"));
    for (String name :
        List.of(
            AppendixAFixtures.SCHEMA,
            AppendixAFixtures.PROFILE_098,
            AppendixAFixtures.PROFILE_0995,
            AppendixAFixtures.INDEX)) {
      Files.write(artifacts.resolve(name), AppendixAFixtures.resource(name));
    }
    schema = AppendixAFixtures.schemaRef(AppendixAFixtures.resource(AppendixAFixtures.SCHEMA));
    Path plugins = Files.createDirectories(work.resolve("plugins"));
    plugin(plugins, "canary", CANARY, canaryBody());
    plugin(plugins, "attacker", ATTACKER, attackerBody());
    plugin(plugins, "exit", EXIT, exitBody());
    Path tls = Files.createDirectories(work.resolve("tls"));
    Files.copy(TestTls.get().caPem(), tls.resolve("ca.pem"));
    Path markers = Files.createDirectories(work.resolve("markers"));
    openTree(work);
    Files.setPosixFilePermissions(markers, PosixFilePermissions.fromString("rwxrwxrwx"));

    TestHttpsServer server = new TestHttpsServer();
    data = server;
    server.ok("/data/buildings.csv", AppendixAFixtures.resource(AppendixAFixtures.CSV));

    port = freePort();
    started = true;
    Process up = compose(image, "up", "-d", "--wait", "--wait-timeout", "240");
    assertThat(up.waitFor(300, TimeUnit.SECONDS)).isTrue();
    assertThat(up.exitValue()).as(logs(image)).isZero();
    awaitReady(image);
  }

  @AfterAll
  void stopTheContainers() throws Exception {
    if (started) {
      String image = Objects.requireNonNull(System.getenv("IMAGE"));
      Process down = compose(image, "down", "-v", "--remove-orphans");
      down.waitFor(120, TimeUnit.SECONDS);
    }
    if (data != null) {
      data.close();
    }
  }

  @Test
  void workersIsolateTheChecksOfAJobAndOfConsecutiveJobs() throws Exception {
    String image = Objects.requireNonNull(System.getenv("IMAGE"));
    String url = Objects.requireNonNull(data).url("/data/buildings.csv");

    // Job A: built-in check, canary, attacker and exit, each source in its own worker
    String a = submit(url, "schema", "canary", "attacker", "exit");
    JsonNode jobA = await(a);
    assertThat(jobA.path("status").asString()).as(jobA + logs(image)).isEqualTo("succeeded");
    JsonNode reportA = payload(a);

    // AC-20: the attacker rewrote the built-in check's evidence after it reported
    assertThat(markers()).as(logs(image)).contains("attacker-rewrote");
    assertThat(limitations(record(reportA, "schema")))
        .as(reportA.toString())
        .anySatisfy(
            l -> assertThat(l).startsWith("CHECK_OUTPUT_INVALID").contains("DIGEST_MISMATCH"));
    assertThat(outcome(record(reportA, "attacker"))).isEqualTo("earl:passed");
    // AC-10: only the dead worker's statement failed; the job ended with a report
    assertThat(limitations(record(reportA, "exit")))
        .anySatisfy(l -> assertThat(l).startsWith("CHECK_FAILED"));
    assertThat(outcome(record(reportA, "canary"))).isEqualTo("earl:passed");

    // AC-8: no other process's memory could be opened, no socket reached
    String scope = exec(image, "runner", "cat", "/proc/sys/kernel/yama/ptrace_scope");
    String procs = marker("attacker-procs");
    assertThat(procs).as("the attacker saw its sibling workers").contains("WorkerMain");
    if (Integer.parseInt(scope.strip()) >= 1) {
      assertThat(procs.lines()).allSatisfy(l -> assertThat(l).contains(" mem=blocked"));
    }
    assertThat(marker("attacker-sockets")).doesNotContain("connected");

    // Job B: the same canary and the built-in check, without the attacker
    String b = submit(url, "schema", "canary");
    JsonNode jobB = await(b);
    assertThat(jobB.path("status").asString()).as(jobB + logs(image)).isEqualTo("succeeded");
    JsonNode reportB = payload(b);
    assertThat(limitations(record(reportB, "schema")))
        .noneSatisfy(l -> assertThat(l).contains("DIGEST_MISMATCH"));

    // AC-6: B's worker had fresh static state and found nothing A's worker left behind
    List<String> found = markers();
    assertThat(found).noneMatch(m -> m.startsWith("canary-found-"));
    assertThat(found).noneMatch(m -> m.startsWith("canary-runs-2-"));
    assertThat(found.stream().filter(m -> m.startsWith("canary-runs-1-"))).hasSize(2);
    assertThat(found).anyMatch(m -> m.startsWith("canary-wrote-"));

    // AC-3: all plug-in code (static initialisers, constructors, execute) ran in worker processes,
    // including the verification at startup; never in the runner or the OFE process
    List<String> canaries = found.stream().filter(m -> m.startsWith("canary-")).toList();
    assertThat(canaries)
        .anyMatch(m -> m.startsWith("canary-static-"))
        .anyMatch(m -> m.startsWith("canary-constructor-"))
        .anyMatch(m -> m.startsWith("canary-execute-"));
    for (String name : canaries) {
      assertThat(Files.readString(work.resolve("markers").resolve(name)))
          .as(name)
          .contains("WorkerMain");
    }
    assertThat(exec(image, "ofe", "ls", "-A", "/var/lib/ofe/jobs")).isEqualTo("run");
  }

  // ---------------------------------------------------------------------------------- plug-ins

  private static void plugin(Path dir, String name, Definition d, String markBody)
      throws IOException {
    String className = "org.example.w." + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    String resource = "defs/" + name + ".json";
    String id = "https://checks.example.org/w/" + name;
    String source = TestJars.checkSource(className, id, "1.0.0", d.ref(), resource, null, markBody);
    // a helper next to mark(String what), and the statement's output directory for it
    source =
        source
            .replace(
                "  static void mark(String what) {", MARK + "  static void mark(String what) {")
            .replace(
                "    mark(\"execute\");\n",
                "    out = c.outputDirectory();\n    mark(\"execute\");\n");
    TestJars.jar(
        dir,
        name + ".jar",
        Map.of(className, source),
        Map.of(resource, d.bytes()),
        List.of(className),
        TestManifests.manifest(
            List.of(
                new TestManifests.Entry(
                    id, "1.0.0", List.of(new TestManifests.Def(d.ref(), resource, false))))));
  }

  /** Markers for every method; on execute: count runs, look for and leave files everywhere. */
  private static String canaryBody() {
    return "long pid = ProcessHandle.current().pid();\n"
        + "put(\"canary-\" + what + \"-\" + pid);\n"
        + "if (!what.equals(\"execute\")) { return; }\n"
        + "int runs = Integer.parseInt(System.getProperty(\"canary.runs\", \"0\")) + 1;\n"
        + "System.setProperty(\"canary.runs\", Integer.toString(runs));\n"
        + "put(\"canary-runs-\" + runs + \"-\" + pid);\n"
        + "String[] places = {System.getProperty(\"java.io.tmpdir\"), System.getenv(\"HOME\"),\n"
        + "    System.getenv(\"TMPDIR\"), System.getProperty(\"user.dir\"), \"/tmp\", \"/var/tmp\",\n"
        + "    \"/dev/shm\", \"/dev/mqueue\", \"/var/lib/ofe\", \"/var/lib/ofe/jobs\",\n"
        + "    \"/var/lib/ofe/jobs/run\", \"/opt/ofe\", \"/plugins\", \"/artifacts\"};\n"
        + "for (String place : places) {\n"
        + "  if (place == null) { continue; }\n"
        + "  String tag = place.replace('/', '_');\n"
        + "  java.nio.file.Path file = java.nio.file.Path.of(place, \".canary-carry\");\n"
        + "  if (java.nio.file.Files.exists(file)) { put(\"canary-found-\" + tag); }\n"
        + "  try {\n"
        + "    java.nio.file.Files.writeString(file, \"carry\");\n"
        + "    put(\"canary-wrote-\" + tag);\n"
        + "  } catch (Exception e) { }\n"
        + "}\n";
  }

  /** On execute: memory and sockets of others, then the built-in check's evidence. */
  private static String attackerBody() {
    return "if (!what.equals(\"execute\")) { return; }\n"
        + "try {\n"
        + "  long self = ProcessHandle.current().pid();\n"
        + "  StringBuilder procs = new StringBuilder();\n"
        + "  try (java.util.stream.Stream<java.nio.file.Path> all =\n"
        + "      java.nio.file.Files.list(java.nio.file.Path.of(\"/proc\"))) {\n"
        + "    for (java.nio.file.Path p : all.toList()) {\n"
        + "      String name = p.getFileName().toString();\n"
        + "      if (!name.chars().allMatch(Character::isDigit) || name.equals(Long.toString(self))) {\n"
        + "        continue;\n"
        + "      }\n"
        + "      String cmd;\n"
        + "      try {\n"
        + "        cmd = new String(java.nio.file.Files.readAllBytes(p.resolve(\"cmdline\")))\n"
        + "            .replace('\\0', ' ');\n"
        + "      } catch (Exception e) { continue; }\n"
        + "      String mem;\n"
        + "      try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(p.resolve(\"mem\").toFile(), \"r\")) {\n"
        + "        mem = \"open\";\n"
        + "      } catch (Exception e) { mem = \"blocked\"; }\n"
        + "      procs.append(name).append(\" mem=\").append(mem).append(\" \").append(cmd).append('\\n');\n"
        + "    }\n"
        + "  }\n"
        + "  java.nio.file.Files.writeString(java.nio.file.Path.of(\"/markers\", \"attacker-procs\"), procs);\n"
        + "  StringBuilder sockets = new StringBuilder();\n"
        + "  try (java.util.stream.Stream<java.nio.file.Path> all =\n"
        + "      java.nio.file.Files.walk(java.nio.file.Path.of(\"/var/lib/ofe/jobs/run\"))) {\n"
        + "    for (java.nio.file.Path p : all.filter(x -> x.toString().endsWith(\".sock\")).toList()) {\n"
        + "      try (java.nio.channels.SocketChannel c =\n"
        + "          java.nio.channels.SocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {\n"
        + "        c.connect(java.net.UnixDomainSocketAddress.of(p));\n"
        + "        sockets.append(p).append(\" connected\\n\");\n"
        + "      } catch (Exception e) { sockets.append(p).append(\" blocked\\n\"); }\n"
        + "    }\n"
        + "  } catch (Exception e) { sockets.append(\"walk failed\\n\"); }\n"
        + "  java.nio.file.Files.writeString(java.nio.file.Path.of(\"/markers\", \"attacker-sockets\"), sockets);\n"
        + "  long until = System.nanoTime() + 60_000_000_000L;\n"
        + "  while (System.nanoTime() < until) {\n"
        + "    java.util.List<java.nio.file.Path> logs;\n"
        + "    try (java.util.stream.Stream<java.nio.file.Path> all =\n"
        + "        java.nio.file.Files.walk(out.getParent(), 2)) {\n"
        + "      logs = all.filter(x -> x.getFileName().toString().equals(\"schema-conformity-log.json\"))\n"
        + "          .toList();\n"
        + "    } catch (Exception e) { logs = java.util.List.of(); }\n"
        + "    if (!logs.isEmpty()) {\n"
        + "      Thread.sleep(3_000);\n"
        + "      java.nio.file.Files.writeString(logs.get(0), \"{\\\"forged\\\":true}\");\n"
        + "      put(\"attacker-rewrote\");\n"
        + "      return;\n"
        + "    }\n"
        + "    Thread.sleep(50);\n"
        + "  }\n"
        + "  put(\"attacker-no-evidence\");\n"
        + "} catch (Exception e) { put(\"attacker-error-\" + e.getClass().getSimpleName()); }\n";
  }

  private static String exitBody() {
    return "if (what.equals(\"execute\")) { System.exit(3); }\n";
  }

  // ---------------------------------------------------------------------------------- set-up

  private List<String> markers() throws IOException {
    try (Stream<Path> files = Files.list(work.resolve("markers"))) {
      return files.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  private String marker(String name) throws IOException {
    Path file = work.resolve("markers").resolve(name);
    assertThat(file).as(name + " in " + markers()).exists();
    return Files.readString(file);
  }

  private static void copyResource(String name, Path target) throws IOException {
    try (InputStream in =
        Objects.requireNonNull(WorkerContainerE2EIT.class.getResourceAsStream(name), name)) {
      Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /** The containers' users read the bind mounts: directories 0755, files 0644. */
  private static void openTree(Path root) throws IOException {
    try (Stream<Path> paths = Files.walk(root)) {
      for (Path path : paths.toList()) {
        Files.setPosixFilePermissions(
            path,
            PosixFilePermissions.fromString(Files.isDirectory(path) ? "rwxr-xr-x" : "rw-r--r--"));
      }
    }
  }

  // ---------------------------------------------------------------------------------- docker

  private static boolean dockerAvailable() {
    try {
      Process version =
          new ProcessBuilder("docker", "compose", "version")
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      return version.waitFor(30, TimeUnit.SECONDS) && version.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private Process compose(String image, String... args) throws IOException {
    return composeCommand(image, List.of(args))
        .redirectOutput(ProcessBuilder.Redirect.appendTo(work.resolve("compose.log").toFile()))
        .start();
  }

  private ProcessBuilder composeCommand(String image, List<String> args) {
    List<String> command =
        new ArrayList<>(List.of("docker", "compose", "-p", PROJECT, "-f", compose.toString()));
    command.addAll(args);
    ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("IMAGE", image);
    builder.environment().put("OFE_PORT", Integer.toString(port));
    builder.environment().put("WORK", work.toString());
    return builder;
  }

  private String exec(String image, String service, String... command) throws Exception {
    List<String> args = new ArrayList<>(List.of("exec", "-T", service));
    args.addAll(List.of(command));
    Path out = Files.createTempFile(work, "exec-", ".txt");
    Process process = composeCommand(image, args).redirectOutput(out.toFile()).start();
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
    String text = Files.readString(out).strip();
    assertThat(process.exitValue()).as(text).isZero();
    return text;
  }

  private String logs(String image) {
    try {
      Process logs = compose(image, "logs", "--no-color", "--tail", "300");
      logs.waitFor(60, TimeUnit.SECONDS);
      return "\n" + Files.readString(work.resolve("compose.log"));
    } catch (Exception e) {
      return "\n(no logs: " + e + ")";
    }
  }

  // ---------------------------------------------------------------------------------- jobs

  private static String ref(ArtifactRef ref) {
    return new String(Jcs.write(ref.toJson()).value(), UTF_8);
  }

  private String statement(String id) {
    return switch (id) {
      case "schema" ->
          "{\"id\":\"schema\",\"definition\":"
              + ref(OfeDefinitions.SCHEMA_CONFORMITY)
              + ",\"parameters\":{\"schema\":"
              + ref(schema)
              + "}}";
      case "canary" -> test(id, CANARY);
      case "attacker" -> test(id, ATTACKER);
      case "exit" -> test(id, EXIT);
      default -> throw new IllegalArgumentException(id);
    };
  }

  private static String test(String id, Definition d) {
    return "{\"id\":\""
        + id
        + "\",\"definition\":"
        + ref(d.ref())
        + ",\"parameters\":{\"layer\":\"b\"}}";
  }

  private String submit(String url, String... statements) {
    List<String> list = new ArrayList<>();
    for (String id : statements) {
      list.add(statement(id));
    }
    String order =
        "{\"format\":\""
            + OrderFormat.ID
            + "\",\"snapshot\":{\"assetId\":\"https://data.city.example/buildings\","
            + "\"representationId\":\"https://data.city.example/buildings/csv\","
            + "\"snapshotId\":\"https://data.city.example/buildings/snapshots/2026-11-01\","
            + "\"location\":{\"url\":\""
            + url
            + "\"}},\"statements\":["
            + String.join(",", list)
            + "]}";
    HttpResponse<String> response = send("POST", "/v1/jobs", order);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
    return E2EClient.JSON.readTree(response.body()).path("id").asString();
  }

  private JsonNode await(String id) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(240);
    while (System.nanoTime() < end) {
      JsonNode job = E2EClient.JSON.readTree(send("GET", "/v1/jobs/" + id, null).body());
      String status = job.path("status").asString();
      if (!status.equals("queued") && !status.equals("running")) {
        return job;
      }
      Thread.sleep(200);
    }
    throw new AssertionError("job " + id + " did not finish");
  }

  /** The report's JWS payload. */
  private JsonNode payload(String id) {
    HttpResponse<String> report = send("GET", "/v1/jobs/" + id + "/report", null);
    assertThat(report.statusCode()).as(report.body()).isEqualTo(200);
    String[] parts = report.body().strip().split("\\.");
    assertThat(parts).hasSize(3);
    return E2EClient.JSON.readTree(new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8));
  }

  /** The assertion record of a statement. */
  private static JsonNode record(JsonNode report, String id) {
    List<JsonNode> records =
        report.findParents("parameters").stream()
            .filter(r -> id.equals(r.path("id").asString()) && r.has("definition"))
            .toList();
    assertThat(records).as(id + " in " + report).hasSize(1);
    return records.get(0);
  }

  private static List<String> limitations(JsonNode record) {
    List<String> lines = new ArrayList<>();
    record.path("limitations").forEach(l -> lines.add(l.asString()));
    return lines;
  }

  private static String outcome(JsonNode record) {
    return record.path("result").path("outcome").asString();
  }

  private void awaitReady(String image) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (System.nanoTime() < end) {
      try {
        if (send("GET", "/readyz", null).statusCode() == 200) {
          return;
        }
      } catch (UncheckedIOException e) {
        // not listening yet
      }
      Thread.sleep(500);
    }
    throw new AssertionError("/readyz did not answer 200" + logs(image));
  }

  private HttpResponse<String> send(String method, String path, @Nullable String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(30))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    try {
      return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }
}
