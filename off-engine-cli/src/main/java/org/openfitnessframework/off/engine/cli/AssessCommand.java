package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.UuidV7Generator;
import org.openfitnessframework.off.engine.evidence.StoredEvidence;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.AssessmentResult;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.report.BindingOrigin;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe assess}: turns an order into a signed fitness report. Calls {@link
 * OffEngine#assess(Order, byte[])} and nothing else; the shortcut options only build the same JSON
 * order an order file contains.
 *
 * <p>Output: the compact JWS to stdout or {@code --out}; {@code --decoded} writes the signed
 * credential (JCS) instead. A short summary goes to stderr, with {@code --json} as one JSON
 * document. With evidence on ({@code evidenceBaseUrl}), {@code --evidence-dir} is required and
 * receives the report's evidence files before the report is written. Exit 0 whenever a report was
 * issued, whatever its outcomes; 2 for an invalid order, profile, binding mismatch or configuration
 * (also {@code EVIDENCE_DIR_REQUIRED}, before any check runs); 3 for an internal error, an
 * oversized report ({@code REPORT_TOO_LARGE}) or an evidence store failure.
 */
@Command(
    name = "assess",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Assess a snapshot against a fitness profile or explicit statements and issue a signed"
          + " report.",
      "Give an order file (--order) or the shortcuts (--profile / --profile-file, --data,"
          + " --binding, --manifest and the ids). Orders may name data at https URLs; it is"
          + " downloaded under the --download-… controls and verified before any check runs.",
      "Exit 0 when a report was issued (whatever its outcomes), 2 on invalid input, 3 on an"
          + " internal error."
    })
final class AssessCommand implements Callable<Integer> {

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin ConfigOptions options = new ConfigOptions();

  @Option(
      names = "--order",
      paramLabel = "<file>",
      description = "The order file (format https://open-fitness-framework.org/ofe/order/v1).")
  @Nullable Path orderFile;

  @Option(
      names = "--profile",
      paramLabel = "<ref>",
      description =
          "The profile's ArtifactRef as JSON, e.g. {\"id\":…,\"digest\":{\"algorithm\":"
              + "\"sha-256\",\"value\":…}}; resolved from the artifact directories.")
  @Nullable String profile;

  @Option(
      names = "--profile-file",
      paramLabel = "<file>",
      description =
          "A profile file, asked before the artifact directories; alone it pins itself (its id,"
              + " SHA-256 of its bytes).")
  @Nullable Path profileFile;

  @Option(
      names = "--data",
      paramLabel = "<path>",
      description = "The file or directory with the data.")
  @Nullable Path data;

  @Option(
      names = "--binding",
      paramLabel = "<file>",
      description = "The asset binding to verify the data against before any check runs.")
  @Nullable Path binding;

  @Option(
      names = "--manifest",
      paramLabel = "<file>",
      description = "The bound manifest of a manifest binding (lists every difference).")
  @Nullable Path manifest;

  @Option(names = "--asset-id", paramLabel = "<uri>", description = "Without --binding: assetId.")
  @Nullable String assetId;

  @Option(
      names = "--representation-id",
      paramLabel = "<uri>",
      description = "Without --binding: representationId.")
  @Nullable String representationId;

  @Option(
      names = "--snapshot-id",
      paramLabel = "<uri>",
      description = "Without --binding: snapshotId.")
  @Nullable String snapshotId;

  @Option(
      names = "--corrects",
      paramLabel = "<uri>",
      description = "The id of an earlier report of this issuer that this report corrects.")
  @Nullable String corrects;

  @Option(
      names = "--out",
      paramLabel = "<file>",
      description = "Write the report to this file instead of stdout.")
  @Nullable Path out;

  @Option(
      names = "--decoded",
      description = "Write the readable credential (the signed payload, JCS) instead of the JWS.")
  boolean decoded;

  @Option(
      names = "--evidence-dir",
      paramLabel = "<dir>",
      description =
          "Directory the report's evidence files are stored in as <sha256-hex> plus a"
              + " <sha256-hex>.json sidecar (write-once, created if missing); required when"
              + " evidenceBaseUrl is configured.")
  @Nullable Path evidenceDir;

  @Option(names = "--json", description = "Write the summary to stderr as one JSON document.")
  boolean json;

