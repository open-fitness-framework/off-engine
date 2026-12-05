package org.openfitnessframework.off.engine.report.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.OffException;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.definition.RecordCheck;
import org.openfitnessframework.off.core.definition.ReportContext;
import org.openfitnessframework.off.core.definition.SupportedDefinition;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.Assessment;
import org.openfitnessframework.off.core.model.AssessmentMode;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Coverage;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.ExecutionStatus;
import org.openfitnessframework.off.core.model.FitnessProfile;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.model.RecordKind;
import org.openfitnessframework.off.core.model.Requirement;
import org.openfitnessframework.off.core.model.ResultReason;
import org.openfitnessframework.off.core.model.Scope;
import org.openfitnessframework.off.core.model.TestResult;
import org.openfitnessframework.off.core.model.Tool;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.core.produce.ReportIssuer;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.resolve.Resolution;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.binding.BindResult;
import org.openfitnessframework.off.engine.binding.BindingCode;
import org.openfitnessframework.off.engine.binding.ManifestDifferences;
import org.openfitnessframework.off.engine.binding.VerificationResult;
import org.openfitnessframework.off.engine.binding.internal.SnapshotException;
import org.openfitnessframework.off.engine.binding.internal.SnapshotScanner;
import org.openfitnessframework.off.engine.execution.CheckExecutor;
import org.openfitnessframework.off.engine.execution.CheckSnapshot;
import org.openfitnessframework.off.engine.execution.CheckStatement;
import org.openfitnessframework.off.engine.execution.StatementResult;
import org.openfitnessframework.off.engine.execution.internal.GenericChecks;
import org.openfitnessframework.off.engine.execution.internal.Limitations;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderSnapshot;
import org.openfitnessframework.off.engine.order.OrderStatement;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import org.openfitnessframework.off.engine.report.MethodDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns an order into a signed report (PROJ-7). Every step that can reject the order runs before
 * any check: {@code corrects}, profile resolution, binding verification (or binding) and statement
 * validation. After the checks only an internal error ({@link IllegalStateException}) can stop the
 * report.
 */
public final class Assessor {

  private static final Logger LOG = LoggerFactory.getLogger(Assessor.class);

  private final OffEngine engine;
  private final AssessmentSetup setup;

  /**
   * Creates the assessor.
   *
   * @param engine the engine whose {@code bind} and {@code verifyBinding} are used
   * @param setup the setup
   */
  public Assessor(OffEngine engine, AssessmentSetup setup) {
    this.engine = Objects.requireNonNull(engine, "engine");
    this.setup = Objects.requireNonNull(setup, "setup");
  }

  /** The statements of an order and where they came from. */
  private record Plan(
      List<CheckStatement> statements, @Nullable FitnessProfile profile, String input) {}

  /**
   * Assesses an order.
   *
   * @param order the order
   * @param profileFile the bytes of a profile file given on the command line, asked before the
   *     artifact directories, or {@code null}
   * @return the issued report, or the violations of the order (then no check ran)
   * @throws IllegalStateException if the report cannot be built, validated, signed or verified
   *     (nothing is returned then)
   * @throws UncheckedIOException if the work directory cannot be created
   */
  public EngineValidation<IssuedReport> assess(Order order, byte @Nullable [] profileFile) {
    LOG.info(
        "assess.started: {}",
        order.profile() == null
            ? order.statements().size() + " statement(s)"
            : "profile " + order.profile().id());
    String reportId = setup.issuer().reportIdBase() + setup.ids().next();
    List<EngineViolation> corrects = checkCorrects(order.corrects(), reportId);
    if (!corrects.isEmpty()) {
      return rejected(corrects);
    }
    EngineValidation<Plan> plan = plan(order, profileFile);
    if (!plan.isValid()) {
      return rejected(plan.violations());
    }
    EngineValidation<Bound> bound = snapshot(order.snapshot());
    if (!bound.isValid()) {
      return rejected(bound.violations());
    }
    Path work;
    try {
      Files.createDirectories(setup.workDirectory());
      work = Files.createTempDirectory(setup.workDirectory(), "ofe-assess-");
    } catch (IOException e) {
      throw new UncheckedIOException("cannot create the work directory of the assessment", e);
    }
    try {
      return run(order, plan.value(), bound.value(), reportId, work);
    } finally {
      delete(work);
    }
  }

