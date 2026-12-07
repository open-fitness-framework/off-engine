package org.openfitnessframework.off.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.registry.internal.ManifestCheck;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestJars.PluginCheck;

class CheckRegistryTest {

  private static final Definition A = TestDefinitions.test("https://example.org/def/a");
  private static final Definition B = TestDefinitions.measurement("https://example.org/def/b");
  private static final Definition C = TestDefinitions.test("https://example.org/def/c");

  @TempDir Path temp;

  private static TestCheck check(String id, String version, Definition... ds) {
    return new TestCheck(id, version, c -> CheckResult.test(Outcome.PASSED), ds);
  }

  private static CheckRegistry ok(Checked<CheckRegistry> checked) {
    assertThat(checked.problems()).isEmpty();
    return checked.value();
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  private Path pluginDir() throws IOException {
    return Files.createDirectories(temp.resolve("plugins"));
  }

  @Test
  void holdsBuiltInChecksAndMatchesOnlyExactRefs() {
    CheckRegistry registry = ok(CheckRegistry.load(List.of(check("urn:test:x", "1", A, B)), null));
    assertThat(registry.checks()).hasSize(1);
    RegisteredCheck x = registry.checks().get(0);
    assertThat(x.id()).isEqualTo("urn:test:x");
    assertThat(x.source()).isEqualTo(CheckSource.BUILT_IN);
    assertThat(x.source().isBuiltIn()).isTrue();
    assertThat(x.source()).hasToString("built-in");
    assertThat(x.describe()).isEqualTo("urn:test:x 1 (built-in)");
    assertThat(x.definitions()).containsExactly(A.ref(), B.ref());
    assertThat(registry.find(A.ref())).contains(x);
    assertThat(registry.definition(B.ref())).contains(B.definition());
    // AC-7: same id, another digest → no check
    ArtifactRef otherDigest = new ArtifactRef(A.ref().id(), Digests.sha256(new byte[] {1}));
    assertThat(registry.find(otherDigest)).isEmpty();
    assertThat(registry.definition(otherDigest)).isEmpty();
    assertThat(registry.find(C.ref())).isEmpty();
    assertThat(registry.genericDefinitions().supported()).hasSize(2);
    assertThat(registry.genericDefinitions().supported()).allMatch(d -> d.isGenericOnly());
  }

  @Test
  void keepsTheDefinitionPluginOfACheckForTheFinalReport() {
    DefinitionPlugin plugin = new NoProblems(A.ref());
    TestCheck withPlugin =
        new TestCheck("urn:test:p", "1", c -> CheckResult.test(Outcome.PASSED), plugin, A);
    CheckRegistry registry = ok(CheckRegistry.load(List.of(withPlugin), null));
    assertThat(registry.definitionsWithPlugins().find(A.ref()).orElseThrow().plugin())
        .contains(plugin);
    assertThat(registry.genericDefinitions().find(A.ref()).orElseThrow().isGenericOnly()).isTrue();
  }

  @Test
  void refusesAPluginForAnotherDefinition() {
    TestCheck mismatch = new TestCheck("urn:test:p", "1", c -> null, new NoProblems(C.ref()), A);
    assertThat(codes(CheckRegistry.load(List.of(mismatch), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
  }

  @Test
  void refusesADefinitionThatDoesNotMatchItsDigest() {
    Map<ArtifactRef, byte[]> docs = Map.of(A.ref(), C.bytes());
    Checked<CheckRegistry> checked =
        CheckRegistry.load(List.of(new TestCheck("urn:test:bad", docs)), null);
    assertThat(codes(checked)).containsExactly(OfeCode.DEFINITION_DIGEST_MISMATCH);
    assertThat(checked.problems().get(0).source()).contains("bad");
    assertThat(checked.problems().get(0).message()).contains(A.ref().id());
  }

  @Test
  void refusesAMissingDefinition() {
    Map<ArtifactRef, byte[]> docs = new HashMap<>();
    docs.put(A.ref(), null);
    Checked<CheckRegistry> checked =
        CheckRegistry.load(List.of(new TestCheck("urn:test:gone", docs)), null);
    assertThat(codes(checked)).containsExactly(OfeCode.DEFINITION_NOT_FOUND);
    assertThat(checked.problems().get(0).message()).contains(A.ref().id());
  }

  @Test
  void refusesADefinitionThatCannotBeOpened() {
    Check throwing =
        new TestCheck("urn:test:io", Map.of(A.ref(), A.bytes())) {
          @Override
          public @Nullable InputStream openDefinition(ArtifactRef definition) {
            throw new IllegalStateException("broken");
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(throwing), null)))
        .containsExactly(OfeCode.DEFINITION_NOT_FOUND);
  }

  @Test
  void refusesBytesThatAreNotADefinition() {
    byte[] junk = "{\"no\":\"definition\"}".getBytes(StandardCharsets.UTF_8);
    ArtifactRef ref = new ArtifactRef("https://example.org/def/junk", Digests.sha256(junk));
    assertThat(
            codes(
                CheckRegistry.load(
                    List.of(new TestCheck("urn:test:junk", Map.of(ref, junk))), null)))
        .containsExactly(OfeCode.DEFINITION_INVALID);
  }

  @Test
  void refusesADefinitionWhoseIdDiffersFromTheRef() {
    ArtifactRef ref = new ArtifactRef("https://example.org/def/other", A.ref().digest());
    assertThat(
            codes(
                CheckRegistry.load(
                    List.of(new TestCheck("urn:test:id", Map.of(ref, A.bytes()))), null)))
        .containsExactly(OfeCode.DEFINITION_INVALID);
  }

  @Test
  void refusesChecksWithoutIdentityOrDefinitions() {
    assertThat(codes(CheckRegistry.load(List.of(check(" ", "1", A)), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    assertThat(codes(CheckRegistry.load(List.of(check("urn:test:x", "", A)), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    assertThat(codes(CheckRegistry.load(List.of(check("urn:test:x", "1")), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    Check nullDefinitions =
        new TestCheck("urn:test:n", "1", c -> null, A) {
          @Override
          @SuppressWarnings("NullAway")
          public Set<ArtifactRef> definitions() {
            return null;
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(nullDefinitions), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    Check nullEntry =
        new TestCheck("urn:test:n", "1", c -> null, A) {
          @Override
          public Set<ArtifactRef> definitions() {
            Set<ArtifactRef> set = new java.util.HashSet<>();
            set.add(null);
            return set;
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(nullEntry), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    Check throwingId =
        new TestCheck("urn:test:t", "1", c -> null, A) {
          @Override
          public String id() {
            throw new IllegalStateException();
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(throwingId), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    Check throwingPlugin =
        new TestCheck("urn:test:t", "1", c -> null, A) {
          @Override
          public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
            throw new IllegalStateException();
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(throwingPlugin), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
    Check nullPlugin =
        new TestCheck("urn:test:t", "1", c -> null, A) {
          @Override
          @SuppressWarnings("NullAway")
          public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef definition) {
            return null;
          }
        };
    assertThat(codes(CheckRegistry.load(List.of(nullPlugin), null)))
        .containsExactly(OfeCode.INVALID_CHECK);
  }

  @Test
  void twoChecksForOneDefinitionFailStartup() {
    Checked<CheckRegistry> checked =
        CheckRegistry.load(
            List.of(check("urn:test:first", "1", A), check("urn:test:second", "1", A, B)), null);
    assertThat(codes(checked)).containsExactly(OfeCode.DUPLICATE_CHECK);
    Problem problem = checked.problems().get(0);
    assertThat(problem.source() + problem.message())
        .contains("first 1 (built-in)")
        .contains("second 1 (built-in)");
  }

  @Test
  void twoChecksWithTheSameIdFailStartup() {
    assertThat(
            codes(
                CheckRegistry.load(
                    List.of(check("urn:test:x", "1", A), check("urn:test:x", "2", B)), null)))
        .containsExactly(OfeCode.DUPLICATE_CHECK);
  }

  @Test
  void checkIdMustBeAnAbsoluteUri() {
    Checked<CheckRegistry> checked =
        CheckRegistry.load(List.of(check("org.example.checks.topology", "1", A)), null);
    assertThat(codes(checked)).containsExactly(OfeCode.INVALID_CHECK);
    assertThat(checked.problems().get(0).source()).contains("built-in");
    assertThat(checked.problems().get(0).message())
        .contains("org.example.checks.topology")
        .contains("absolute URI");
  }

  @Test
  void pluginCheckIdMustBeAnAbsoluteUriAndNamesTheJar() throws IOException {
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "free-text.jar",
        List.of("org.example.f.FreeText"),
        new PluginCheck("org.example.f.FreeText", "org.example.freetext", C));
    Checked<CheckRegistry> checked = CheckRegistry.load(List.of(), plugins);
    // PROJ-19: the manifest declares the id; one that is no absolute URI fails the format
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_INVALID);
    assertThat(checked.problems().get(0).source()).contains("plug-in free-text.jar");
  }

  @Test
  void collectsEveryProblem() {
    Map<ArtifactRef, byte[]> wrong = Map.of(B.ref(), C.bytes());
    Checked<CheckRegistry> checked =
        CheckRegistry.load(
            List.of(
                check("", "1", A),
                new TestCheck("urn:test:bad", wrong),
                check("urn:test:x", "1", C)),
            null);
    assertThat(codes(checked))
        .containsExactly(OfeCode.INVALID_CHECK, OfeCode.DEFINITION_DIGEST_MISMATCH);
  }

  @Test
  void registryDigestIsStableAndChangesWithChecksVersionsAndDefinitions() {
    Digest base =
        ok(CheckRegistry.load(
                List.of(check("urn:test:x", "1", A, B), check("urn:test:y", "1", C)), null))
            .digest();
    // same set in another order → same digest
    assertThat(
            ok(CheckRegistry.load(
                    List.of(check("urn:test:y", "1", C), check("urn:test:x", "1", B, A)), null))
                .digest())
        .isEqualTo(base);
    assertThat(
            ok(CheckRegistry.load(
                    List.of(check("urn:test:x", "2", A, B), check("urn:test:y", "1", C)), null))
                .digest())
        .isNotEqualTo(base);
    assertThat(
            ok(CheckRegistry.load(
                    List.of(check("urn:test:x", "1", A), check("urn:test:y", "1", B, C)), null))
                .digest())
        .isNotEqualTo(base);
    assertThat(
            ok(CheckRegistry.load(
                    List.of(check("urn:test:x", "1", A, B), check("urn:test:z", "1", C)), null))
                .digest())
        .isNotEqualTo(base);
    assertThat(ok(CheckRegistry.load(List.of(check("urn:test:x", "1", A, B)), null)).digest())
        .isNotEqualTo(base);
  }

  @Test
  void registryDigestIsPlatformIndependent() {
    // SHA-256 of the canonical JSON {"checks":[]}: the same bytes on every platform
    assertThat(ok(CheckRegistry.load(List.of(), null)).digest().value())
        .isEqualTo("eb974a7f5ec1b337afeb736d5f5f55eb466edf8c0efbe67fec328b9db844faf1");
    assertThat(ok(CheckRegistry.load(List.of(), null)).digest().value())
        .isEqualTo(Digests.sha256("{\"checks\":[]}".getBytes(StandardCharsets.UTF_8)).value());
  }

  @Test
  void shippedRegistryContainsNoTestChecks() {
    // the core module ships no built-in checks; the misbehaving test checks are in no service file
    assertThat(CheckRegistry.builtInChecks().value()).isEmpty();
    CheckRegistry registry = ok(CheckRegistry.load(null));
    assertThat(registry.checks()).isEmpty();
  }

  // ------------------------------------------------------------------------------ plug-ins

  @Test
  void loadsChecksFromPluginJars() throws IOException {
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "b-plugin.jar",
        List.of("# a comment", "org.example.plugin.TopologyCheck  # trailing comment"),
        new PluginCheck(
            "org.example.plugin.TopologyCheck", "https://example.org/checks/topology", C));
    Files.writeString(plugins.resolve("readme.txt"), "not a jar");
    CheckRegistry registry = ok(CheckRegistry.load(List.of(check("urn:test:x", "1", A)), plugins));
    assertThat(registry.checks())
        .extracting(RegisteredCheck::id)
        .containsExactly("https://example.org/checks/topology", "urn:test:x");
    RegisteredCheck plugin = registry.find(C.ref()).orElseThrow();
    assertThat(plugin.source()).isEqualTo(CheckSource.plugin("b-plugin.jar"));
    assertThat(plugin.source().isBuiltIn()).isFalse();
    assertThat(plugin.source()).hasToString("plug-in b-plugin.jar");
    assertThat(plugin.version()).isEqualTo("2.0.0");
    assertThat(registry.definition(C.ref())).contains(C.definition());
    assertThat(plugin.check()).isInstanceOf(ManifestCheck.class);
    assertThat(((ManifestCheck) plugin.check()).isLoaded()).isTrue();
    assertThat(registry.runsPluginCode()).isTrue();
    assertThat(registry.pluginJars())
        .extracting(PluginJar::fileName)
        .containsExactly("b-plugin.jar");
  }

  @Test
  void theJarBytesArePartOfTheDigest() throws IOException {
    // PROJ-19 AC-9: a plug-in check differs from a built-in one with the same answers
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "p.jar",
        List.of("org.example.p.Check1"),
        new PluginCheck("org.example.p.Check1", "https://example.org/checks/one", C));
    Digest fromPlugin = ok(CheckRegistry.load(List.of(), plugins)).digest();
    TestCheck same = new TestCheck("https://example.org/checks/one", "2.0.0", c -> null, C);
    assertThat(ok(CheckRegistry.load(List.of(same), null)).digest()).isNotEqualTo(fromPlugin);
  }

  @Test
  void emptyPluginDirectoryGivesOnlyBuiltInChecks() throws IOException {
    CheckRegistry registry =
        ok(CheckRegistry.load(List.of(check("urn:test:x", "1", A)), pluginDir()));
    assertThat(registry.checks()).extracting(RegisteredCheck::id).containsExactly("urn:test:x");
  }

  @Test
  void missingPluginDirectoryFailsStartup() {
    Checked<CheckRegistry> checked = CheckRegistry.load(List.of(), temp.resolve("missing"));
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_LOAD_FAILED);
    assertThat(checked.problems().get(0).source()).contains("missing");
  }

  @Test
  void unreadableJarFailsStartup() throws IOException {
    Path plugins = pluginDir();
    Files.writeString(plugins.resolve("broken.jar"), "this is not a zip file");
    TestJars.pluginJar(
        plugins,
        "good.jar",
        List.of("org.example.g.Good"),
        new PluginCheck("org.example.g.Good", "https://example.org/checks/good", C));
    Checked<CheckRegistry> checked = CheckRegistry.load(List.of(), plugins);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_MANIFEST_INVALID);
    assertThat(checked.problems().get(0).source()).isEqualTo("plug-in broken.jar");
  }

  @Test
  void serviceEntryThatFailsToLoadFailsStartup() throws IOException {
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "missing-class.jar",
        List.of("org.example.DoesNotExist"),
        TestJars.manifestOf(new PluginCheck("org.example.DoesNotExist", "urn:test:gone", C)));
    Checked<CheckRegistry> checked = CheckRegistry.load(List.of(), plugins);
    assertThat(codes(checked)).containsExactly(OfeCode.PLUGIN_LOAD_FAILED);
    assertThat(checked.problems().get(0).source()).isEqualTo("plug-in missing-class.jar");
  }

  @Test
  void checkListedTwiceInOneJarFailsStartup() throws IOException {
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "twice.jar",
        List.of("org.example.t.Twice", "org.example.t.Twice"),
        new PluginCheck("org.example.t.Twice", "https://example.org/checks/twice", C));
    Checked<CheckRegistry> checked = CheckRegistry.load(List.of(), plugins);
    assertThat(codes(checked)).containsExactly(OfeCode.DUPLICATE_CHECK);
    assertThat(checked.problems().get(0).source()).isEqualTo("plug-in twice.jar");
  }

  @Test
  void pluginAndBuiltInCheckForTheSameDefinitionFailStartup() throws IOException {
    Path plugins = pluginDir();
    TestJars.pluginJar(
        plugins,
        "clash.jar",
        List.of("org.example.c.Clash"),
        new PluginCheck("org.example.c.Clash", "https://example.org/checks/clash", A));
    Checked<CheckRegistry> checked =
        CheckRegistry.load(List.of(check("urn:test:x", "1", A)), plugins);
    assertThat(codes(checked)).containsExactly(OfeCode.DUPLICATE_CHECK);
    Problem problem = checked.problems().get(0);
    assertThat(problem.source() + " " + problem.message())
        .contains("plug-in clash.jar")
        .contains("built-in");
  }

  @Test
  void pluginJarsThatCannotBeListedAreReported() throws IOException {
    Path notADirectory = Files.writeString(temp.resolve("file"), "x");
    assertThat(codes(CheckRegistry.load(List.of(), notADirectory)))
        .containsExactly(OfeCode.PLUGIN_LOAD_FAILED);
  }

  /** A plug-in that finds no problem. */
  private record NoProblems(ArtifactRef definition) implements DefinitionPlugin {
    @Override
    public List<Violation> checkRecord(
        AssertionRecord record, AssertionDefinition definition, ReportContext context) {
      return List.of();
    }
  }

  @SuppressWarnings("unused")
  private static CheckResult unused(CheckContext c) {
    return CheckResult.test(Outcome.PASSED);
  }
}
