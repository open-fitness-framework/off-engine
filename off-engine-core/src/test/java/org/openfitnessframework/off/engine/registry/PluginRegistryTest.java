package org.openfitnessframework.off.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestManifests;

/**
 * PROJ-19: plug-in JARs join the registry from their manifests; without loaded classes no plug-in
 * code runs (AC-5), with loaded classes they must match (AC-7), definition documents come from the
 * manifest paths (AC-4), and the JAR bytes are part of the registry digest (AC-9).
 */
class PluginRegistryTest {

  private static final Definition A = TestDefinitions.test("https://example.org/pdef/a");
  private static final Definition B = TestDefinitions.test("https://example.org/pdef/b");
  private static final AtomicInteger COUNTER = new AtomicInteger();

  @TempDir Path temp;

  /** A unique prefix for the system properties a test plug-in sets as markers. */
  private final String prefix = "ofe.test.mark." + COUNTER.incrementAndGet() + ".";

  private String markBody() {
    return "System.setProperty(\"" + prefix + "\" + what, \"1\");";
  }

  private Set<String> marks() {
    Set<String> marks = new java.util.TreeSet<>();
    System.getProperties()
        .stringPropertyNames()
        .forEach(name -> {
          if (name.startsWith(prefix)) {
            marks.add(name.substring(prefix.length()));
          }
        });
    return marks;
  }

  private Path plugins() throws IOException {
    return Files.createDirectories(temp.resolve("plugins"));
  }

  /** A JAR with one check of {@code d}; the manifest is written as given. */
  private Path jar(
      Path dir,
      String name,
      String className,
      String checkId,
      String version,
      Definition d,
      @Nullable String pluginBody,
      byte @Nullable [] manifest,
      boolean withServiceLine)
      throws IOException {
    String resource = "defs/" + name + ".json";
    return TestJars.jar(
        dir,
        name,
        Map.of(
            className,
            TestJars.checkSource(
                className, checkId, version, d.ref(), resource, pluginBody, markBody())),
        Map.of(resource, d.bytes()),
        withServiceLine ? List.of(className) : List.of(),
        manifest);
  }

  private static byte[] manifest(
      String checkId, String version, Definition d, String path, boolean plugin) {
    return TestManifests.manifest(
        List.of(
            new TestManifests.Entry(
                checkId, version, List.of(new TestManifests.Def(d.ref(), path, plugin)))));
  }

  /** A matching JAR: one check of A, with a DefinitionPlugin when {@code plugin}. */
  private Path matching(Path dir, String name, boolean plugin) throws IOException {
    return jar(
        dir,
        name,
        "org.example.m" + COUNTER.incrementAndGet() + ".Probe",
        "https://example.org/checks/m",
        "1.0.0",
        A,
        plugin ? "return List.of();" : null,
        manifest("https://example.org/checks/m", "1.0.0", A, "defs/" + name + ".json", plugin),
        true);
  }