  private EngineValidation<IssuedReport> run(
      Order order, Plan plan, Bound bound, String reportId, Path work) {
    CheckExecutor executor = new CheckExecutor(setup.registry(), setup.execution(), setup.clock());
    Instant startedAt = setup.clock().instant();
    Validation<List<StatementResult>> results =
        executor.execute(bound.snapshot(), plan.statements(), work);
    Instant endedAt = setup.clock().instant();
    if (!results.isValid()) {
      return rejected(statementViolations(results.violations(), plan));
    }
    List<AssertionRecord> records = new ArrayList<>();
    for (StatementResult result : results.value()) {
      records.add(withoutEvidence(result.record()));
    }
    Instant signedAt = setup.clock().instant().truncatedTo(ChronoUnit.SECONDS);
    Assessment assessment = assessment(records, startedAt, endedAt);
    List<EvidenceItem> evidence = List.of(); // PROJ-8 adds evidence items
    FitnessReport body =
        body(bound.binding(), signedAt, assessment, records, evidence, order.corrects());

    // definition plug-in pass on the final report context (AC-22)
    ReportContext context = ReportContext.of(body);
    Set<String> replaced = new HashSet<>();
    SupportedDefinitions withPlugins = setup.registry().definitionsWithPlugins();
    for (int i = 0; i < records.size(); i++) {
      AssertionRecord record = records.get(i);
      SupportedDefinition supported = withPlugins.find(record.definition()).orElse(null);
      if (supported == null || supported.isGenericOnly()) {
        continue;
      }
      RecordCheck check = withPlugins.checkRecord(record, context);
      if (check instanceof RecordCheck.Excluded excluded) {
        List<String> codes =
            excluded.problems().stream().map(v -> v.code().name()).distinct().sorted().toList();
        LOG.warn(
            "report.plugin_rejected: record {}, check {}, violations {}",
            record.id(),
            setup.registry().find(record.definition()).map(RegisteredCheck::id).orElse("?"),
            codes);
        records.set(i, replace(record, codes));
        replaced.add(record.id());
      }
    }
    if (!replaced.isEmpty()) {
      evidence = keepReferenced(evidence, records);
      body = body(bound.binding(), signedAt, assessment, records, evidence, order.corrects());
    }

    validate(body, plan.profile(), replaced);
    IssuedReport issued = sign(body, reportId, signedAt);
    LOG.info("assess.issued: report {}, {} record(s)", reportId, records.size());
    return EngineValidation.valid(issued);
  }

  // ------------------------------------------------------------------------------------ corrects

  private List<EngineViolation> checkCorrects(@Nullable String corrects, String reportId) {
    if (corrects == null) {
      return List.of();
    }
    String base = setup.issuer().reportIdBase();
    String problem = null;
    if (!Uris.checkHttps(corrects, "/corrects").isValid()) {
      problem = "corrects must be an HTTPS URI";
    } else if (corrects.indexOf('#') >= 0) {
      problem = "corrects must not contain a fragment";
    } else if (!corrects.startsWith(base) || corrects.length() == base.length()) {
      problem = "corrects must be a report id of this issuer, starting with " + base;
    } else if (corrects.equals(reportId)) {
      problem = "corrects must differ from the id of the new report";
    }
    return problem == null
        ? List.of()
        : List.of(
            EngineViolation.of(
                OfeCode.INVALID_CORRECTS, EngineViolation.ORDER, "/corrects", problem));
  }

  // ------------------------------------------------------------------------------------ plan