  @Override
  public Integer call() {
    PrintWriter err = spec.commandLine().getErr();
    String usage = usageProblem();
    if (usage != null) {
      err.println("ofe: " + usage);
      err.flush();
      return Ofe.EXIT_USAGE;
    }
    Ofe root = CliSupport.root(spec);
    EffectiveConfig config = CliSupport.loadConfig(spec, options);
    // the CLI runs checks in its own process (PROJ-19 AC-18: plug-in code runs here, and says so)
    CheckRegistry registry = CliSupport.checkRegistry(config, PluginLoading.LOAD_CLASSES);
    CliSupport.warnPluginsInProcess(registry);
    AssessmentSetup setup =
        CliSupport.orFail(
            AssessmentSetup.load(
                config,
                registry,
                CliSupport.keyStore(spec),
                root.clock(),
                new UuidV7Generator(root.clock(), root.random()),
                Path.of(System.getProperty("java.io.tmpdir")),
                evidenceDir));
    if (evidenceDir != null && !setup.evidence().isOn()) {
      err.println(
          "ofe: warning: --evidence-dir is ignored because evidence is off (evidenceBaseUrl is"
              + " not configured); nothing is written there");
      err.flush();
    }
    OffEngine engine = OffEngine.create(setup);

    byte[] profileBytes =
        profileFile == null ? null : CliOutput.readFile(profileFile, "--profile-file");
    EngineValidation<Order> order = readOrder(engine, profileBytes);
    if (!order.isValid()) {
      CliOutput.printViolations(err, order.violations(), snapshotLabel());
      return Ofe.EXIT_USAGE;
    }
    EngineValidation<AssessmentResult> result = engine.assess(order.value(), profileBytes);
    if (!result.isValid()) {
      CliOutput.printViolations(err, result.violations(), snapshotLabel());
      return Ofe.EXIT_USAGE;
    }
    AssessmentResult outcome = result.value();
    IssuedReport report = outcome.report();
    byte[] bytes = decoded ? CliOutput.jcs(report.credential().toJson()) : report.jws();
    if (out != null) {
      CliOutput.writeFile(out, bytes);
    } else {
      CliOutput.write(root.stdout(), bytes);
    }
    if (json) {
      err.println(new String(CliOutput.jcs(summaryJson(outcome)), StandardCharsets.UTF_8));
    } else {
      err.print(summaryText(outcome));
    }
    err.flush();
    return 0;
  }

  private @Nullable String usageProblem() {
    boolean shortcuts =
        profile != null
            || data != null
            || binding != null
            || manifest != null
            || assetId != null
            || representationId != null
            || snapshotId != null
            || corrects != null;
    if (orderFile != null && shortcuts) {
      return "--order cannot be combined with --profile, --data, --binding, --manifest, the id"
          + " options or --corrects";
    }
    if (orderFile == null && data == null) {
      return "give an order (--order <file>) or the data (--data <path>) with a profile";
    }
    if (orderFile == null && profile == null && profileFile == null) {
      return "--profile <ref> or --profile-file <file> is required with --data";
    }
    return null;
  }

  private String snapshotLabel() {
    return data != null ? "\"" + data + "\"" : "the snapshot";
  }

  private EngineValidation<Order> readOrder(OffEngine engine, byte @Nullable [] profileBytes) {
    if (orderFile != null) {
      Path absolute = orderFile.toAbsolutePath();
      Path folder = absolute.getParent() == null ? absolute : absolute.getParent();
      return Order.read(CliOutput.readFile(orderFile, "--order"), folder);
    }
    Map<String, JsonValue> order = new LinkedHashMap<>();
    order.put("format", new JsonString(OrderFormat.ID));
    Map<String, JsonValue> snapshot = new LinkedHashMap<>();
    if (binding != null) {
      Validation<JsonValue> parsed = OffJson.parse(CliOutput.readFile(binding, "--binding"));
      if (!parsed.isValid()) {
        return EngineValidation.invalid(
            parsed.violations().stream()
                .map(v -> EngineViolation.of(v, EngineViolation.BINDING))
                .toList());
      }
      snapshot.put("binding", parsed.value());
    }
    putString(snapshot, "assetId", assetId);
    putString(snapshot, "representationId", representationId);
    putString(snapshot, "snapshotId", snapshotId);
    snapshot.put("location", location(java.util.Objects.requireNonNull(data, "data")));
    if (manifest != null) {
      snapshot.put("manifest", location(manifest));
    }
    order.put("snapshot", new JsonObject(snapshot));
    if (profile != null) {
      Validation<JsonValue> ref = OffJson.parse(profile.getBytes(StandardCharsets.UTF_8));
      if (!ref.isValid()) {
        return EngineValidation.invalid(
            ref.violations().stream()
                .map(v -> new EngineViolation(v.code().name(), "--profile", "", v.message()))
                .toList());
      }
      order.put("profile", ref.value());
    } else if (profileBytes != null) {
      EngineValidation<ArtifactRef> ref = engine.profileRef(profileBytes);
      if (!ref.isValid()) {
        return EngineValidation.invalid(ref.violations());
      }
      order.put("profile", ref.value().toJson());
    }
    putString(order, "corrects", corrects);
    return Order.read(new JsonObject(order), Path.of("").toAbsolutePath());
  }

