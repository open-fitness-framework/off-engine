package org.openfitnessframework.off.engine.report;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.core.value.TypedValue;
import org.openfitnessframework.off.core.value.ValueType;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.ReportIdGenerator;
import org.openfitnessframework.off.engine.keys.KeyHistory;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.spi.Check;
import org.openfitnessframework.off.engine.spi.CheckResult;
import org.openfitnessframework.off.engine.testchecks.TestCheck;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/**
 * Test setup for {@code assess}: a signing key generated at test time (never committed), a fixed
 * clock, predictable ids, the Appendix A profile and definitions, and test checks.
 */
public final class AssessFixture {

  /** The issuer of the test engine. */
  public static final String ISSUER = "https://ofe.example.org";

  /** The fixed time of the test clock. */
  public static final Instant NOW = Instant.parse("2026-12-05T10:00:00.750Z");

  /** The fixed test clock. */
  public static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  /** The id of the Appendix A profile. */
  public static final String PROFILE_ID = "https://profiles.example.org/building-heights";

  /** The id of the test check for schema conformity. */
  public static final String SCHEMA_CHECK = "https://example.org/checks/schema-conformity";

  /** The id of the test check for attribute completeness. */
  public static final String COMPLETENESS_CHECK =
      "https://example.org/checks/attribute-completeness";

  private static final String DIR = "/assess/appendix-a/";

  /** The Appendix A definition of schema conformity (test). */
  public static final TestDefinitions.Definition SCHEMA = definition("schema-conformity-1.0.json");

  /** The Appendix A definition of attribute completeness (measurement, decimal, unitless). */
  public static final TestDefinitions.Definition COMPLETENESS =
      definition("attribute-completeness-1.0.json");

  private final Path dir;
  private final Path keyFile;
  private final AtomicLong counter = new AtomicLong();

  /**
   * Creates the fixture in a temporary folder and generates the signing key there.
   *
   * @param dir an empty folder
   */
  public AssessFixture(Path dir) {
    this.dir = dir;
    this.keyFile = dir.resolve("signing-key.jwk");
    Checked<?> generated = KeyStore.create().generate(ISSUER, keyFile, KeyHistory.empty());
    if (!generated.isOk()) {
      throw new IllegalStateException(generated.problems().toString());
    }
  }

  /**
   * The folder of the fixture.
   *
   * @return the folder
   */
  public Path dir() {
    return dir;
  }

  /**
   * The signing key file.
   *
   * @return the file
   */
  public Path keyFile() {
    return keyFile;
  }

  /** An id generator with predictable, distinct UUIDs. */
  public ReportIdGenerator ids() {
    return () ->
        new UUID(0x0193_8a00_0000_7000L, 0x8000_0000_0000_0000L | counter.incrementAndGet());
  }

  /** The configuration: issuer, signing key and the extra settings. */
  public EffectiveConfig config(Map<ConfigKey, String> extra) {
    Map<ConfigKey, String> options = new EnumMap<>(ConfigKey.class);
    options.put(ConfigKey.ISSUER, ISSUER);
    options.put(ConfigKey.SIGNING_KEY, keyFile.toString());
    options.putAll(extra);
    return ConfigLoader.load(Map.of(), null, options).value();
  }

  /** A setup with the given checks and extra settings; fails the test on problems. */
  public AssessmentSetup setup(List<Check> checks, Map<ConfigKey, String> extra) {
    Checked<AssessmentSetup> setup = trySetup(checks, extra);
    if (!setup.isOk()) {
      throw new IllegalStateException(setup.problems().toString());
    }
    return setup.value();
  }

  /** A setup with the given checks and extra settings. */
  public Checked<AssessmentSetup> trySetup(List<Check> checks, Map<ConfigKey, String> extra) {
    CheckRegistry registry = CheckRegistry.load(checks, null).value();
    return AssessmentSetup.load(
        config(extra), registry, KeyStore.create(), CLOCK, ids(), dir.resolve("work"));
  }

  /** A setup with the given checks, extra settings and evidence directory. */
  public Checked<AssessmentSetup> trySetup(
      List<Check> checks, Map<ConfigKey, String> extra, @Nullable Path evidenceDirectory) {
    CheckRegistry registry = CheckRegistry.load(checks, null).value();
    return AssessmentSetup.load(
        config(extra),
        registry,
        KeyStore.create(),
        CLOCK,
        ids(),
        dir.resolve("work"),
        evidenceDirectory);
  }

  /** An engine with the given checks. */
  public OffEngine engine(List<Check> checks, Map<ConfigKey, String> extra) {
    return OffEngine.create(setup(checks, extra));
  }