  private EngineValidation<Plan> plan(Order order, byte @Nullable [] profileFile) {
    ArtifactRef ref = order.profile();
    if (ref == null) {
      List<CheckStatement> statements = new ArrayList<>();
      for (OrderStatement s : order.statements()) {
        statements.add(statement(s.id(), s.definition(), s.parameters()));
      }
      return EngineValidation.valid(new Plan(statements, null, EngineViolation.ORDER));
    }
    EngineValidation<FitnessProfile> profile = resolveProfile(ref, profileFile);
    if (!profile.isValid()) {
      return EngineValidation.invalid(profile.violations());
    }
    List<CheckStatement> statements = new ArrayList<>();
    for (Requirement requirement : profile.value().requirements()) {
      statements.add(
          statement(
              requirement.id(),
              requirement.statement().definition(),
              requirement.statement().parameters()));
    }
    return EngineValidation.valid(new Plan(statements, profile.value(), EngineViolation.PROFILE));
  }

  /** A statement; without a registered check always a test record (the condition is not read). */
  private CheckStatement statement(String id, ArtifactRef definition, JsonObject parameters) {
    CheckConfiguration configuration = setup.checkConfiguration();
    JsonObject entry =
        configuration == null
            ? null
            : setup
                .registry()
                .find(definition)
                .map(check -> configuration.entry(check.id()))
                .orElse(null);
    return new CheckStatement(id, RecordKind.TEST, definition, parameters, entry);
  }

  private EngineValidation<FitnessProfile> resolveProfile(
      ArtifactRef ref, byte @Nullable [] profileFile) {
    List<ArtifactResolver> resolvers = new ArrayList<>();
    if (profileFile != null) {
      byte[] bytes = profileFile.clone();
      resolvers.add(wanted -> ArtifactResolver.Lookup.found(new ByteArrayInputStream(bytes)));
    }
    resolvers.addAll(setup.artifactDirectories().resolvers());
    if (resolvers.isEmpty()) {
      return orderViolation(
          OfeCode.ARTIFACT_NOT_FOUND.name(),
          "/profile",
          "profile "
              + ref.id()
              + " is not available: no artifact directory is configured and no profile file is"
              + " given");
    }
    Resolution resolution;
    try {
      resolution = VerifiedResolution.of(resolvers).resolve(ref);
    } catch (OffException e) {
      return orderViolation(
          OfeCode.ARTIFACT_NOT_FOUND.name(),
          "/profile",
          "profile " + ref.id() + " cannot be read from the artifact directories");
    }
    byte[] bytes;
    switch (resolution) {
      case Resolution.Verified verified -> bytes = verified.bytes();
      case Resolution.DigestMismatch mismatch -> {
        return orderViolation(
            ViolationCode.DIGEST_MISMATCH.name(),
            "/profile/digest",
            "the profile does not match the digest of its reference (actual sha-256 "
                + mismatch.actual().value()
                + ")");
      }
      case Resolution.ResourceLimit limit -> {
        return orderViolation(
            ViolationCode.RESOURCE_LIMIT.name(),
            "/profile",
            "the profile is larger than " + limit.maxBytes() + " bytes");
      }
      case Resolution.NotFound notFound -> {
        return orderViolation(
            OfeCode.ARTIFACT_NOT_FOUND.name(),
            "/profile",
            "profile " + ref.id() + " is in none of the artifact directories");
      }
    }
    Validation<FitnessProfile> read = FitnessProfile.read(bytes);
    if (!read.isValid()) {
      return EngineValidation.of(read, EngineViolation.PROFILE);
    }
    FitnessProfile profile = read.value();
    if (profile.requiredExtensions() != null) {
      return EngineValidation.invalid(
          new EngineViolation(
              ViolationCode.UNSUPPORTED_EXTENSION.name(),
              EngineViolation.PROFILE,
              "/requiredExtensions",
              "the OFE supports no extension"));
    }
    if (!profile.id().equals(ref.id())) {
      return orderViolation(
          OfeCode.PROFILE_ID_MISMATCH.name(),
          "/profile/id",
          "the profile matches the digest but its id is " + profile.id());
    }
    return EngineValidation.valid(profile);
  }