  private static JsonObject location(Path path) {
    return new JsonObject(
        Map.of("path", new JsonString(path.toAbsolutePath().normalize().toString())));
  }

  private static void putString(Map<String, JsonValue> map, String name, @Nullable String value) {
    if (value != null) {
      map.put(name, new JsonString(value));
    }
  }

  // ------------------------------------------------------------------------------ summary

  /** Record counts per outcome (tests) and per execution status (measurements), spec names. */
  private static Map<String, Integer> counts(IssuedReport report) {
    Map<String, Integer> counts = new TreeMap<>();
    List<AssertionRecord> records = report.credential().offReport().assertions();
    for (AssertionRecord record : records) {
      String key =
          record.result() != null
              ? record.result().outcome().specName()
              : java.util.Objects.requireNonNull(record.executionStatus()).specName();
      counts.merge(key, 1, Integer::sum);
    }
    return counts;
  }

  private static String summaryText(AssessmentResult outcome) {
    IssuedReport report = outcome.report();
    StringBuilder text = new StringBuilder();
    text.append("Issued report ").append(report.ref().id()).append('\n');
    text.append("  jws digest: sha-256 ").append(report.ref().digest().value()).append('\n');
    text.append("  binding:    ").append(originText(outcome.bindingOrigin())).append('\n');
    text.append("  records:    ")
        .append(report.credential().offReport().assertions().size())
        .append('\n');
    counts(report)
        .forEach((k, v) -> text.append("    ").append(k).append(": ").append(v).append('\n'));
    text.append("  evidence:   ")
        .append(report.credential().offReport().evidence().size())
        .append(" item(s), ")
        .append(outcome.evidence().size())
        .append(" file(s) stored\n");
    return text.toString();
  }

  private static String originText(BindingOrigin origin) {
    return switch (origin) {
      case VERIFIED -> "given in the order, verified against the data";
      case COMPUTED -> "computed from the data (the order has no binding)";
      case COMPUTED_FROM_DOWNLOAD -> "computed from the downloaded data (the order has no binding)";
    };
  }

  private static JsonValue summaryJson(AssessmentResult outcome) {
    IssuedReport report = outcome.report();
    Map<String, JsonValue> counts = new LinkedHashMap<>();
    counts(report).forEach((k, v) -> counts.put(k, new JsonNumber(Integer.toString(v))));
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("reportId", new JsonString(report.credential().id()));
    members.put("report", report.ref().toJson());
    members.put(
        "records",
        new JsonNumber(Integer.toString(report.credential().offReport().assertions().size())));
    members.put("recordsByResult", new JsonObject(counts));
    members.put("binding", outcome.binding().toJson());
    members.put("bindingOrigin", new JsonString(outcome.bindingOrigin().label()));
    List<JsonValue> files = new ArrayList<>();
    for (StoredEvidence file : outcome.evidence()) {
      Map<String, JsonValue> entry = new LinkedHashMap<>();
      entry.put("digest", file.digest().toJson());
      entry.put("mediaType", new JsonString(file.mediaType()));
      entry.put("size", new JsonNumber(Long.toString(file.size())));
      entry.put("path", new JsonString(file.path().toString()));
      files.add(new JsonObject(entry));
    }
    members.put("evidence", new JsonArray(files));
    return new JsonObject(members);
  }
}
