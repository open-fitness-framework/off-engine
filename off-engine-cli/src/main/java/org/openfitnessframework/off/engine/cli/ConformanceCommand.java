package org.openfitnessframework.off.engine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.core.resolve.LocalDirectoryResolver;
import org.openfitnessframework.off.core.resolve.Resolution;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.engine.OffEngineInfo;
import org.openfitnessframework.off.engine.keys.SigningKey;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.registry.RegisteredCheck;
import org.openfitnessframework.off.engine.report.ReportSigning;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe conformance}: the adapter of the off-conformance suite (adapter protocol version 1,
 * class {@code core-issuer}). {@code info} describes the adapter, {@code sign} signs the report
 * body of an issuer case through the OFE's own key loading ({@code KeyStore}, PROJ-5) and signing
 * path ({@link ReportSigning}, PROJ-7).
 *
 * <p>Results go only to {@code --out}; stdout stays empty, diagnostics go to stderr. Exit codes as
 * the protocol defines: 0 a result was written, 2 usage error or invalid case content (missing
 * input, input not in the index, digest mismatch), 3 internal error.
 */
@Command(
    name = "conformance",
    description = "Adapter for the off-conformance suite (protocol version 1, class core-issuer).",
    subcommands = {ConformanceCommand.InfoCommand.class, ConformanceCommand.SignCommand.class})
final class ConformanceCommand {

  /** The adapter protocol version implemented. */
  static final int PROTOCOL_VERSION = 1;

  /** The only conformance class supported. */
  static final String CORE_ISSUER = "core-issuer";

  /** The adapter's name in {@code info}. */
  static final String NAME = "off-engine";

  private ConformanceCommand() {}

  /** {@code ofe conformance info --out <file>}: the {@code info} object (JCS). */
  @Command(
      name = "info",
      mixinStandardHelpOptions = true,
      versionProvider = Ofe.Version.class,
      description = {
        "Write the adapter's info object (JCS): name, version, protocol and specification"
            + " version, classes, extensions and the registry's definitions.",
        "Exit 0 on success, 2 on a usage or configuration error, 3 on an internal error."
      })
  static final class InfoCommand implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Mixin ConfigOptions options = new ConfigOptions();

    @Option(
        names = "--out",
        required = true,
        paramLabel = "<file>",
        description = "Where to write the info object.")
    Path out = Path.of("");