  private static <T> EngineValidation<T> orderViolation(
      String code, String pointer, String message) {
    return EngineValidation.invalid(
        new EngineViolation(code, EngineViolation.ORDER, pointer, message));
  }

  /** Moves the execution API's pointers ({@code /<i>/…}) into the order or the profile. */
  private static List<EngineViolation> statementViolations(List<Violation> violations, Plan plan) {
    List<EngineViolation> out = new ArrayList<>();
    for (Violation v : violations) {
      String pointer = v.pointer();
      int slash = pointer.indexOf('/', 1);
      String index = slash < 0 ? pointer.substring(1) : pointer.substring(1, slash);
      String rest = slash < 0 ? "" : pointer.substring(slash);
      String moved;
      if (plan.profile() == null) {
        moved = "/statements/" + index + rest;
      } else if (rest.equals("/id") || rest.isEmpty()) {
        moved = "/requirements/" + index + rest;
      } else {
        moved = "/requirements/" + index + "/statement" + rest;
      }
      out.add(new EngineViolation(v.code().name(), plan.input(), moved, v.message()));
    }
    return out;
  }

  // ------------------------------------------------------------------------------------ snapshot

  /** The binding (verified or created) and what the checks read. */
  private record Bound(AssetBinding binding, CheckSnapshot snapshot) {}

  private EngineValidation<Bound> snapshot(OrderSnapshot snapshot) {
    AssetBinding binding = snapshot.binding();
    Path location = snapshot.location();
    if (binding == null) {
      EngineValidation<BindResult> bound =
          engine.bind(
              location, snapshot.assetId(), snapshot.representationId(), snapshot.snapshotId());
      if (!bound.isValid()) {
        return EngineValidation.invalid(bound.violations());
      }
      binding = bound.value().binding();
    } else {
      byte[] manifest = null;
      Path manifestFile = snapshot.manifest();
      if (manifestFile != null) {
        try {
          manifest = Files.readAllBytes(manifestFile);
        } catch (NoSuchFileException e) {
          return EngineValidation.invalid(
              EngineViolation.of(
                  BindingCode.NOT_FOUND,
                  EngineViolation.MANIFEST,
                  "",
                  "the manifest file does not exist"));
        } catch (IOException e) {
          return EngineValidation.invalid(
              EngineViolation.of(
                  BindingCode.UNREADABLE,
                  EngineViolation.MANIFEST,
                  "",
                  "the manifest file cannot be read (" + e.getClass().getSimpleName() + ")"));
        }
      }
      EngineValidation<VerificationResult> verified =
          engine.verifyBinding(location, binding, manifest);
      if (!verified.isValid()) {
        return EngineValidation.invalid(verified.violations());
      }
      if (!verified.value().match()) {
        return EngineValidation.invalid(mismatch(verified.value()));
      }
    }
    if (binding.digestKind() == DigestKind.CONTENT) {
      return EngineValidation.valid(new Bound(binding, CheckSnapshot.file(location)));
    }
    List<String> files = new ArrayList<>();
    try {
      SnapshotScanner.scan(location).files().forEach(f -> files.add(f.path()));
    } catch (SnapshotException e) {
      return EngineValidation.invalid(
          EngineViolation.of(
              e.code(),
              EngineViolation.SNAPSHOT,
              e.path(),
              Objects.requireNonNullElse(e.getMessage(), "")));
    }
    return EngineValidation.valid(new Bound(binding, new CheckSnapshot(location, files)));
  }

  private static List<EngineViolation> mismatch(VerificationResult result) {
    ManifestDifferences differences = result.differences();
    if (differences == null) {
      return List.of(
          EngineViolation.of(
              OfeCode.BINDING_MISMATCH,
              EngineViolation.SNAPSHOT,
              "",
              "the data does not match the binding digest"));
    }
    List<EngineViolation> out = new ArrayList<>();
    differences
        .changed()
        .forEach(p -> out.add(difference(p, "the file differs from the bound manifest")));
    differences
        .added()
        .forEach(p -> out.add(difference(p, "the file is not in the bound manifest")));
    differences
        .removed()
        .forEach(p -> out.add(difference(p, "the file of the bound manifest is missing")));
    return out;
  }

