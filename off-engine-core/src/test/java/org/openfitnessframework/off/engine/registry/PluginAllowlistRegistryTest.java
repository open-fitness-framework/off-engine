package org.openfitnessframework.off.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.registry.internal.PluginManifests;
import org.openfitnessframework.off.engine.spi.CheckContext;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;
import org.openfitnessframework.off.engine.testchecks.TestJars;
import org.openfitnessframework.off.engine.testchecks.TestManifests;

/**
 * PROJ-21: with an allowlist, the SHA-256 of every plug-in JAR is compared before the JAR is opened
 * (AC-5), an allowlist that lists every JAR changes nothing else (AC-6, AC-7), unused entries are
 * known (AC-8), inspection never fails (AC-9) and the checked bytes are the used bytes (AC-12).
 */
class PluginAllowlistRegistryTest {

  private static final Definition A = TestDefinitions.test("https://example.org/allow/a");
  private static final Definition B = TestDefinitions.test("https://example.org/allow/b");
  private static final AtomicInteger COUNTER = new AtomicInteger();

  @TempDir Path temp;

  private final String prefix = "ofe.test.allow." + COUNTER.incrementAndGet() + ".";

  private boolean anyMark() {
    return System.getProperties().stringPropertyNames().stream()
        .anyMatch(n -> n.startsWith(prefix));
  }

  private Path plugins() throws IOException {
    return Files.createDirectories(temp.resolve("plugins"));
  }

  /** A matching JAR with one check of {@code d}; every method of the check sets a marker. */
  private Path jar(Path dir, String name, String checkId, Definition d) throws IOException {
    String className = "org.example.al" + COUNTER.incrementAndGet() + ".Probe";
    String resource = "defs/" + name + ".json";
    return TestJars.jar(
        dir,
        name,
        Map.of(
            className,
            TestJars.checkSource(
                className,
                checkId,
                "1.0.0",
                d.ref(),
                resource,
                null,
                "System.setProperty(\"" + prefix + "\" + what, \"1\");")),
        Map.of(resource, d.bytes()),
        List.of(className),
        TestManifests.manifest(
            List.of(
                new TestManifests.Entry(
                    checkId, "1.0.0", List.of(new TestManifests.Def(d.ref(), resource, false))))));
  }

  /** A JAR without plug-in manifest: parsing it would be PLUGIN_MANIFEST_INVALID. */
  private Path bare(Path dir, String name) throws IOException {
    return TestJars.jar(
        dir, name, Map.of(), Map.of("x.txt", new byte[] {1}), List.of(), (byte[]) null);
  }

  private static String entry(Path jar) throws IOException {
    return PluginAllowlist.entry(PluginManifests.sha256(jar));
  }

  private static PluginAllowlist allowlist(String... entries) {
    Checked<PluginAllowlist> allowlist = PluginAllowlist.of(List.of(entries), "test");
    assertThat(allowlist.problems()).isEmpty();
    return allowlist.value();
  }