  private static CheckRegistry ok(Checked<CheckRegistry> checked) {
    assertThat(checked.problems()).isEmpty();
    return checked.value();
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  private static Checked<CheckRegistry> load(Path dir, PluginLoading loading) {
    return CheckRegistry.load(List.of(), dir, List.of(), Set.of(), loading);
  }

  @Test
  void manifestOnlyRunsNoPluginCode() throws IOException {
    // AC-5: no class loader, no static initialiser, constructor or method of the plug-in
    Path dir = plugins();
    matching(dir, "p.jar", true);
    CheckRegistry registry = ok(load(dir, PluginLoading.MANIFEST_ONLY));
    assertThat(marks()).isEmpty();
    RegisteredCheck check = registry.checks().get(0);
    assertThat(check.id()).isEqualTo("https://example.org/checks/m");
    assertThat(check.version()).isEqualTo("1.0.0");
    assertThat(check.source()).isEqualTo(CheckSource.plugin("p.jar"));
    assertThat(registry.definition(A.ref())).contains(A.definition());
    assertThat(registry.runsPluginCode()).isFalse();
    assertThat(registry.remoteDefinitionPlugins()).containsExactly(A.ref());
    assertThat(registry.definitionsWithPlugins().find(A.ref()).orElseThrow().isGenericOnly())
        .isTrue();
    assertThat(registry.jarDigest(check)).isPresent();
    assertThat(marks()).isEmpty();
  }

  @Test
  void loadingClassesNeverUsesOpenDefinition() throws IOException {
    // AC-4: the definition comes from the manifest path; openDefinition is never called
    Path dir = plugins();
    matching(dir, "p.jar", true);
    CheckRegistry registry = ok(load(dir, PluginLoading.LOAD_CLASSES));
    assertThat(marks()).contains("static", "constructor", "id", "definitionPlugin");
    assertThat(marks()).doesNotContain("openDefinition", "execute", "checkRecord");
    assertThat(registry.runsPluginCode()).isTrue();
    assertThat(registry.remoteDefinitionPlugins()).isEmpty();
    assertThat(registry.definitionsWithPlugins().find(A.ref()).orElseThrow().isGenericOnly())
        .isFalse();
  }

  @Test
  void bothWaysGiveTheSameDigestAndItIsStable() throws IOException {
    // AC-9, AC-16, EC-6
    Path dir = plugins();
    matching(dir, "p.jar", true);
    Digest manifestOnly = ok(load(dir, PluginLoading.MANIFEST_ONLY)).digest();
    assertThat(ok(load(dir, PluginLoading.LOAD_CLASSES)).digest()).isEqualTo(manifestOnly);
    assertThat(ok(load(dir, PluginLoading.MANIFEST_ONLY)).digest()).isEqualTo(manifestOnly);
  }

  @Test
  void sameManifestOtherBytesGivesAnotherDigest() throws IOException {
    // AC-9: two JARs with the same manifest but different bytes
    Path one = Files.createDirectories(temp.resolve("one"));
    Path two = Files.createDirectories(temp.resolve("two"));
    byte[] manifest =
        manifest("https://example.org/checks/same", "1.0.0", A, "defs/x.jar.json", false);
    jar(
        one,
        "x.jar",
        "org.example.s1.Probe",
        "https://example.org/checks/same",
        "1.0.0",
        A,
        null,
        manifest,
        true);
    jar(
        two,
        "x.jar",
        "org.example.s2.Probe",
        "https://example.org/checks/same",
        "1.0.0",
        A,
        null,
        manifest,
        true);
    CheckRegistry first = ok(load(one, PluginLoading.MANIFEST_ONLY));
    CheckRegistry second = ok(load(two, PluginLoading.MANIFEST_ONLY));
    assertThat(first.checks().get(0).id()).isEqualTo(second.checks().get(0).id());
    assertThat(first.digest()).isNotEqualTo(second.digest());
    assertThat(first.pluginJars().get(0).sha256())
        .isNotEqualTo(second.pluginJars().get(0).sha256());
  }

  @Test
  void aJarWithoutManifestIsRefusedInEveryMode() throws IOException {
    // AC-3
    Path dir = plugins();
    jar(
        dir,
        "bare.jar",
        "org.example.b.Probe",
        "https://example.org/checks/b",
        "1",
        A,
        null,
        null,
        true);
    for (PluginLoading loading : PluginLoading.values()) {
      Checked<CheckRegistry> checked = load(dir, loading);
      assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_INVALID);
      assertThat(checked.problems().get(0).source()).isEqualTo("plug-in bare.jar");
    }
    assertThat(marks()).isEmpty();
  }