  private static EngineViolation difference(String path, String message) {
    return EngineViolation.of(OfeCode.BINDING_MISMATCH, EngineViolation.SNAPSHOT, path, message);
  }

  // ------------------------------------------------------------------------------------ report

  /** Evidence references stay out of records until PROJ-8 adds evidence items. */
  private static AssertionRecord withoutEvidence(AssertionRecord r) {
    if (r.evidence().isEmpty()) {
      return r;
    }
    return new AssertionRecord(
        r.id(),
        r.kind(),
        r.definition(),
        r.parameters(),
        r.assertedBy(),
        r.result(),
        r.executionStatus(),
        r.value(),
        r.details(),
        List.of(),
        r.limitations());
  }

  private Assessment assessment(List<AssertionRecord> records, Instant startedAt, Instant endedAt) {
    CheckRegistry registry = setup.registry();
    Map<String, RegisteredCheck> used = new LinkedHashMap<>();
    for (AssertionRecord record : records) {
      registry.find(record.definition()).ifPresent(c -> used.put(c.id(), c));
    }
    List<Tool> tools = new ArrayList<>();
    tools.add(new Tool(OffEngineInfo.TOOL_ID, OffEngineInfo.version()));
    used.values().stream()
        .sorted(Comparator.comparing(RegisteredCheck::id))
        .forEach(c -> tools.add(new Tool(c.id(), c.version())));
    String issuer = setup.issuer().issuer();
    CheckConfiguration configuration = setup.checkConfiguration();
    Validation<Assessment> assessment =
        Assessment.builder()
            .id(issuer + (issuer.endsWith("/") ? "" : "/") + "runs/" + setup.ids().next())
            .operator(setup.issuer().operator())
            .mode(AssessmentMode.AUTOMATIC)
            .method(MethodDocument.v1().ref())
            .startedAt(startedAt.truncatedTo(ChronoUnit.SECONDS))
            .endedAt(endedAt.truncatedTo(ChronoUnit.SECONDS))
            .tools(tools)
            .configuration(configuration == null ? null : configuration.ref())
            .build();
    return required(assessment, "assessment");
  }

  private static FitnessReport body(
      AssetBinding subject,
      Instant issuedAt,
      Assessment assessment,
      List<AssertionRecord> records,
      List<EvidenceItem> evidence,
      @Nullable String corrects) {
    return required(
        FitnessReport.builder()
            .subject(subject)
            .scope(Scope.WHOLE)
            .coverage(Coverage.COMPLETE)
            .issuedAt(issuedAt)
            .assessment(assessment)
            .assertions(List.copyOf(records))
            .evidence(evidence)
            .corrects(corrects)
            .build(),
        "report body");
  }

  /** A record rejected by its plug-in, written exactly like PROJ-6's CHECK_OUTPUT_INVALID. */
  static AssertionRecord replace(AssertionRecord record, List<String> codes) {
    AssertionRecord.Builder builder =
        AssertionRecord.builder()
            .id(record.id())
            .kind(record.kind())
            .definition(record.definition())
            .parameters(record.parameters())
            .evidence(List.of())
            .limitations(List.of(Limitations.line(OfeCode.CHECK_OUTPUT_INVALID, codes)));
    if (record.kind() == RecordKind.TEST) {
      builder.result(new TestResult(Outcome.CANT_TELL, ResultReason.EXECUTION_ERROR));
    } else {
      builder.executionStatus(ExecutionStatus.ERROR);
    }
    return required(builder.build(), "replacement record");
  }

  /** Drops evidence items that no record references any more (those of replaced records). */
  static List<EvidenceItem> keepReferenced(
      List<EvidenceItem> evidence, List<AssertionRecord> records) {
    Set<String> referenced = new HashSet<>();
    records.forEach(r -> referenced.addAll(r.evidence()));
    return evidence.stream().filter(e -> referenced.contains(e.id())).toList();
  }

