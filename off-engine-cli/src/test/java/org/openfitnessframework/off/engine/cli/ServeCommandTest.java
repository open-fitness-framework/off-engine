package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.server.OfeServer;
import org.openfitnessframework.off.engine.server.ServicePaths;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

/** {@code ofe serve}: the startup rules of the HTTP service (PROJ-13 AC-6, AC-17, AC-20, EC-7). */
@SuppressWarnings("NullAway") // the gateway is asserted to be present
class ServeCommandTest {

  static final String ISSUER = "https://ofe.example.org/issuer";

  @TempDir Path dir;

  private final Map<String, String> env = new HashMap<>();
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private String err = "";

  @BeforeEach
  void setUp() {
    logs.start();
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
    env.put("OFE_DATA_DIR", dir.resolve("data").toString());
    env.put("OFE_JOB_DIR", dir.resolve("jobs").toString());
    env.put("PORT", "0");
    env.put("OFE_ISSUER", ISSUER);
  }

  @AfterEach
  void tearDown() {
    ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
  }

  private Ofe ofe() {
    return new Ofe(
        env,
        Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC),
        new SecureRandom());
  }

  private int run(String... args) {
    StringWriter o = new StringWriter();
    StringWriter e = new StringWriter();
    CommandLine cli = Ofe.commandLine(ofe());
    cli.setOut(new PrintWriter(o, true));
    cli.setErr(new PrintWriter(e, true));
    int code = cli.execute(args);
    err = e.toString();
    return code;
  }

  private ServeCommand serve(String... args) {
    CommandLine cli = Ofe.commandLine(ofe());
    CommandLine.ParseResult parsed = cli.parseArgs(args);
    return (ServeCommand) parsed.subcommand().commandSpec().userObject();
  }

  private Path key() {
    Path key = dir.resolve("signing-key.jwk");
    assertThat(run("keys", "generate", "--out", key.toString())).isZero();
    env.put("OFE_SIGNING_KEY_FILE", key.toString());
    return key;
  }

  private boolean logged(String prefix) {
    return logs.list.stream().anyMatch(e -> e.getFormattedMessage().startsWith(prefix));
  }

  @Test
  void usesTheCheckRunnerByDefault() {
    key();
    ServeCommand.Prepared prepared = serve("serve", "--runner-wait", "PT10S").prepare();
    try {
      assertThat(prepared.setup().settings().checksRunner()).isEqualTo("remote");
      assertThat(prepared.setup().settings().runnerWait()).isEqualTo(Duration.ofSeconds(10));
      assertThat(prepared.setup().runner()).isNotNull();
      assertThat(prepared.setup().runner().isReady()).isFalse();
      assertThat(logged("checks.remote")).isTrue();
      assertThat(logged("checks.local")).isFalse();
    } finally {
      prepared.setup().runner().close();
    }
  }

  @Test
  void theLocalOptInKeepsChecksInTheProcess() {
    key();
    ServeCommand.Prepared prepared = serve("serve", "--checks-runner", "local").prepare();
    assertThat(prepared.setup().runner()).isNull();
    assertThat(logged("checks.local")).isTrue();
  }

  private void pluginDirectory() throws java.io.IOException {
    Path plugins = java.nio.file.Files.createDirectories(dir.resolve("plugins"));
    org.openfitnessframework.off.engine.testchecks.TestJars.pluginJar(
        plugins,
        "topology.jar",
        java.util.List.of("org.example.topo.TopologyCheck"),
        new org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck(
            "org.example.topo.TopologyCheck",
            "https://example.org/checks/topology",
            org.openfitnessframework.off.engine.testchecks.TestDefinitions.test(
                "https://example.org/def/topology")));
    env.put("OFE_PLUGIN_DIR", plugins.toString());
  }

  @Test
  void localChecksWithPluginsWarnThatPluginCodeRunsInTheProcess() throws Exception {
    // PROJ-19 AC-18
    key();
    pluginDirectory();
    ServeCommand.Prepared prepared = serve("serve", "--checks-runner", "local").prepare();
    assertThat(prepared.setup().runner()).isNull();
    assertThat(
            logs.list.stream()
                .filter(e -> e.getFormattedMessage().startsWith("checks.plugins_in_process"))
                .findFirst()
                .orElseThrow()
                .getKeyValuePairs()
                .toString())
        .contains("topology.jar sha-256:");
  }

  @Test
  void theRunnerModeRegistersPluginsFromTheirManifestWithoutAWarning() throws Exception {
    // PROJ-19 AC-5, AC-18
    key();
    pluginDirectory();
    ServeCommand.Prepared prepared = serve("serve").prepare();
    try {
      assertThat(logged("checks.plugins_in_process")).isFalse();
      assertThat(prepared.setup().runner()).isNotNull();
    } finally {
      prepared.setup().runner().close();
    }
  }

  private Path tokenFile(String content, String mode) throws java.io.IOException {
    Path file = dir.resolve("health-token");
    java.nio.file.Files.writeString(file, content);
    java.nio.file.Files.setPosixFilePermissions(
        file, java.nio.file.attribute.PosixFilePermissions.fromString(mode));
    return file;
  }

  @Test
  void aHealthTokenVariableStopsTheStart() {
    key();
    env.put("HEALTH_TOKEN", "test-health-token");
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err)
        .contains("HEALTH_TOKEN_IN_ENVIRONMENT")
        .contains("HEALTH_TOKEN_FILE")
        .doesNotContain("test-health-token");
  }

  @Test
  void publishingIsOffByDefaultAndConfiguredByTheOptions() throws Exception {
    key();
    assertThat(serve("serve", "--checks-runner", "local").prepare().setup().publish()).isNull();
    String token = tokenFile("t\n", "rw-------").toString();
    var publish =
        serve(
                "serve",
                "--checks-runner",
                "local",
                "--ofc",
                "https://ofc.example/",
                "--token-file",
                token,
                "--ofc-parallelism",
                "5")
            .prepare()
            .setup()
            .publish();
    assertThat(publish).isNotNull();
    assertThat(publish.baseUrl()).hasToString("https://ofc.example/");
    assertThat(publish.retryFor()).isEqualTo(java.time.Duration.ofHours(24));
    assertThat(publish.parallelism()).isEqualTo(5);
    assertThat(logged("publish.evidence_url_mismatch")).isFalse();

    env.put("OFE_EVIDENCE_BASE_URL", "https://files.example/evidence/");
    serve(
            "serve",
            "--checks-runner",
            "local",
            "--ofc",
            "https://ofc.example/",
            "--token-file",
            token)
        .prepare();
    assertThat(logged("publish.evidence_url_mismatch")).isTrue();
  }

  @Test
  void anOfcTokenVariableStopsTheStart() {
    key();
    env.put("OFE_OFC_PUBLISH_TOKEN", "test-ofc-token");
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err)
        .contains("OFC_TOKEN_IN_ENVIRONMENT")
        .contains("OFE_OFC_TOKEN_FILE")
        .doesNotContain("test-ofc-token");
  }

  @Test
  void invalidPublishingSettingsStopTheStart() throws Exception {
    key();
    assertThat(run("serve", "--checks-runner", "local", "--ofc", "http://ofc.example/"))
        .isEqualTo(2);
    assertThat(err).contains("INVALID_OFC_BASE_URL");
    assertThat(run("serve", "--checks-runner", "local", "--ofc", "https://ofc.example/"))
        .isEqualTo(2);
    assertThat(err).contains("OFC_TOKEN_FILE_INVALID");
    String token = tokenFile("t\n", "rw-------").toString();
    assertThat(
            run(
                "serve",
                "--checks-runner",
                "local",
                "--ofc",
                "https://ofc.example/",
                "--token-file",
                token,
                "--retry-for",
                "soon"))
        .isEqualTo(2);
    assertThat(err).contains("INVALID_DURATION");
    assertThat(
            run(
                "serve",
                "--checks-runner",
                "local",
                "--ofc",
                "https://ofc.example/",
                "--token-file",
                token,
                "--ofc-parallelism",
                "0"))
        .isEqualTo(2);
    assertThat(err).contains("ofc.parallelism");
  }

  @Test
  void aHealthTokenFileReadableByOthersStopsTheStart() throws Exception {
    key();
    env.put("HEALTH_TOKEN_FILE", tokenFile("test-health-token\n", "rw-r--r--").toString());
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err).contains("KEY_FILE_PERMISSIONS").doesNotContain("test-health-token");
  }

  @Test
  void theHealthTokenIsReadOnceFromItsFileAndHealthAcceptsIt() throws Exception {
    key();
    env.put("GIT_COMMIT", "0123abc");
    env.put("APP_VERSION", "9.8.7");
    Path file = tokenFile("  test-health-token \n", "rw-------");
    ServeCommand.Prepared prepared =
        serve("serve", "--checks-runner", "local", "--health-token-file", file.toString())
            .prepare();
    assertThat(prepared.setup().health().token()).isEqualTo("test-health-token");
    assertThat(prepared.setup().health().toString()).doesNotContain("test-health-token");
    assertThat(logged("health.token_loaded")).isTrue();
    java.nio.file.Files.writeString(file, "changed"); // read once: a later change has no effect

    try (OfeServer server = OfeServer.start(prepared.config(), prepared.setup())) {
      HttpResponse<String> health =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + server.port() + "/health"))
                      .header("Authorization", "Bearer test-health-token")
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(health.statusCode()).isEqualTo(200);
      assertThat(health.body())
          .contains("\"commit\":\"0123abc\"")
          .contains("\"version\":\"9.8.7\"")
          .contains("\"signing-key\":{\"status\":\"up\"")
          .doesNotContain("test-health-token");
    }
    assertThat(logs.list.stream().map(e -> e.getFormattedMessage() + " " + e.getKeyValuePairs()))
        .noneMatch(m -> m.contains("test-health-token"));
  }

  @Test
  void anEmptyOrMissingHealthTokenConfigurationStartsWithoutAToken() throws Exception {
    key();
    ServeCommand.Prepared none = serve("serve", "--checks-runner", "local").prepare();
    assertThat(none.setup().health().token()).isNull();
    assertThat(logged("health.no_token")).isTrue();

    env.put("HEALTH_TOKEN_FILE", tokenFile(" \n", "rw-------").toString());
    ServeCommand.Prepared empty = serve("serve", "--checks-runner", "local").prepare();
    assertThat(empty.setup().health().token()).isNull();
    assertThat(logged("health.empty_token")).isTrue();
  }

  @Test
  void aManagementPortInUseStopsTheStartWithExitCode2() throws Exception {
    // PROJ-15 EC-4
    key();
    try (java.net.ServerSocket taken =
        new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      env.put("OFE_METRICS_ENABLED", "true");
      env.put("OFE_METRICS_PORT", Integer.toString(taken.getLocalPort()));
      assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
      assertThat(err)
          .contains("INVALID_CONFIG")
          .contains("metrics.port")
          .contains(Integer.toString(taken.getLocalPort()));
    }
    env.put("OFE_METRICS_ENABLED", "maybe");
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err).contains("metrics.enabled must be true or false");
  }

  @Test
  void refusesToStartWithoutASigningKey() {
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err).contains("INVALID_CONFIG").contains("signing key is required");
    env.remove("OFE_ISSUER");
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err).contains("ISSUER_MISSING");
  }

  @Test
  void refusesANonLoopbackBindWithoutAGateway() {
    key();
    assertThat(run("serve", "--checks-runner", "local", "--bind", "0.0.0.0")).isEqualTo(2);
    assertThat(err).contains("BIND_NOT_ALLOWED");
  }

  @Test
  void refusesAnIssuerPathThatCollidesWithTheApi() {
    env.put("OFE_ISSUER", "https://ofe.example.org/v1");
    key();
    assertThat(
            run(
                "serve",
                "--checks-runner",
                "local",
                "--public-base-url",
                "https://ofe.example.org/"))
        .isEqualTo(2);
    assertThat(err).contains("PATH_COLLISION");
  }

  @Test
  void withoutAGatewayItServesOnLoopbackAndSaysWhy() throws Exception {
    key();
    ServeCommand.Prepared prepared = serve("serve", "--checks-runner", "local").prepare();

    assertThat(prepared.config().host()).isEqualTo("127.0.0.1");
    assertThat(prepared.setup().settings().gateway()).isNull();
    assertThat(prepared.setup().paths()).isEqualTo(new ServicePaths(null, null));
    assertThat(prepared.setup().issuerJwks()).contains("\"keys\"").doesNotContain("\"d\"");
    assertThat(logged("checks.local")).isTrue();
    assertThat(logged("service.loopback_only")).isTrue();
    assertThat(logged("jwks.external")).isTrue();

    try (OfeServer server = OfeServer.start(prepared.config(), prepared.setup())) {
      HttpResponse<String> jobs =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + server.port() + "/v1/jobs"))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(jobs.statusCode()).isEqualTo(200);
    }
  }

  @Test
  void withAGatewayItServesTheJwksAtTheIssuerPath() {
    key();
    env.put("OFE_GATEWAY_ISSUER", "https://gateway.example.org");
    env.put("OFE_GATEWAY_AUDIENCE", "https://ofe.example.org");
    env.put("OFE_GATEWAY_JWKS_URL", "https://gateway.example.org/jwks");
    env.put("OFE_EVIDENCE_BASE_URL", "https://cdn.example.org/evidence/");
    ServeCommand.Prepared prepared =
        serve(
                "serve",
                "--checks-runner",
                "local",
                "--public-base-url",
                "https://ofe.example.org/",
                "--gateway-role-claim",
                "groups",
                "--gateway-role-value",
                "assessors",
                "--job-queue-size",
                "7",
                "--job-workers",
                "3",
                "--jobs-per-subject",
                "4",
                "--job-retention",
                "PT1H",
                "--shutdown-grace-period",
                "PT5S")
            .prepare();

    assertThat(prepared.config().host()).isEqualTo("0.0.0.0");
    assertThat(prepared.setup().paths()).isEqualTo(new ServicePaths("/issuer", null));
    assertThat(prepared.setup().settings().gateway().roleClaim()).isEqualTo("groups");
    assertThat(prepared.setup().settings().jobQueueSize()).isEqualTo(7);
    assertThat(logged("service.loopback_only")).isFalse();
    assertThat(logged("jwks.external")).isFalse();
    assertThat(logged("evidence.external")).isTrue();
  }

  @Test
  void theGatewayCaFileIsAnOptionAndAnInvalidOneStopsTheStart() throws Exception {
    // PROJ-28 AC-1, AC-9
    key();
    assertThat(run("serve", "--help")).isZero();
    assertThat(serve("serve").spec.commandLine().getUsageMessage())
        .contains("--gateway-ca-file=<file>");
    env.put("OFE_GATEWAY_ISSUER", "https://gateway.example.org");
    env.put("OFE_GATEWAY_AUDIENCE", "https://ofe.example.org");
    env.put("OFE_GATEWAY_JWKS_URL", "https://gateway.example.org/jwks");
    env.put("OFE_GATEWAY_CA_FILE", dir.resolve("missing.pem").toString());
    String ca = org.openfitnessframework.off.engine.download.TestTls.get().caPem().toString();
    ServeCommand.Prepared prepared =
        serve(
                "serve",
                "--checks-runner",
                "local",
                "--public-base-url",
                "https://ofe.example.org/",
                "--gateway-ca-file",
                ca)
            .prepare();
    assertThat(prepared.setup().settings().gateway().caCertificates()).hasSize(1);

    // reported together with the missing publicBaseUrl
    assertThat(run("serve", "--checks-runner", "local")).isEqualTo(2);
    assertThat(err)
        .contains("INVALID_CONFIG")
        .contains("OFE_GATEWAY_CA_FILE")
        .contains("does not exist")
        .contains("publicBaseUrl");
  }

  private String pluginEntry() throws java.io.IOException {
    try {
      return "sha-256:"
          + java.util.HexFormat.of()
              .formatHex(
                  java.security.MessageDigest.getInstance("SHA-256")
                      .digest(
                          java.nio.file.Files.readAllBytes(
                              dir.resolve("plugins").resolve("topology.jar"))));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private String fields(String event) {
    return logs.list.stream()
        .filter(e -> e.getFormattedMessage().startsWith(event))
        .map(e -> String.valueOf(e.getKeyValuePairs()))
        .reduce("", String::concat);
  }

  private long count(String event) {
    return logs.list.stream().filter(e -> e.getFormattedMessage().startsWith(event)).count();
  }

  @Test
  void pluginsWithoutAllowlistWarnOnce() throws Exception {
    // PROJ-21 AC-4, AC-13
    key();
    pluginDirectory();
    ServeCommand.Prepared prepared = serve("serve").prepare();
    try {
      assertThat(count("checks.allowlist_missing")).isEqualTo(1);
      assertThat(fields("checks.allowlist_missing")).contains("jars=\"1\"");
      assertThat(fields("checks.loaded")).doesNotContain("allowlistEntries");
      assertThat(logged("checks.allowlist_unused")).isFalse();
    } finally {
      prepared.setup().runner().close();
    }
  }

  @Test
  void noAllowlistWarningWithoutPluginJars() {
    // PROJ-21 AC-4
    key();
    ServeCommand.Prepared prepared = serve("serve").prepare();
    try {
      assertThat(logged("checks.allowlist_missing")).isFalse();
    } finally {
      prepared.setup().runner().close();
    }
  }

  @Test
  void anAllowlistThatListsTheJarIsCountedAndUnusedEntriesWarn() throws Exception {
    // PROJ-21 AC-4, AC-8, AC-13
    key();
    pluginDirectory();
    String unused = "sha-256:" + "d".repeat(64);
    env.put("OFE_PLUGIN_ALLOWLIST", pluginEntry() + "," + unused);
    ServeCommand.Prepared prepared = serve("serve").prepare();
    try {
      assertThat(logged("checks.allowlist_missing")).isFalse();
      assertThat(fields("checks.loaded")).contains("allowlistEntries=\"2\"");
      assertThat(count("checks.allowlist_unused")).isEqualTo(1);
      assertThat(fields("checks.allowlist_unused")).contains(unused).doesNotContain(pluginEntry());
    } finally {
      prepared.setup().runner().close();
    }
  }

  @Test
  void anUnlistedJarStopsServe() throws Exception {
    // PROJ-21 AC-5
    key();
    pluginDirectory();
    String entry = pluginEntry();
    env.put("OFE_PLUGIN_ALLOWLIST", "sha-256:" + "d".repeat(64));
    assertThat(run("serve")).isEqualTo(2);
    assertThat(err).contains("PLUGIN_NOT_ALLOWED").contains("topology.jar").contains(entry);
  }
}