    @Override
    public Integer call() {
      // runs no checks: plug-in JARs are read as data only (PROJ-19 AC-5)
      CheckRegistry registry =
          CliSupport.checkRegistry(
              CliSupport.loadConfig(spec, options), PluginLoading.MANIFEST_ONLY);
      CliOutput.writeFile(out, CliOutput.jcs(info(registry)));
      return 0;
    }
  }

  /** The {@code info} object of the adapter protocol (section 6.5). */
  static JsonObject info(CheckRegistry registry) {
    TreeSet<ArtifactRef> definitions =
        new TreeSet<>(Comparator.comparing(ArtifactRef::id).thenComparing(r -> r.digest().value()));
    for (RegisteredCheck check : registry.checks()) {
      definitions.addAll(check.definitions());
    }
    List<JsonValue> supported = new ArrayList<>();
    definitions.forEach(ref -> supported.add(ref.toJson()));
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("name", new JsonString(NAME));
    members.put("version", new JsonString(OffEngineInfo.version()));
    members.put("protocolVersion", new JsonNumber(Integer.toString(PROTOCOL_VERSION)));
    members.put("specVersion", new JsonString(OffEngineInfo.SPEC_VERSION));
    members.put("classes", new JsonArray(List.of(new JsonString(CORE_ISSUER))));
    members.put("extensions", new JsonArray(List.of()));
    members.put("supportedDefinitions", new JsonArray(supported));
    // required by protocol version 1; the OFE adapter has no evaluator, so no generic support
    members.put("genericSupport", new JsonString("none"));
    return new JsonObject(members);
  }

  /** {@code ofe conformance sign --case <dir> --out <file>}: the compact JWS of an issuer case. */
  @Command(
      name = "sign",
      mixinStandardHelpOptions = true,
      versionProvider = Ofe.Version.class,
      description = {
        "Sign the report body of an off-conformance issuer case with the case's issuer, id,"
            + " validity, kid and test key; write the compact JWS (ASCII, no newline).",
        "Exit 0 when the JWS was written, 2 for a malformed case, 3 on an internal error."
      })
  static final class SignCommand implements Callable<Integer> {

    @Spec CommandSpec spec = CommandSpec.create();

    @Option(
        names = "--case",
        required = true,
        paramLabel = "<dir>",
        description = "The case directory (case.json and its artifact index).")
    Path caseDir = Path.of("");

    @Option(
        names = "--out",
        required = true,
        paramLabel = "<file>",
        description = "Where to write the JWS.")
    Path out = Path.of("");

    @Override
    public Integer call() {
      IssuerCase input = IssuerCase.read(caseDir);
      SigningKey key =
          CliSupport.orFail(
              CliSupport.keyStore(spec)
                  .loadCaseKey(input.privateKey(), Path.of("/inputs/privateKey"), input.kid()));
      Validation<IssuedReport> issued;
      try {
        issued =
            ReportSigning.sign(
                input.body(),
                input.id(),
                input.issuer(),
                input.validFrom(),
                input.validUntil(),
                key);
      } catch (IllegalArgumentException e) {
        throw new CaseException("the credential cannot be signed: " + e.getMessage());
      }
      if (!issued.isValid()) {
        throw CaseException.of("the credential fields are invalid", issued.violations());
      }
      CliOutput.writeFile(out, issued.value().jws());
      return 0;
    }
  }

  /** Invalid case content: exit 2 (an {@link IllegalArgumentException} for the exit mapper). */
  static final class CaseException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    CaseException(String message) {
      super(message);
    }

    static CaseException of(String message, List<Violation> violations) {
      return new CaseException(
          message
              + " ("
              + String.join(
                  ", ",
                  violations.stream().map(v -> v.code().name() + " at " + v.pointer()).toList())
              + ")");
    }
  }

  /**
   * The inputs of an issuer case: {@code inputs} of {@code case.json}, the report body and the
   * private key read through the case's artifact index and verified against their digests.
   */
  static final class IssuerCase {

    static final String CASE_FILE = "case.json";

    private final FitnessReport body;
    private final String id;
    private final String issuer;
    private final Instant validFrom;
    private final @Nullable Instant validUntil;
    private final String kid;
    private final byte[] privateKey;

    private IssuerCase(
        FitnessReport body,
        String id,
        String issuer,
        Instant validFrom,
        @Nullable Instant validUntil,
        String kid,
        byte[] privateKey) {
      this.body = body;
      this.id = id;
      this.issuer = issuer;
      this.validFrom = validFrom;
      this.validUntil = validUntil;
      this.kid = kid;
      this.privateKey = privateKey;
    }

    FitnessReport body() {
      return body;
    }

    String id() {
      return id;
    }

    String issuer() {
      return issuer;
    }

    Instant validFrom() {
      return validFrom;
    }

    @Nullable Instant validUntil() {
      return validUntil;
    }

    String kid() {
      return kid;
    }

    byte[] privateKey() {
      return privateKey.clone();
    }

    static IssuerCase read(Path dir) {
      Path file = dir.resolve(CASE_FILE);
      if (!Files.isRegularFile(file)) {
        throw new CaseException(CASE_FILE + " is missing in " + dir);
      }
      Validation<JsonValue> json = OffJson.parse(readLimited(file));
      if (!json.isValid()) {
        throw CaseException.of(CASE_FILE + " is not strict JSON", json.violations());
      }
      if (!(json.value() instanceof JsonObject object)) {
        throw new CaseException(CASE_FILE + " is not a JSON object");
      }
      if (!(object.members().get("inputs") instanceof JsonObject inputs)) {
        throw new CaseException(CASE_FILE + ": the member inputs is missing or not an object");
      }
      Path indexDir = indexDirectory(dir, inputs);
      if (!Files.isRegularFile(indexDir.resolve(LocalDirectoryResolver.INDEX_FILE))) {
        throw new CaseException("the artifact index of the case is missing");
      }
      Validation<LocalDirectoryResolver> resolver = LocalDirectoryResolver.open(indexDir);
      if (!resolver.isValid()) {
        throw CaseException.of("the artifact index of the case is invalid", resolver.violations());
      }
      VerifiedResolution resolution = VerifiedResolution.of(resolver.value());

      byte[] bodyBytes = bytes(resolution, ref(inputs, "reportBody"), "reportBody");
      Validation<FitnessReport> body = FitnessReport.read(bodyBytes);
      if (!body.isValid()) {
        throw CaseException.of("/inputs/reportBody is not a valid report body", body.violations());
      }
      byte[] key = bytes(resolution, ref(inputs, "privateKey"), "privateKey");
      String until = optionalString(inputs, "validUntil");
      return new IssuerCase(
          body.value(),
          string(inputs, "id"),
          string(inputs, "issuer"),
          time(string(inputs, "validFrom"), "validFrom"),
          until == null ? null : time(until, "validUntil"),
          string(inputs, "kid"),
          key);
    }

    private static byte[] readLimited(Path file) {
      // one byte more than the strict reader accepts, so a huge file is rejected by the parser
      try (InputStream in = Files.newInputStream(file)) {
        return in.readNBytes(JsonLimits.DEFAULTS.maxDocumentBytes() + 1);
      } catch (IOException e) {
        throw new CaseException(
            CASE_FILE + " cannot be read (" + e.getClass().getSimpleName() + ")");
      }
    }

    /** {@code inputs.artifacts}: a confined relative path ending in {@code artifacts.json}. */
    private static Path indexDirectory(Path dir, JsonObject inputs) {
      JsonValue value = inputs.members().get("artifacts");
      if (value == null) {
        return dir;
      }
      if (!(value instanceof JsonString text)) {
        throw new CaseException("/inputs/artifacts is not a string");
      }
      String[] segments = text.value().split("/", -1);
      boolean confined = !text.value().contains("\\") && !text.value().contains(":");
      for (String segment : segments) {
        confined &= !segment.isEmpty() && !segment.equals(".") && !segment.equals("..");
      }
      if (!confined || !segments[segments.length - 1].equals(LocalDirectoryResolver.INDEX_FILE)) {
        throw new CaseException(
            "/inputs/artifacts must be a relative path to a file named "
                + LocalDirectoryResolver.INDEX_FILE);
      }
      Path result = dir;
      for (int i = 0; i < segments.length - 1; i++) {
        result = result.resolve(segments[i]);
      }
      return result;
    }

    private static byte[] bytes(VerifiedResolution resolution, ArtifactRef ref, String name) {
      Resolution result = resolution.resolve(ref);
      if (result instanceof Resolution.Verified verified) {
        return verified.bytes();
      }
      throw new CaseException(
          "/inputs/"
              + name
              + " "
              + ref.id()
              + " cannot be resolved from the case's artifact index: "
              + result.getClass().getSimpleName());
    }

    private static ArtifactRef ref(JsonObject inputs, String name) {
      JsonValue value = inputs.members().get(name);
      if (value == null) {
        throw new CaseException("the member /inputs/" + name + " is missing");
      }
      Validation<ArtifactRef> ref = ArtifactRef.read(value);
      if (!ref.isValid()) {
        throw CaseException.of("/inputs/" + name + " is not an ArtifactRef", ref.violations());
      }
      return ref.value();
    }

    private static String string(JsonObject inputs, String name) {
      String value = optionalString(inputs, name);
      if (value == null) {
        throw new CaseException("the member /inputs/" + name + " is missing");
      }
      return value;
    }

    private static @Nullable String optionalString(JsonObject inputs, String name) {
      JsonValue value = inputs.members().get(name);
      if (value == null) {
        return null;
      }
      if (!(value instanceof JsonString text)) {
        throw new CaseException("/inputs/" + name + " is not a string");
      }
      return text.value();
    }

    private static Instant time(String text, String name) {
      Validation<Instant> time = Timestamps.parse(text, "/inputs/" + name);
      if (!time.isValid()) {
        throw CaseException.of("/inputs/" + name + " is not a timestamp", time.violations());
      }
      return time.value();
    }
  }
}