  /** An engine with the given checks and no extra settings. */
  public OffEngine engine(Check... checks) {
    return engine(List.of(checks), Map.of());
  }

  /** Writes a small directory snapshot and returns it. */
  public Path data() {
    Path data = dir.resolve("data");
    try {
      Files.createDirectories(data.resolve("sub"));
      Files.writeString(data.resolve("buildings.csv"), "id,height\n1,10\n2,\n");
      Files.writeString(data.resolve("sub/readme.txt"), "about the buildings");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return data;
  }

  /** Verifies the JWS with the public key of the fixture's signing key. */
  public static VerifiedReport verify(IssuedReport report, AssessmentSetup setup) {
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(
            report.jws(),
            InMemoryKeyLookup.of(ISSUER, setup.signingKey().kid(), setup.signingKey().publicKey()));
    if (!verified.isValid()) {
      throw new AssertionError(verified.violations().toString());
    }
    return verified.value();
  }

  // ------------------------------------------------------------------------- Appendix A

  /** The bytes of the Appendix A profile. */
  public static byte[] profileBytes() {
    return resource("profile.json");
  }

  /** The reference of the Appendix A profile. */
  public static ArtifactRef profileRef() {
    return new ArtifactRef(PROFILE_ID, Digests.sha256(profileBytes()));
  }

  /** The schema conformity check: always {@code earl:passed}. */
  public static TestCheck schemaCheck() {
    return new TestCheck(SCHEMA_CHECK, "1.0.0", c -> CheckResult.test(Outcome.PASSED), SCHEMA);
  }

  /** The completeness check: {@code 0.987} with 1000 eligible and 987 present records. */
  public static TestCheck completenessCheck() {
    return completenessCheck("987", null);
  }

  /**
   * A completeness check that always returns {@code 0.987} but reports the given number of present
   * records, with an optional plug-in.
   */
  public static TestCheck completenessCheck(String present, @Nullable DefinitionPlugin plugin) {
    return new TestCheck(
        COMPLETENESS_CHECK,
        "2.1.0",
        c ->
            CheckResult.completed(
                    new TypedValue(
                        ValueType.DECIMAL, "0.987", "http://qudt.org/vocab/unit/UNITLESS"))
                .withDetails(
                    TestDefinitions.json(
                        "{\"eligibleRecords\":\"1000\",\"presentRecords\":\"" + present + "\"}")),
        plugin,
        COMPLETENESS);
  }

  /** A plug-in that requires {@code value = presentRecords / eligibleRecords}. */
  public static DefinitionPlugin completenessPlugin() {
    return new DefinitionPlugin() {
      @Override
      public ArtifactRef definition() {
        return COMPLETENESS.ref();
      }

      @Override
      public List<Violation> checkRecord(
          AssertionRecord record, AssertionDefinition definition, ReportContext context) {
        if (record.executionStatus() != ExecutionStatus.COMPLETED || record.value() == null) {
          return List.of();
        }
        var details = record.details();
        long eligible = Long.parseLong(string(details, "eligibleRecords"));
        long present = Long.parseLong(string(details, "presentRecords"));
        java.math.BigDecimal expected =
            java.math.BigDecimal.valueOf(present)
                .divide(java.math.BigDecimal.valueOf(eligible), 12, java.math.RoundingMode.DOWN);
        java.math.BigDecimal actual = record.value().decimalValue();
        List<Violation> problems = new ArrayList<>();
        if (expected.compareTo(actual) != 0) {
          problems.add(
              new Violation(
                  ViolationCode.INVALID_VALUE,
                  "/value",
                  "the value does not equal presentRecords / eligibleRecords"));
        }
        return List.copyOf(problems);
      }
    };
  }

  @SuppressWarnings("NullAway") // the details are checked by the generic record checks first
  private static String string(
      org.openfitnessframework.off.core.json.@Nullable JsonObject details, String name) {
    if (details == null) {
      return "0";
    }
    return ((org.openfitnessframework.off.core.json.JsonString) details.members().get(name))
        .value();
  }

  private static TestDefinitions.Definition definition(String name) {
    byte[] bytes = resource(name);
    AssertionDefinition definition = AssertionDefinition.read(bytes).value();
    return new TestDefinitions.Definition(
        new ArtifactRef(definition.id(), Digests.sha256(bytes)), bytes, definition);
  }

  /** A test resource of the Appendix A folder. */
  public static byte[] resource(String name) {
    try (InputStream in = AssessFixture.class.getResourceAsStream(DIR + name)) {
      if (in == null) {
        throw new IllegalStateException("missing test resource " + name);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** UTF-8 bytes. */
  public static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
