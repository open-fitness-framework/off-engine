package org.openfitnessframework.off.engine.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.declaration;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.directory;
import static org.openfitnessframework.off.engine.runner.ExternalTestChecks.python;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/** Declarations and the registry (PROJ-11 AC-7, AC-8, AC-10 to AC-12, EC-5, EC-6). */
@EnabledOnOs({OS.LINUX, OS.MAC})
class ExternalChecksTest {

  private static final Definition T1 = TestDefinitions.test("https://example.org/def/ext-t1");
  private static final Definition M1 =
      TestDefinitions.measurement("https://example.org/def/ext-m1");
  private static final String ID = "https://example.org/checks/ext";
  private static final LaunchSettings SETTINGS = LaunchSettings.defaults();

  @TempDir Path root;

  private Checked<List<ExternalCheck>> load() {
    return ExternalChecks.load(root, SETTINGS);
  }

  private static List<OfeCode> codes(Checked<?> checked) {
    return checked.problems().stream().map(Problem::code).toList();
  }

  @Test
  void readsEveryDirectoryWithACheckJsonAndIgnoresOthers() throws IOException {
    python(root, "b", ID + "/b", List.of(T1), "respond({})");
    python(root, "a", ID + "/a", List.of(M1), "respond({})");
    Files.createDirectories(root.resolve("not-a-check"));
    Files.writeString(root.resolve("README.txt"), "x");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(loaded.problems()).isEmpty();
    assertThat(loaded.value()).extracting(ExternalCheck::id).containsExactly(ID + "/a", ID + "/b");
    ExternalCheck a = loaded.value().get(0);
    assertThat(a.version()).isEqualTo("1.0.0");
    assertThat(a.definitions()).containsExactly(M1.ref());
    assertThat(a.directory()).isEqualTo(root.resolve("a").toAbsolutePath().normalize());
    assertThat(a.command()).containsExactly(a.directory().resolve("check.py").toString());
    assertThat(a.timeout()).isEmpty();
    assertThat(a.definitionBytes(M1.ref())).hasValue(M1.bytes());
    assertThat(a.definitionBytes(T1.ref())).isEmpty();
    assertThat(a.settings()).isEqualTo(SETTINGS);
    assertThat(a.toString()).contains(ID + "/a");
  }