  /** AC-16: the complete record checks and the profile match before anything is signed. */
  private void validate(
      FitnessReport body, @Nullable FitnessProfile profile, Set<String> replaced) {
    Set<String> problems = new TreeSet<>();
    ReportContext context = ReportContext.of(body);
    CheckRegistry registry = setup.registry();
    for (AssertionRecord record : body.assertions()) {
      if (registry.find(record.definition()).isEmpty()) {
        continue;
      }
      List<Violation> found =
          replaced.contains(record.id())
              // a replacement carries no check output; the plug-in judged that output already
              ? GenericChecks.check(registry.genericDefinitions(), record)
              : registry.definitionsWithPlugins().checkRecord(record, context).problems();
      found.forEach(v -> problems.add(record.id() + ": " + v.code().name()));
    }
    if (profile != null) {
      List<Requirement> requirements = profile.requirements();
      List<AssertionRecord> records = body.assertions();
      if (records.size() != requirements.size()) {
        problems.add("PROFILE_MATCH: record count");
      } else {
        for (int i = 0; i < records.size(); i++) {
          AssertionRecord record = records.get(i);
          Requirement requirement = requirements.get(i);
          if (!record.id().equals(requirement.id())
              || !record.definition().equals(requirement.statement().definition())
              || !Jcs.parametersEqual(record.parameters(), requirement.statement().parameters())) {
            problems.add("PROFILE_MATCH: " + JsonPointer.append("/requirements", i));
          }
        }
      }
    }
    if (!problems.isEmpty()) {
      LOG.error("report.invalid: {}", problems);
      throw new IllegalStateException(
          "the report failed its final validation; nothing was signed (" + problems + ")");
    }
  }

  private IssuedReport sign(FitnessReport body, String reportId, Instant signedAt) {
    String issuer = setup.issuer().issuer();
    Instant validUntil =
        setup.issuer().validFor() == null ? null : setup.issuer().validFor().addTo(signedAt);
    Validation<IssuedReport> issued =
        ReportIssuer.issue(
            body,
            reportId,
            issuer,
            signedAt,
            validUntil,
            setup.signingKey().signer(),
            setup.signingKey().kid(),
            reportId);
    IssuedReport report = required(issued, "credential");
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(
            report.jws(),
            InMemoryKeyLookup.of(issuer, setup.signingKey().kid(), setup.signingKey().publicKey()));
    if (!verified.isValid() || !verified.value().credential().equals(report.credential())) {
      LOG.error(
          "report.self_verification_failed: report {}, violations {}",
          reportId,
          verified.violations().stream().map(v -> v.code().name()).toList());
      throw new IllegalStateException(
          "the signed report does not verify with the public key of the signing key");
    }
    return report;
  }

  private static <T> T required(Validation<T> validation, String what) {
    if (!validation.isValid()) {
      List<String> codes =
          validation.violations().stream()
              .map(v -> v.code().name() + " at " + v.pointer())
              .toList();
      LOG.error("report.invalid: {} {}", what, codes);
      throw new IllegalStateException(
          "the " + what + " is invalid; nothing was signed (" + codes + ")");
    }
    return validation.value();
  }

  // ------------------------------------------------------------------------------------ shared

  private EngineValidation<IssuedReport> rejected(List<EngineViolation> violations) {
    LOG.info(
        "assess.rejected: {}",
        violations.stream().map(EngineViolation::code).distinct().sorted().toList());
    return EngineValidation.invalid(violations);
  }

  private static void delete(Path dir) {
    try {
      Files.walkFileTree(
          dir,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                throws IOException {
              Files.deleteIfExists(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, @Nullable IOException e)
                throws IOException {
              Files.deleteIfExists(d);
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      LOG.warn("assess.cleanup_failed: {}", e.getClass().getSimpleName());
    }
  }
}