  private static Checked<CheckRegistry> load(
      Path dir, PluginLoading loading, PluginAllowlist allowlist) {
    return CheckRegistry.load(List.of(), dir, List.of(), Set.of(), loading, allowlist);
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  private static EffectiveConfig config(Map<ConfigKey, String> values) {
    Map<ConfigKey, Setting> settings = new EnumMap<>(ConfigKey.class);
    values.forEach((k, v) -> settings.put(k, new Setting(k, v, "test")));
    return new EffectiveConfig(null, settings);
  }

  private static String other(char c) {
    return "sha-256:" + String.valueOf(c).repeat(64);
  }

  @Test
  void everyUnlistedJarIsRefusedAndNothingOfAnyJarIsRead() throws IOException {
    // AC-5, AC-10: all unlisted JARs are named with their digest; no manifest, no class
    Path dir = plugins();
    Path listed = jar(dir, "a.jar", "https://example.org/checks/a", A);
    Path unlistedBare = bare(dir, "b.jar");
    Path unlisted = jar(dir, "c.jar", "https://example.org/checks/c", B);
    Checked<CheckRegistry> loaded = load(dir, PluginLoading.LOAD_CLASSES, allowlist(entry(listed)));
    assertThat(codes(loaded))
        .containsExactly(OfeCode.PLUGIN_NOT_ALLOWED, OfeCode.PLUGIN_NOT_ALLOWED);
    assertThat(loaded.problems().get(0).source()).isEqualTo("plug-in b.jar");
    assertThat(loaded.problems().get(0).message()).contains(entry(unlistedBare));
    assertThat(loaded.problems().get(1).source()).isEqualTo("plug-in c.jar");
    assertThat(loaded.problems().get(1).message()).contains(entry(unlisted));
    // b.jar has no manifest: it was never parsed (no PLUGIN_MANIFEST_INVALID); no class was loaded,
    // not even of the listed a.jar
    assertThat(anyMark()).isFalse();
  }

  @Test
  void anAllowlistThatListsEveryJarChangesNothingElse() throws IOException {
    // AC-6, AC-7: same registration, same digest, the allowlist is not part of the digest
    Path dir = plugins();
    Path a = jar(dir, "a.jar", "https://example.org/checks/a", A);
    Path b = jar(dir, "b.jar", "https://example.org/checks/b", B);
    for (PluginLoading loading : PluginLoading.values()) {
      CheckRegistry without =
          CheckRegistry.load(List.of(), dir, List.of(), Set.of(), loading).value();
      Checked<CheckRegistry> with = load(dir, loading, allowlist(entry(a), entry(b)));
      assertThat(with.problems()).isEmpty();
      Checked<CheckRegistry> withMore =
          load(dir, loading, allowlist(entry(a), entry(b), other('e')));
      assertThat(with.value().digest()).isEqualTo(without.digest());
      assertThat(withMore.value().digest()).isEqualTo(without.digest());
      assertThat(with.value().checks().stream().map(RegisteredCheck::id).toList())
          .isEqualTo(without.checks().stream().map(RegisteredCheck::id).toList());
      assertThat(with.value().checks().stream().map(RegisteredCheck::source).toList())
          .isEqualTo(without.checks().stream().map(RegisteredCheck::source).toList());
      assertThat(with.value().pluginJars()).isEqualTo(without.pluginJars());
      assertThat(with.value().definition(A.ref())).isEqualTo(without.definition(A.ref()));
      assertThat(with.value().allowlistStatus(with.value().pluginJars().get(0)))
          .isEqualTo("allowed");
      assertThat(without.allowlistStatus(without.pluginJars().get(0))).isEqualTo("no allowlist");
      assertThat(with.value().unusedAllowlistEntries()).isEmpty();
      assertThat(withMore.value().unusedAllowlistEntries()).containsExactly(other('e'));
    }
  }

  @Test
  void unusedEntriesAreKnownAndStartupContinues() throws IOException {
    // AC-8, EC-3: an empty plug-in directory and no plug-in directory at all
    PluginAllowlist allowlist = allowlist(other('a'), other('b'));
    Checked<CheckRegistry> empty = load(plugins(), PluginLoading.LOAD_CLASSES, allowlist);
    assertThat(empty.problems()).isEmpty();
    assertThat(empty.value().unusedAllowlistEntries()).containsExactly(other('a'), other('b'));
    Checked<CheckRegistry> none =
        CheckRegistry.load(
            List.of(), null, List.of(), Set.of(), PluginLoading.LOAD_CLASSES, allowlist);
    assertThat(none.problems()).isEmpty();
    assertThat(none.value().unusedAllowlistEntries()).containsExactly(other('a'), other('b'));
    assertThat(none.value().allowlist()).contains(allowlist);
  }

  @Test
  void theSameBytesUnderTwoNamesMatchOneEntryAndAreDuplicates() throws IOException {
    // EC-2
    Path dir = plugins();
    Path a = jar(dir, "a.jar", "https://example.org/checks/a", A);
    Files.copy(a, dir.resolve("a-copy.jar"));
    Checked<CheckRegistry> loaded = load(dir, PluginLoading.MANIFEST_ONLY, allowlist(entry(a)));
    assertThat(codes(loaded))
        .contains(OfeCode.DUPLICATE_CHECK)
        .doesNotContain(OfeCode.PLUGIN_NOT_ALLOWED);
  }

  @Test
  void aSymbolicLinkIsCheckedOverTheBytesReadThroughIt() throws IOException {
    // EC-4
    Path outside = Files.createDirectories(temp.resolve("outside"));
    Path target = jar(outside, "real.jar", "https://example.org/checks/a", A);
    Path dir = plugins();
    try {
      Files.createSymbolicLink(dir.resolve("link.jar"), target);
    } catch (UnsupportedOperationException | IOException e) {
      assumeThat(false).as("symbolic links are not supported here").isTrue();
    }
    Checked<CheckRegistry> loaded = load(dir, PluginLoading.LOAD_CLASSES, allowlist(entry(target)));
    assertThat(loaded.problems()).isEmpty();
    assertThat(loaded.value().pluginJars().get(0).fileName()).isEqualTo("link.jar");
    assertThat(load(dir, PluginLoading.MANIFEST_ONLY, allowlist(other('a'))).problems())
        .extracting(Problem::code)
        .containsExactly(OfeCode.PLUGIN_NOT_ALLOWED);
  }

  @Test
  void anUnreadableJarIsRefusedAsWithoutAllowlist() throws IOException {
    // EC-5
    Path dir = plugins();
    Path a = jar(dir, "a.jar", "https://example.org/checks/a", A);
    String entry = entry(a);
    try {
      Files.setPosixFilePermissions(a, PosixFilePermissions.fromString("---------"));
    } catch (UnsupportedOperationException e) {
      assumeThat(false).as("no POSIX permissions").isTrue();
    }
    assumeThat(Files.isReadable(a)).as("running as a user who reads everything").isFalse();
    try {
      assertThat(codes(load(dir, PluginLoading.MANIFEST_ONLY, allowlist(entry))))
          .containsExactly(OfeCode.PLUGIN_MANIFEST_INVALID);
      assertThat(
              codes(
                  CheckRegistry.load(
                      List.of(), dir, List.of(), Set.of(), PluginLoading.MANIFEST_ONLY)))
          .containsExactly(OfeCode.PLUGIN_MANIFEST_INVALID);
    } finally {
      Files.setPosixFilePermissions(a, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void inspectionReadsUnlistedManifestsAndNeverFailsBecauseOfTheAllowlist() throws IOException {
    // AC-9
    Path dir = plugins();
    Path a = jar(dir, "a.jar", "https://example.org/checks/a", A);
    jar(dir, "b.jar", "https://example.org/checks/b", B);
    Checked<CheckRegistry> inspected =
        CheckRegistry.inspect(
            config(
                Map.of(
                    ConfigKey.PLUGIN_DIRECTORY,
                    dir.toString(),
                    ConfigKey.PLUGIN_ALLOWLIST,
                    entry(a) + "," + other('f'))));
    assertThat(inspected.problems()).isEmpty();
    CheckRegistry registry = inspected.value();
    assertThat(registry.pluginJars()).hasSize(2);
    assertThat(registry.allowlistStatus(registry.pluginJars().get(0))).isEqualTo("allowed");
    assertThat(registry.allowlistStatus(registry.pluginJars().get(1))).isEqualTo("not allowed");
    assertThat(registry.unusedAllowlistEntries()).containsExactly(other('f'));
    assertThat(anyMark()).isFalse();
    // the same configuration enforced refuses b.jar
    assertThat(
            codes(
                CheckRegistry.fromConfig(
                    List.of(),
                    config(
                        Map.of(
                            ConfigKey.PLUGIN_DIRECTORY, dir.toString(),
                            ConfigKey.PLUGIN_ALLOWLIST, entry(a))),
                    PluginLoading.MANIFEST_ONLY)))
        .containsExactly(OfeCode.PLUGIN_NOT_ALLOWED);
  }

  @Test
  void anInvalidEntryIsAConfigurationErrorEverywhere() {
    // AC-1, EC-1
    EffectiveConfig invalid =
        config(Map.of(ConfigKey.PLUGIN_ALLOWLIST, other('a') + ",SHA-256:" + "A".repeat(64)));
    assertThat(codes(CheckRegistry.inspect(invalid))).containsExactly(OfeCode.INVALID_CONFIG);
    assertThat(codes(CheckRegistry.fromConfig(List.of(), invalid, PluginLoading.MANIFEST_ONLY)))
        .containsExactly(OfeCode.INVALID_CONFIG);
  }

  /** Two builds of a check whose result comes from a class first loaded by {@code execute}. */
  private Path swappable(Path dir, String outcome) throws IOException {
    String resource = "defs/s.json";
    String check =
        "package org.example.swap;\n"
            + "import java.util.*;\n"
            + "import org.openfitnessframework.off.core.model.*;\n"
            + "import org.openfitnessframework.off.engine.spi.*;\n"
            + "public class Swap implements Check {\n"
            + "  static final ArtifactRef REF = new ArtifactRef(\""
            + A.ref().id()
            + "\", new Digest(\"sha-256\", \""
            + A.ref().digest().value()
            + "\"));\n"
            + "  public String id() { return \"https://example.org/checks/swap\"; }\n"
            + "  public String version() { return \"1.0.0\"; }\n"
            + "  public Set<ArtifactRef> definitions() { return Set.of(REF); }\n"
            + "  public java.io.InputStream openDefinition(ArtifactRef r) { return null; }\n"
            + "  public CheckResult execute(CheckContext c) { return Later.result(); }\n"
            + "}\n";
    String later =
        "package org.example.swap;\n"
            + "import org.openfitnessframework.off.core.model.*;\n"
            + "import org.openfitnessframework.off.engine.spi.*;\n"
            + "final class Later {\n"
            + "  static CheckResult result() { return CheckResult.test(Outcome."
            + outcome
            + "); }\n"
            + "}\n";
    return TestJars.jar(
        dir,
        "swap.jar",
        Map.of("org.example.swap.Swap", check, "org.example.swap.Later", later),
        Map.of(resource, A.bytes()),
        List.of("org.example.swap.Swap"),
        TestManifests.manifest(
            List.of(
                new TestManifests.Entry(
                    "https://example.org/checks/swap",
                    "1.0.0",
                    List.of(new TestManifests.Def(A.ref(), resource, false))))));
  }

  @Test
  void theCheckedBytesAreTheUsedBytesAfterTheJarIsSwapped() throws Exception {
    // AC-12: the JAR is overwritten in place by another build after startup; the running registry
    // keeps the checked bytes (a class loaded only now, the definition document) until a restart
    Path dir = plugins();
    Path jar = swappable(dir, "PASSED");
    String entry = entry(jar);
    CheckRegistry registry = load(dir, PluginLoading.LOAD_CLASSES, allowlist(entry)).value();
    Digest before = registry.digest();
    Path build = Files.createDirectories(temp.resolve("build"));
    byte[] other = Files.readAllBytes(swappable(build, "FAILED"));
    Files.write(jar, other); // same file, new bytes
    assertThat(entry(jar)).isNotEqualTo(entry);

    RegisteredCheck check = registry.checks().get(0);
    CheckResult result =
        check
            .check()
            .execute(
                new CheckContext(
                    temp,
                    List.of(),
                    new JsonObject(Map.of()),
                    A.ref(),
                    registry.definition(A.ref()).orElseThrow(),
                    null,
                    temp,
                    Instant.EPOCH));
    assertThat(((CheckResult.Test) result).outcome().name()).isEqualTo("PASSED");
    try (var in = java.util.Objects.requireNonNull(check.check().openDefinition(A.ref()))) {
      assertThat(in.readAllBytes()).isEqualTo(A.bytes());
    }
    assertThat(registry.digest()).isEqualTo(before);
    // a restart reads the new file and checks it again
    assertThat(codes(load(dir, PluginLoading.LOAD_CLASSES, allowlist(entry))))
        .containsExactly(OfeCode.PLUGIN_NOT_ALLOWED);
  }

  @Test
  void theJarIsCopiedOnlyWithAnAllowlist() throws IOException {
    // AC-3: without an allowlist the plug-in directory is read as before
    Path dir = plugins();
    Path a = jar(dir, "a.jar", "https://example.org/checks/a", A);
    CheckRegistry without =
        CheckRegistry.load(List.of(), dir, List.of(), Set.of(), PluginLoading.MANIFEST_ONLY)
            .value();
    assertThat(without.allowlist()).isEmpty();
    assertThat(without.unusedAllowlistEntries()).isEmpty();
    CheckRegistry with = load(dir, PluginLoading.MANIFEST_ONLY, allowlist(entry(a))).value();
    assertThat(with.allowlist().orElseThrow().size()).isEqualTo(1);
  }
}