  @Test
  void anInvalidDeclarationNamesTheDirectory() throws IOException {
    directory(root, "broken", "{\"id\": 1}", List.of(), "#!/bin/sh\n");
    directory(root, "notjson", "{", List.of(), "#!/bin/sh\n");
    directory(
        root,
        "unknown-member",
        declaration(ID, List.of(T1), List.of("./check.py")).replace("{\"id\"", "{\"x\":1,\"id\""),
        List.of(T1),
        "#!/bin/sh\n");
    directory(
        root, "empty-command", declaration(ID, List.of(T1), List.of()), List.of(T1), "#!/bin/sh\n");
    directory(
        root,
        "bad-timeout",
        declaration(ID, List.of(T1), List.of("./check.py"))
            .replace("\"command\"", "\"timeoutSeconds\":0.5,\"command\""),
        List.of(T1),
        "#!/bin/sh\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded)).containsOnly(OfeCode.INVALID_DECLARATION).hasSize(5);
    assertThat(loaded.problems())
        .extracting(Problem::source)
        .allMatch(source -> source.startsWith("external check " + root.toAbsolutePath()));
    assertThat(loaded.problems().get(0).source()).endsWith("bad-timeout");
    assertThat(loaded.problems().get(0).message()).contains("timeoutSeconds");
  }

  @Test
  void anotherProtocolIsUnsupported() throws IOException {
    directory(
        root,
        "v3",
        declaration(ID, List.of(T1), List.of("./check.py")).replace("/v1", "/v3"),
        List.of(T1),
        "#!/bin/sh\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded)).containsExactly(OfeCode.UNSUPPORTED_PROTOCOL);
    assertThat(loaded.problems().get(0).message())
        .contains("check-protocol/v3")
        .contains("check-protocol/v1")
        .contains("check-protocol/v2");
  }

  // ------------------------------------------------------------------------------ PROJ-24

  private static String v2(String extra) {
    return v2(T1, extra);
  }

  private static String v2(Definition definition, String extra) {
    String declaration = declaration(ID, List.of(definition), List.of("./check.py"));
    return declaration.replace("/v1", "/v2").substring(0, declaration.length() - 1) + extra + "}";
  }

  @Test
  void v1AndV2ChecksLoadSideBySide() throws IOException {
    // AC-3
    python(root, "a-v1", ID + "/v1", List.of(T1), "respond({})");
    directory(
        root,
        "b-v2",
        v2(M1, ",\"artifactParameters\":[\"/schema\",\"/codelists/*\"]").replace(ID, ID + "/v2"),
        List.of(M1),
        "#!/bin/sh\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(loaded.problems()).isEmpty();
    assertThat(loaded.value()).hasSize(2);
    assertThat(loaded.value().get(0).protocol()).isSameAs(CheckProtocol.v1());
    assertThat(loaded.value().get(0).artifactParameters()).isEmpty();
    assertThat(loaded.value().get(1).protocol()).isSameAs(CheckProtocol.v2());
    assertThat(loaded.value().get(1).artifactParameters())
        .containsExactly("/schema", "/codelists/*");
  }

  @Test
  void aV1DeclarationWithArtifactParametersIsInvalid() throws IOException {
    // AC-3
    String declaration = declaration(ID, List.of(T1), List.of("./check.py"));
    directory(
        root,
        "v1-pointers",
        declaration.substring(0, declaration.length() - 1)
            + ",\"artifactParameters\":[\"/schema\"]}",
        List.of(T1),
        "#!/bin/sh\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded)).containsExactly(OfeCode.INVALID_DECLARATION);
    assertThat(loaded.problems().get(0).source()).endsWith("v1-pointers");
    assertThat(loaded.problems().get(0).message())
        .contains("check-protocol/v1")
        .contains("/artifactParameters");
  }

  @Test
  void anInvalidPointerFailsStartupNamingTheDirectoryAndTheEntry() throws IOException {
    // AC-4
    directory(
        root,
        "bad-pointer",
        v2(",\"artifactParameters\":[\"/schema\",\"codelists/*\"]"),
        List.of(T1),
        "#!/bin/sh\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded)).containsExactly(OfeCode.INVALID_DECLARATION);
    Problem problem = loaded.problems().get(0);
    assertThat(problem.source())
        .isEqualTo("external check " + root.toAbsolutePath().resolve("bad-pointer"));
    assertThat(problem.message())
        .contains("check-protocol/v2")
        .contains("/artifactParameters/1")
        .contains("\"codelists/*\"")
        .contains("not a JSON Pointer");
  }

  @Test
  void definitionsAreReadFromTheDefinitionsFolderAndVerified() throws IOException {
    Path missing = python(root, "missing", ID + "/missing", List.of(T1), "respond({})");
    Files.delete(missing.resolve("definitions/definition-0.json"));
    Path changed = python(root, "changed", ID + "/changed", List.of(T1), "respond({})");
    Files.writeString(
        changed.resolve("definitions/definition-0.json"),
        new String(T1.bytes(), StandardCharsets.UTF_8).replace("layer present", "layer here"));
    Path noFolder = python(root, "no-folder", ID + "/none", List.of(M1), "respond({})");
    Files.delete(noFolder.resolve("definitions/definition-0.json"));
    Files.delete(noFolder.resolve("definitions"));
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded))
        .containsExactly(
            OfeCode.DEFINITION_DIGEST_MISMATCH,
            OfeCode.DEFINITION_NOT_FOUND,
            OfeCode.DEFINITION_NOT_FOUND);
  }

  @Test
  void aProgramThatCannotBeFoundFailsAtStartupWithoutRunningAnything() throws IOException {
    Path marker = root.resolve("ran");
    directory(
        root,
        "nowhere",
        declaration(ID + "/1", List.of(T1), List.of("no-such-program-ofe-test")),
        List.of(T1),
        "#!/bin/sh\ntouch " + marker + "\n");
    directory(
        root,
        "absolute",
        declaration(ID + "/2", List.of(T1), List.of("/bin/sh")),
        List.of(T1),
        "#!/bin/sh\n");
    directory(
        root,
        "escape",
        declaration(ID + "/3", List.of(T1), List.of("../nowhere/check.py")),
        List.of(T1),
        "#!/bin/sh\n");
    Path notExecutable =
        directory(
            root,
            "not-executable",
            declaration(ID + "/4", List.of(T1), List.of("./check.py")),
            List.of(T1),
            "#!/bin/sh\n");
    Files.setPosixFilePermissions(
        notExecutable.resolve("check.py"), PosixFilePermissions.fromString("rw-r--r--"));
    // EC-5: the interpreter of the #! line is checked as well
    directory(
        root,
        "no-interpreter",
        declaration(ID + "/5", List.of(T1), List.of("./check.py")),
        List.of(T1),
        "#!/usr/bin/env no-such-python-ofe-test\nprint(1)\n");
    directory(
        root,
        "absolute-interpreter",
        declaration(ID + "/6", List.of(T1), List.of("./check.py")),
        List.of(T1),
        "#!/opt/no/such/interpreter -x\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(codes(loaded)).containsOnly(OfeCode.COMMAND_NOT_FOUND).hasSize(6);
    assertThat(loaded.problems()).anyMatch(p -> p.message().contains("no-such-python-ofe-test"));
    assertThat(marker).doesNotExist();
  }

  @Test
  void programsOnThePathAndInterpretersWithOptionsAreFound() throws IOException {
    directory(
        root,
        "path",
        declaration(ID + "/1", List.of(T1), List.of("python3", "-I", "x.py")),
        List.of(T1),
        "#!/bin/sh\n");
    directory(
        root,
        "env-s",
        declaration(ID + "/2", List.of(M1), List.of("./check.py")),
        List.of(M1),
        "#!/usr/bin/env -S python3 -I\nprint(1)\n");
    Checked<List<ExternalCheck>> loaded = load();
    assertThat(loaded.problems()).isEmpty();
    assertThat(loaded.value().get(1).command().get(0)).endsWith("/python3");
    assertThat(loaded.value().get(1).command().subList(1, 3)).containsExactly("-I", "x.py");
  }

  @Test
  void aMissingDirectoryIsAConfigurationProblem() {
    Checked<List<ExternalCheck>> loaded = ExternalChecks.load(root.resolve("missing"), SETTINGS);
    assertThat(codes(loaded)).containsExactly(OfeCode.INVALID_CONFIG);
  }

  @Test
  void timeoutSecondsSmallerThanTheGlobalDeadlineApplies() throws IOException {
    directory(
        root,
        "t",
        declaration(ID, List.of(T1), List.of("./check.py"))
            .replace("\"command\"", "\"timeoutSeconds\":30,\"command\""),
        List.of(T1),
        "#!/bin/sh\n");
    ExternalCheck check = ExternalTestChecks.load(root, SETTINGS);
    assertThat(check.timeout()).hasValue(Duration.ofSeconds(30));
    assertThat(check.effectiveTimeout(Duration.ofMinutes(10))).isEqualTo(Duration.ofSeconds(30));
    assertThat(check.effectiveTimeout(Duration.ofSeconds(5))).isEqualTo(Duration.ofSeconds(5));
  }

  // ------------------------------------------------------------------------------------ registry

  private static EffectiveConfig config(Map<ConfigKey, String> options) {
    return ConfigLoader.load(Map.of(), null, options).value();
  }

  @Test
  void externalChecksJoinTheRegistryLikeJavaChecks() throws IOException {
    python(root, "ext", ID, List.of(M1), "respond({})");
    Checked<CheckRegistry> registry =
        CheckRegistry.fromConfig(
            List.of(new TestCheck("https://example.org/checks/java", "1", c -> null, T1)),
            config(Map.of(ConfigKey.EXTERNAL_CHECKS_DIRECTORY, root.toString())));
    assertThat(registry.problems()).isEmpty();
    RegisteredCheck external = registry.value().find(M1.ref()).orElseThrow();
    assertThat(external.id()).isEqualTo(ID);
    assertThat(external.source().isExternal()).isTrue();
    assertThat(external.source().toString())
        .isEqualTo("external: " + root.resolve("ext").toAbsolutePath().normalize());
    assertThat(registry.value().definition(M1.ref())).hasValue(M1.definition());
    // exact ArtifactRef only
    assertThat(
            registry
                .value()
                .find(
                    new org.openfitnessframework.off.core.model.ArtifactRef(
                        M1.ref().id(), T1.ref().digest())))
        .isEmpty();
    Checked<CheckRegistry> without =
        CheckRegistry.fromConfig(
            List.of(new TestCheck("https://example.org/checks/java", "1", c -> null, T1)),
            config(Map.of()));
    assertThat(without.value().digest()).isNotEqualTo(registry.value().digest());
  }

  @Test
  void anIdThatIsNotAnAbsoluteUriIsAnInvalidCheck() throws IOException {
    python(root, "rel", "checks/relative", List.of(M1), "respond({})");
    Checked<CheckRegistry> registry =
        CheckRegistry.fromConfig(
            List.of(), config(Map.of(ConfigKey.EXTERNAL_CHECKS_DIRECTORY, root.toString())));
    assertThat(codes(registry)).containsExactly(OfeCode.INVALID_CHECK);
    assertThat(registry.problems().get(0).source()).contains("external: ").contains("rel");
  }

  @Test
  void twoDeclarationsForTheSameDefinitionAreDuplicates() throws IOException {
    python(root, "one", ID + "/one", List.of(M1), "respond({})");
    python(root, "two", ID + "/two", List.of(M1), "respond({})");
    Checked<CheckRegistry> registry =
        CheckRegistry.fromConfig(
            List.of(), config(Map.of(ConfigKey.EXTERNAL_CHECKS_DIRECTORY, root.toString())));
    assertThat(codes(registry)).containsExactly(OfeCode.DUPLICATE_CHECK);
    Checked<CheckRegistry> withJava =
        CheckRegistry.fromConfig(
            List.of(new TestCheck("https://example.org/checks/java", "1", c -> null, M1)),
            config(
                Map.of(
                    ConfigKey.EXTERNAL_CHECKS_DIRECTORY,
                    root.toString(),
                    ConfigKey.CHECKS_DISABLE,
                    ID + "/two")));
    assertThat(codes(withJava)).containsExactly(OfeCode.DUPLICATE_CHECK);
  }

  @Test
  void checksDisableUnregistersAndRefusesUnknownIds() throws IOException {
    python(root, "ext", ID, List.of(M1), "respond({})");
    TestCheck java = new TestCheck("https://example.org/checks/java", "1", c -> null, M1);
    Checked<CheckRegistry> registry =
        CheckRegistry.fromConfig(
            List.of(java),
            config(
                Map.of(
                    ConfigKey.EXTERNAL_CHECKS_DIRECTORY,
                    root.toString(),
                    ConfigKey.CHECKS_DISABLE,
                    "https://example.org/checks/java")));
    assertThat(registry.problems()).isEmpty();
    assertThat(registry.value().checks()).extracting(RegisteredCheck::id).containsExactly(ID);
    Checked<CheckRegistry> unknown =
        CheckRegistry.fromConfig(
            List.of(java),
            config(Map.of(ConfigKey.CHECKS_DISABLE, "https://example.org/checks/java,urn:x:nope")));
    assertThat(codes(unknown)).containsExactly(OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION);
    assertThat(unknown.problems().get(0).message()).contains("urn:x:nope");
    assertThat(
            CheckRegistry.load(
                    List.of(java), null, List.of(), Set.of("https://example.org/checks/java"))
                .value()
                .checks())
        .isEmpty();
  }

  @Test
  void invalidLimitsAndDirectoryProblemsAreReportedTogether() throws IOException {
    Checked<CheckRegistry> registry =
        CheckRegistry.fromConfig(
            List.of(),
            config(
                Map.of(
                    ConfigKey.EXTERNAL_CHECKS_DIRECTORY,
                    root.toString(),
                    ConfigKey.EXTERNAL_CHECK_MAX_PROCESSES,
                    "0",
                    ConfigKey.CHECKS_DISABLE,
                    "urn:x:nope")));
    assertThat(codes(registry))
        .containsExactly(OfeCode.INVALID_CONFIG, OfeCode.UNKNOWN_CHECK_IN_CONFIGURATION);
  }

  @Test
  void launchSettingsComeFromTheConfiguration() {
    LaunchSettings settings =
        LaunchSettings.from(
                config(
                    Map.of(
                        ConfigKey.EXTERNAL_CHECK_MAX_MEMORY_BYTES,
                        "1073741824",
                        ConfigKey.EXTERNAL_CHECK_MAX_PROCESSES,
                        "8",
                        ConfigKey.MAX_EVIDENCE_FILE_BYTES,
                        "1000")))
            .value();
    assertThat(settings).isEqualTo(new LaunchSettings(1L << 30, 8, 1000));
    assertThat(LaunchSettings.from(config(Map.of())).value()).isEqualTo(LaunchSettings.defaults());
    assertThat(LaunchSettings.defaults().maxMemoryBytes()).isEqualTo(2L << 30);
    assertThat(LaunchSettings.defaults().maxProcesses()).isEqualTo(64);
    assertThat(
            codes(
                LaunchSettings.from(
                    config(
                        Map.of(
                            ConfigKey.EXTERNAL_CHECK_MAX_MEMORY_BYTES, "x",
                            ConfigKey.MAX_EVIDENCE_FILE_BYTES, "0")))))
        .containsExactly(OfeCode.INVALID_CONFIG, OfeCode.INVALID_CONFIG);
  }
}
