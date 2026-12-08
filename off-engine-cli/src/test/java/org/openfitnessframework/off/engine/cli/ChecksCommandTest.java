package org.openfitnessframework.off.engine.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.checks.OfeDefinitions;
import org.openfitnessframework.off.engine.testchecks.ArtifactReaderChecks;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck;
import org.openfitnessframework.off.engine.testchecks.TestManifests;
import picocli.CommandLine;

class ChecksCommandTest {

  private static final String EMPTY_DIGEST =
      "eb974a7f5ec1b337afeb736d5f5f55eb466edf8c0efbe67fec328b9db844faf1";
  private static final Definition D = TestDefinitions.test("https://example.org/def/topology");

  @TempDir Path temp;

  private final Map<String, String> env = new HashMap<>();
  private final StringWriter out = new StringWriter();
  private final StringWriter err = new StringWriter();

  private int run(String... args) {
    CommandLine cli = Ofe.commandLine(new Ofe(env, Clock.systemUTC(), new SecureRandom()));
    cli.setOut(new PrintWriter(out, true));
    cli.setErr(new PrintWriter(err, true));
    return cli.execute(args);
  }

  private Path pluginDirectory() throws IOException {
    Path plugins = Files.createDirectories(temp.resolve("plugins"));
    TestJars.pluginJar(
        plugins,
        "topology.jar",
        List.of("org.example.topo.TopologyCheck"),
        new PluginCheck(
            "org.example.topo.TopologyCheck", "https://example.org/checks/topology", D));
    return plugins;
  }

  @Test
  void listsTheBuiltInChecksAndTheRegistryDigestWithoutPlugins() {
    // PROJ-9 AC-1, AC-26: the two built-in checks with the engine's version and their definitions
    assertThat(run("checks", "list")).isZero();
    String version = OffEngineInfo.version();
    assertThat(out.toString())
        .contains("registry digest: sha-256 ")
        .doesNotContain(EMPTY_DIGEST)
        .contains("2 check(s)")
        .contains(
            "https://open-fitness-framework.org/ofe/checks/schema-conformity "
                + version
                + "  [built-in]")
        .contains(
            "https://open-fitness-framework.org/ofe/checks/attribute-completeness "
                + version
                + "  [built-in]")
        .contains(
            "  https://open-fitness-framework.org/defs/schema-conformity/1.0  sha-256 "
                + OfeDefinitions.SCHEMA_CONFORMITY.digest().value())
        .contains(
            "  https://open-fitness-framework.org/defs/attribute-completeness/1.0  sha-256 "
                + OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest().value())
        .doesNotContain("defs.example.org");
  }

  @Test
  void listsPluginChecksWithVersionDefinitionsAndSource() throws IOException {
    assertThat(run("checks", "list", "--plugin-dir", pluginDirectory().toString())).isZero();
    assertThat(out.toString())
        .contains("3 check(s)")
        .contains("https://example.org/checks/topology 2.0.0  [plug-in topology.jar sha-256:")
        .contains("  " + D.ref().id() + "  sha-256 " + D.ref().digest().value())
        .doesNotContain(EMPTY_DIGEST);
  }

  @Test
  void listsChecksAsJson() throws IOException {
    env.put("OFE_PLUGIN_DIR", pluginDirectory().toString());
    assertThat(run("checks", "list", "--json")).isZero();
    String json = out.toString().strip();
    assertThat(json)
        .startsWith("{\"checks\":[{")
        .contains("\"id\":\"https://example.org/checks/topology\"")
        .contains("\"version\":\"2.0.0\"")
        .contains("\"source\":\"plug-in\"")
        .contains("\"jar\":\"topology.jar\"")
        .contains("\"jarDigest\":{\"algorithm\":\"sha-256\",\"value\":\"")
        .contains(
            "\"definitions\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + D.ref().digest().value()
                + "\"},\"id\":\""
                + D.ref().id()
                + "\"}]")
        .contains("\"registryDigest\":{\"algorithm\":\"sha-256\",\"value\":\"");
    // the same registry gives the same digest on every run
    String first = json;
    out.getBuffer().setLength(0);
    assertThat(run("checks", "list", "--json")).isZero();
    assertThat(out.toString().strip()).isEqualTo(first);
  }

  private static final Definition V = TestDefinitions.test("https://example.org/def/verify");