  @Test
  void definitionsAreVerifiedFromTheManifestPaths() throws IOException {
    // AC-4: missing entry, other bytes
    Path missing = Files.createDirectories(temp.resolve("missing"));
    jar(
        missing,
        "m.jar",
        "org.example.d1.Probe",
        "https://example.org/checks/d",
        "1",
        A,
        null,
        manifest("https://example.org/checks/d", "1", A, "defs/elsewhere.json", false),
        true);
    assertThat(codes(load(missing, PluginLoading.MANIFEST_ONLY)))
        .containsExactly(OfeCode.DEFINITION_NOT_FOUND);
    Path wrong = Files.createDirectories(temp.resolve("wrong"));
    String resource = "defs/w.jar.json";
    TestJars.jar(
        wrong,
        "w.jar",
        Map.of(),
        Map.of(resource, B.bytes()),
        List.of(),
        manifest("https://example.org/checks/d", "1", A, resource, false));
    assertThat(codes(load(wrong, PluginLoading.MANIFEST_ONLY)))
        .containsExactly(OfeCode.DEFINITION_DIGEST_MISMATCH);
  }

  @Test
  void aVersionThatDiffersFromTheManifestIsAMismatch() throws IOException {
    // AC-7
    Path dir = plugins();
    jar(
        dir,
        "v.jar",
        "org.example.v.Probe",
        "https://example.org/checks/v",
        "2.0.0",
        A,
        null,
        manifest("https://example.org/checks/v", "1.0.0", A, "defs/v.jar.json", false),
        true);
    assertThat(ok(load(dir, PluginLoading.MANIFEST_ONLY)).checks()).hasSize(1);
    Checked<CheckRegistry> checked = load(dir, PluginLoading.LOAD_CLASSES);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    Problem problem = checked.problems().get(0);
    assertThat(problem.source()).contains("plug-in v.jar").contains("org.example.v.Probe");
    assertThat(problem.message()).contains("version 2.0.0 instead of 1.0.0");
  }

  @Test
  void otherDefinitionsAreAMismatch() throws IOException {
    Path dir = plugins();
    String resource = "defs/d.jar.json";
    TestJars.jar(
        dir,
        "d.jar",
        Map.of(
            "org.example.dd.Probe",
            TestJars.checkSource(
                "org.example.dd.Probe",
                "https://example.org/checks/dd",
                "1",
                B.ref(),
                resource,
                null,
                markBody())),
        Map.of(resource, A.bytes()),
        List.of("org.example.dd.Probe"),
        manifest("https://example.org/checks/dd", "1", A, resource, false));
    Checked<CheckRegistry> checked = load(dir, PluginLoading.LOAD_CLASSES);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    assertThat(checked.problems().get(0).message()).contains("definitions not in the manifest");
  }

