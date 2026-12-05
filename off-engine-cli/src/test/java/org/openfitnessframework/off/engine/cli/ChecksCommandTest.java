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
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck;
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
        .contains("https://example.org/checks/topology 2.0.0  [plug-in topology.jar]")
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
}