  /** A JAR whose check sets a system property for each of its methods that runs. */
  private Path markedPlugin(String version, String manifestVersion, String prefix)
      throws IOException {
    Path plugins = Files.createDirectories(temp.resolve("marked"));
    String resource = "defs/v.json";
    TestJars.jar(
        plugins,
        "marked.jar",
        Map.of(
            "org.example.mk.Marked",
            TestJars.checkSource(
                "org.example.mk.Marked",
                "https://example.org/checks/marked",
                version,
                V.ref(),
                resource,
                null,
                "System.setProperty(\"" + prefix + "\" + what, \"1\");")),
        Map.of(resource, V.bytes()),
        List.of("org.example.mk.Marked"),
        TestManifests.manifest(
            List.of(
                new TestManifests.Entry(
                    "https://example.org/checks/marked",
                    manifestVersion,
                    List.of(new TestManifests.Def(V.ref(), resource, false))))));
    return plugins;
  }

  private static boolean anyMark(String prefix) {
    return System.getProperties().stringPropertyNames().stream()
        .anyMatch(n -> n.startsWith(prefix));
  }

  @Test
  void listRunsNoPluginCodeAndVerifyDoes() throws IOException {
    // PROJ-19 AC-16, AC-17
    String prefix = "ofe.cli.mark.verify.";
    Path plugins = markedPlugin("1.0.0", "1.0.0", prefix);
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString())).isZero();
    assertThat(anyMark(prefix)).isFalse();
    String listed = out.toString();
    out.getBuffer().setLength(0);
    assertThat(run("checks", "list", "--verify", "--plugin-dir", plugins.toString())).isZero();
    assertThat(anyMark(prefix)).isTrue();
    // the same registry digest either way
    assertThat(out.toString()).isEqualTo(listed);
  }

  @Test
  void verifyFindsAMismatch() throws IOException {
    String prefix = "ofe.cli.mark.mismatch.";
    Path plugins = markedPlugin("2.0.0", "1.0.0", prefix);
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString())).isZero();
    assertThat(run("checks", "list", "--verify", "--plugin-dir", plugins.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("PLUGIN_MANIFEST_MISMATCH").contains("marked.jar");
  }

  @Test
  void theHelpOfVerifySaysItRunsPluginCode() {
    assertThat(run("checks", "list", "--help")).isZero();
    assertThat(out.toString().replaceAll("\\s+", " "))
        .contains("--verify")
        .contains("RUNS PLUGIN CODE");
  }

  @Test
  void aJarWithoutManifestIsRefused() throws IOException {
    Path plugins = Files.createDirectories(temp.resolve("bare"));
    TestJars.pluginJar(
        plugins,
        "bare.jar",
        List.of("org.example.bare.Bare"),
        (byte[]) null,
        new PluginCheck("org.example.bare.Bare", "https://example.org/checks/bare", D));
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("PLUGIN_MANIFEST_INVALID").contains("bare.jar");
  }

  @Test
  void pluginManifestWritesTheSchemaOrItsRef() throws IOException {
    // PROJ-19 AC-1
    Path schema = temp.resolve("schema.json");
    assertThat(run("plugin-manifest", "--out", schema.toString())).isZero();
    assertThat(Files.readAllBytes(schema))
        .isEqualTo(org.openfitnessframework.off.engine.registry.PluginManifestFormat.v1().bytes());
    Path ref = temp.resolve("ref.json");
    assertThat(run("plugin-manifest", "--ref", "--out", ref.toString())).isZero();
    assertThat(Files.readString(ref))
        .contains("\"id\":\"https://open-fitness-framework.org/ofe/plugin-manifest/v1\"")
        .contains("\"algorithm\":\"sha-256\"");
  }

  @Test
  void missingPluginDirectoryIsAnError() {
    assertThat(run("checks", "list", "--plugin-dir", temp.resolve("missing").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("PLUGIN_LOAD_FAILED");
  }

  @Test
  void serveRefusesToStartWithAMissingPluginDirectory() {
    assertThat(run("serve", "--plugin-dir", temp.resolve("missing").toString())).isEqualTo(2);
    assertThat(err.toString()).contains("PLUGIN_LOAD_FAILED");
  }

  @Test
  void serveRefusesToStartWithInvalidCheckSettings() {
    assertThat(run("serve", "--check-timeout", "soon", "--check-parallelism", "0")).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG").contains("checkTimeout");
  }

  @Test
  void configShowIncludesTheCheckSettings() throws IOException {
    Path plugins = Files.createDirectories(temp.resolve("p"));
    assertThat(run("config", "show", "--plugin-dir", plugins.toString(), "--check-timeout", "PT1M"))
        .isZero();
    assertThat(out.toString())
        .contains("pluginDirectory = " + plugins)
        .contains("checkTimeout = PT1M")
        .contains("checkParallelism = (not set)");
  }

  // ------------------------------------------------------------------- external checks (PROJ-11)

  /** The reference external check of the repository. */
  private static final Path REFERENCE_CHECKS = Path.of("..", "checks").toAbsolutePath().normalize();

  private static final String PYTHON_ID =
      "https://open-fitness-framework.org/ofe/checks/python-attribute-completeness";
  private static final String JAVA_COMPLETENESS =
      "https://open-fitness-framework.org/ofe/checks/attribute-completeness";

  @Test
  void theReferenceCheckCollidesWithTheJavaCheckUnlessItIsDisabled() {
    assertThat(run("checks", "list", "--external-checks-dir", REFERENCE_CHECKS.toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("DUPLICATE_CHECK").contains(PYTHON_ID);
  }

  @Test
  void listsExternalChecksWithTheirDirectory() {
    assertThat(
            run(
                "checks",
                "list",
                "--external-checks-dir",
                REFERENCE_CHECKS.toString(),
                "--checks-disable",
                JAVA_COMPLETENESS))
        .isZero();
    assertThat(out.toString())
        .contains("2 check(s)")
        .contains(
            PYTHON_ID
                + " 1.0.0  [external: "
                + REFERENCE_CHECKS.resolve("python-attribute-completeness")
                + "]")
        .doesNotContain(JAVA_COMPLETENESS + " ");
  }

  @Test
  void listsExternalChecksAsJson() {
    env.put("OFE_EXTERNAL_CHECKS_DIR", REFERENCE_CHECKS.toString());
    env.put("OFE_CHECKS_DISABLE", JAVA_COMPLETENESS);
    assertThat(run("checks", "list", "--json")).isZero();
    assertThat(out.toString())
        .contains(
            "{\"definitions\":[{\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + OfeDefinitions.ATTRIBUTE_COMPLETENESS.digest().value()
                + "\"},\"id\":\"https://open-fitness-framework.org/defs/attribute-completeness/1.0\"}],"
                + "\"directory\":\""
                + REFERENCE_CHECKS.resolve("python-attribute-completeness")
                + "\",\"id\":\""
                + PYTHON_ID
                + "\",\"protocol\":\"https://open-fitness-framework.org/ofe/check-protocol/v1\","
                + "\"protocolVersion\":1,\"source\":\"external\",\"version\":\"1.0.0\"}");
  }

  // ------------------------------------------------------------------- protocol v2 (PROJ-24)

  @Test
  void listsTheProtocolVersionAndTheArtifactPointers() throws IOException {
    // AC-14
    Path ext = Files.createDirectories(temp.resolve("ext"));
    Path v2 = ArtifactReaderChecks.v2Check(ext);
    assertThat(run("checks", "list", "--external-checks-dir", ext.toString())).isZero();
    assertThat(out.toString())
        .contains(ArtifactReaderChecks.V2_ID + " 1.0.0  [external: " + v2 + "]")
        .contains(
            "  protocol v2  artifactParameters: "
                + String.join(", ", ArtifactReaderChecks.POINTERS));
    out.getBuffer().setLength(0);
    assertThat(
            run(
                "checks",
                "list",
                "--external-checks-dir",
                REFERENCE_CHECKS.toString(),
                "--checks-disable",
                JAVA_COMPLETENESS))
        .isZero();
    assertThat(out.toString()).contains("  protocol v1").doesNotContain("artifactParameters");
  }

  @Test
  void listsTheProtocolVersionAndTheArtifactPointersAsJson() throws IOException {
    // AC-14
    Path ext = Files.createDirectories(temp.resolve("ext"));
    ArtifactReaderChecks.v2Check(ext);
    assertThat(run("checks", "list", "--json", "--external-checks-dir", ext.toString())).isZero();
    StringBuilder pointers = new StringBuilder();
    for (String pointer : ArtifactReaderChecks.POINTERS) {
      pointers.append(pointers.isEmpty() ? "" : ",").append('"').append(pointer).append('"');
    }
    assertThat(out.toString())
        .contains("{\"artifactParameters\":[" + pointers + "],\"definitions\":")
        .contains(
            "\"id\":\""
                + ArtifactReaderChecks.V2_ID
                + "\",\"protocol\":\"https://open-fitness-framework.org/ofe/check-protocol/v2\","
                + "\"protocolVersion\":2,\"source\":\"external\"");
  }

  @Test
  void anUnknownDisabledCheckFailsStartup() {
    assertThat(run("checks", "list", "--checks-disable", "https://example.org/checks/none"))
        .isEqualTo(2);
    assertThat(err.toString()).contains("UNKNOWN_CHECK_IN_CONFIGURATION");
  }

  @Test
  void anInvalidDeclarationFailsStartupNamingTheDirectory() throws IOException {
    Path broken = Files.createDirectories(temp.resolve("ext/broken"));
    Files.writeString(broken.resolve("check.json"), "{}");
    assertThat(run("checks", "list", "--external-checks-dir", temp.resolve("ext").toString()))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_DECLARATION").contains(broken.toString());
  }

  private static String entry(Path jar) throws IOException {
    try {
      return "sha-256:"
          + java.util.HexFormat.of()
              .formatHex(
                  java.security.MessageDigest.getInstance("SHA-256")
                      .digest(Files.readAllBytes(jar)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final String OTHER = "sha-256:" + "e".repeat(64);

  @Test
  void listShowsEachJarWithItsEntryAndStatusAndNeverFailsBecauseOfTheAllowlist()
      throws IOException {
    // PROJ-21 AC-9
    Path plugins = pluginDirectory();
    String entry = entry(plugins.resolve("topology.jar"));
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString())).isZero();
    assertThat(out.toString())
        .contains("1 plug-in JAR(s)")
        .contains("topology.jar  " + entry + "  no allowlist");
    out.getBuffer().setLength(0);
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString(), "--plugin-allow", entry))
        .isZero();
    assertThat(out.toString()).contains("topology.jar  " + entry + "  allowed");
    out.getBuffer().setLength(0);
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString(), "--plugin-allow", OTHER))
        .isZero();
    assertThat(out.toString())
        .contains("topology.jar  " + entry + "  not allowed")
        .contains("https://example.org/checks/topology 2.0.0");
    out.getBuffer().setLength(0);
    env.put("OFE_PLUGIN_ALLOWLIST", OTHER);
    assertThat(run("checks", "list", "--json", "--plugin-dir", plugins.toString())).isZero();
    assertThat(out.toString())
        .contains(
            "\"pluginJars\":[{\"entry\":\""
                + entry
                + "\",\"file\":\"topology.jar\",\"status\":\"not allowed\"}]");
  }

  @Test
  void anAllowlistThatListsEveryJarGivesTheSameListApartFromTheStatus() throws IOException {
    // PROJ-21 AC-6, AC-7
    Path plugins = pluginDirectory();
    String entry = entry(plugins.resolve("topology.jar"));
    assertThat(run("checks", "list", "--verify", "--plugin-dir", plugins.toString())).isZero();
    String without = out.toString();
    out.getBuffer().setLength(0);
    assertThat(
            run(
                "checks",
                "list",
                "--verify",
                "--plugin-dir",
                plugins.toString(),
                "--plugin-allow",
                entry))
        .isZero();
    assertThat(out.toString().replace("  allowed", "  no allowlist")).isEqualTo(without);
  }

  @Test
  void verifyRefusesEveryUnlistedJarAndLoadsNoClass() throws IOException {
    // PROJ-21 AC-10, AC-5
    String prefix = "ofe.cli.mark.allow.";
    Path plugins = markedPlugin("1.0.0", "1.0.0", prefix);
    String entry = entry(plugins.resolve("marked.jar"));
    assertThat(
            run(
                "checks",
                "list",
                "--verify",
                "--plugin-dir",
                plugins.toString(),
                "--plugin-allow",
                OTHER))
        .isEqualTo(2);
    assertThat(err.toString())
        .contains("PLUGIN_NOT_ALLOWED")
        .contains("marked.jar")
        .contains(entry);
    assertThat(anyMark(prefix)).isFalse();
    // listed: it loads
    assertThat(
            run(
                "checks",
                "list",
                "--verify",
                "--plugin-dir",
                plugins.toString(),
                "--plugin-allow",
                entry,
                "--plugin-allow",
                entry))
        .isZero();
    assertThat(anyMark(prefix)).isTrue();
  }

  @Test
  void anEmptyOrInvalidAllowlistIsAConfigurationError() throws IOException {
    // PROJ-21 AC-1, AC-2, EC-1
    Path plugins = pluginDirectory();
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString(), "--plugin-allow", ""))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG").contains("--plugin-allow");
    err.getBuffer().setLength(0);
    assertThat(
            run(
                "checks",
                "list",
                "--plugin-dir",
                plugins.toString(),
                "--plugin-allow",
                "SHA-256:" + "A".repeat(64)))
        .isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG").contains("SHA-256:" + "A".repeat(64));
    err.getBuffer().setLength(0);
    env.put("OFE_PLUGIN_ALLOWLIST", " , ");
    assertThat(run("checks", "list", "--plugin-dir", plugins.toString())).isEqualTo(2);
    assertThat(err.toString()).contains("INVALID_CONFIG").contains("OFE_PLUGIN_ALLOWLIST");
  }
}