  @Test
  void aDefinitionPluginTheManifestDoesNotDeclareIsAMismatch() throws IOException {
    // EC-3, both ways
    Path declaredButMissing = Files.createDirectories(temp.resolve("a"));
    jar(
        declaredButMissing,
        "a.jar",
        "org.example.e1.Probe",
        "https://example.org/checks/e",
        "1",
        A,
        null,
        manifest("https://example.org/checks/e", "1", A, "defs/a.jar.json", true),
        true);
    Checked<CheckRegistry> first = load(declaredButMissing, PluginLoading.LOAD_CLASSES);
    assertThat(codes(first)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    assertThat(first.problems().get(0).message()).contains("has no DefinitionPlugin");
    Path suppliedButUndeclared = Files.createDirectories(temp.resolve("b"));
    jar(
        suppliedButUndeclared,
        "b.jar",
        "org.example.e2.Probe",
        "https://example.org/checks/e",
        "1",
        A,
        "return List.of();",
        manifest("https://example.org/checks/e", "1", A, "defs/b.jar.json", false),
        true);
    Checked<CheckRegistry> second = load(suppliedButUndeclared, PluginLoading.LOAD_CLASSES);
    assertThat(codes(second)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    assertThat(second.problems().get(0).message()).contains("has a DefinitionPlugin");
  }

  @Test
  void aManifestEntryWithoutAClassIsAMismatch() throws IOException {
    // EC-11: a manifest but no service file
    Path dir = plugins();
    jar(
        dir,
        "n.jar",
        "org.example.n.Probe",
        "https://example.org/checks/n",
        "1",
        A,
        null,
        manifest("https://example.org/checks/n", "1", A, "defs/n.jar.json", false),
        false);
    Checked<CheckRegistry> checked = load(dir, PluginLoading.LOAD_CLASSES);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    assertThat(checked.problems().get(0).source()).contains("manifest entry");
  }

  @Test
  void aClassWithoutAManifestEntryIsAMismatch() throws IOException {
    Path dir = plugins();
    String resource = "defs/c.jar.json";
    Map<String, String> sources = new LinkedHashMap<>();
    sources.put(
        "org.example.c.One",
        TestJars.checkSource(
            "org.example.c.One",
            "https://example.org/checks/one",
            "1",
            A.ref(),
            resource,
            null,
            markBody()));
    sources.put(
        "org.example.c.Two",
        TestJars.checkSource(
            "org.example.c.Two",
            "https://example.org/checks/two",
            "1",
            B.ref(),
            resource,
            null,
            markBody()));
    TestJars.jar(
        dir,
        "c.jar",
        sources,
        Map.of(resource, A.bytes()),
        List.of("org.example.c.One", "org.example.c.Two"),
        manifest("https://example.org/checks/one", "1", A, resource, false));
    Checked<CheckRegistry> checked = load(dir, PluginLoading.LOAD_CLASSES);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_MISMATCH);
    assertThat(checked.problems().get(0).message()).contains("no entry in the plug-in manifest");
  }

  @Test
  void duplicatesAcrossJarsAreFoundFromTheManifests() throws IOException {
    // EC-4
    Path dir = plugins();
    matching(dir, "a.jar", false);
    matching(dir, "b.jar", false);
    Checked<CheckRegistry> checked = load(dir, PluginLoading.MANIFEST_ONLY);
    assertThat(codes(checked)).contains(OfeCode.DUPLICATE_CHECK);
    assertThat(marks()).isEmpty();
  }

  @Test
  void checksDisableAppliesToManifestEntries() throws IOException {
    // EC-5
    Path dir = plugins();
    matching(dir, "p.jar", true);
    CheckRegistry registry =
        ok(
            CheckRegistry.load(
                List.of(),
                dir,
                List.of(),
                Set.of("https://example.org/checks/m"),
                PluginLoading.MANIFEST_ONLY));
    assertThat(registry.checks()).isEmpty();
    assertThat(registry.remoteDefinitionPlugins()).isEmpty();
    assertThat(
            codes(
                CheckRegistry.load(
                    List.of(),
                    dir,
                    List.of(),
                    Set.of("urn:test:nothing"),
                    PluginLoading.MANIFEST_ONLY)))
        .containsExactly(OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION);
  }

  @Test
  void aManifestEntryWithoutDefinitionPluginIsNotRemote() throws IOException {
    // EC-12
    Path dir = plugins();
    matching(dir, "p.jar", false);
    assertThat(ok(load(dir, PluginLoading.MANIFEST_ONLY)).remoteDefinitionPlugins()).isEmpty();
  }

  @Test
  void theJarIsDescribedWithItsDigest() throws IOException {
    Path dir = plugins();
    Path jar = matching(dir, "p.jar", false);
    PluginJar described = ok(load(dir, PluginLoading.MANIFEST_ONLY)).pluginJars().get(0);
    byte[] bytes = Files.readAllBytes(jar);
    String hex = org.openfitnessframework.off.core.canon.Digests.sha256(bytes).value();
    assertThat(described.describe()).isEqualTo("p.jar sha-256:" + hex);
    assertThat(described.checkIds()).containsExactly("https://example.org/checks/m");
    List<String> lines = new ArrayList<>();
    lines.add(new String(bytes, 0, 2, StandardCharsets.ISO_8859_1));
    assertThat(lines).containsExactly("PK");
  }
}
