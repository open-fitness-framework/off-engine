package org.openfitnessframework.off.engine.cli;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.LogUrls;
import org.openfitnessframework.off.engine.publish.Publication;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.publish.Publisher;
import org.openfitnessframework.off.engine.publish.ReportParts;
import org.openfitnessframework.off.engine.publish.RetryPolicy;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe publish}: publishes one report and its evidence to the OFF Catalogue (PROJ-17 AC-15 to
 * AC-18).
 *
 * <p>Before any request it checks that the report is a compact JWS of a fitness report credential
 * and that every evidence file the report lists is in {@code --evidence-dir} with the pinned digest
 * and a sidecar with {@code mediaType}. Then it checks the token with {@code GET v1/publisher} and
 * publishes: every evidence file first, the report last. Transient failures are repeated for {@code
 * --retry-for} (default {@code PT2M}).
 *
 * <p>Exit codes: {@code 0} published (every part stored or already there), {@code 1} the OFC
 * refused a part or the token has no publisher role, {@code 2} invalid input or configuration,
 * {@code 3} internal error, {@code 4} the OFC is still unavailable after the retries.
 */
@Command(
    name = "publish",
    mixinStandardHelpOptions = true,
    versionProvider = Ofe.Version.class,
    description = {
      "Publish a report and its evidence to the OFF Catalogue (OFC): every evidence file first,"
          + " the report last.",
      "Needs the OFC's base URL (--ofc) and a token file (--token-file) with a gateway token that"
          + " has the publisher role. Transient failures are retried for --retry-for.",
      "Exit 0 published, 1 refused by the OFC, 2 invalid input or configuration, 3 internal"
          + " error, 4 the OFC is still unavailable."
    })
final class PublishCommand implements Callable<Integer> {

  /** Exit code: the OFC refused a part, or the token has no publisher role. */
  static final int EXIT_REFUSED = 1;

  /** Exit code: the OFC is still unavailable after the retries. */
  static final int EXIT_UNAVAILABLE = 4;

  /** Time limit of the publisher check. */
  static final Duration CHECK_TIMEOUT = Duration.ofSeconds(30);

  @Spec CommandSpec spec = CommandSpec.create();

  @Option(
      names = "--report",
      required = true,
      paramLabel = "<file>",
      description = "The report, a compact JWS (as written by ofe assess).")
  @Nullable Path report;

  @Option(
      names = "--evidence-dir",
      paramLabel = "<dir>",
      description =
          "Directory with the report's evidence files as <sha256-hex> plus <sha256-hex>.json"
              + " (the --evidence-dir of ofe assess); required when the report lists evidence.")
  @Nullable Path evidenceDir;

  @Option(
      names = "--ofc",
      paramLabel = "<url>",
      description =
          "Base URL of the OFC, https, ending with / (file: ofc.baseUrl, environment:"
              + " OFE_OFC_BASE_URL).")
  @Nullable String ofc;

  @Option(
      names = "--token-file",
      paramLabel = "<file>",
      description =
          "File with the bearer token for the OFC, mode 0600 (file: ofc.tokenFile, environment:"
              + " OFE_OFC_TOKEN_FILE). An OFE_OFC_PUBLISH_TOKEN variable is refused.")
  @Nullable String tokenFile;

  @Option(
      names = "--ofc-ca-file",
      paramLabel = "<file>",
      description =
          "PEM file with extra CA certificates trusted for the OFC (file: ofc.caFile, environment:"
              + " OFE_OFC_CA_FILE).")
  @Nullable String caFile;

  @Option(
      names = "--retry-for",
      paramLabel = "<duration>",
      description =
          "How long transient failures are retried, default PT2M (file: ofc.retryFor,"
              + " environment: OFE_OFC_RETRY_FOR).")
  @Nullable String retryFor;

  @Option(
      names = "--config",
      paramLabel = "<file>",
      description = "YAML configuration file (environment: OFE_CONFIG).")
  @Nullable String configFile;

  @Option(names = "--json", description = "Write the result to stdout as one JSON document.")
  boolean json;

  @Override
  public Integer call() throws InterruptedException {
    Ofe root = CliSupport.root(spec);
    Problem variable = PublishSettings.tokenVariableProblem(root.environment());
    if (variable != null) {
      throw new ProblemsException(List.of(variable));
    }
    PublishSettings settings = settings();
    Path reportFile = java.util.Objects.requireNonNull(report, "report");
    ReportParts parts =
        CliSupport.orFail(
            ReportParts.read(CliOutput.readFile(reportFile, "--report"), evidenceDir));
    List<Problem> gaps = parts.gaps();
    if (!gaps.isEmpty()) {
      throw new ProblemsException(gaps);
    }
    warnEvidenceUrls(parts, settings);

    Clock clock = Clock.systemUTC();
    Instant deadline = clock.instant().plus(settings.retryFor());
    try (Publisher publisher = new Publisher(settings, clock)) {
      Integer refused = checkPublisher(publisher, parts, clock, deadline);
      if (refused != null) {
        return refused;
      }
      Publication publication =
          new Publication(
              publisher, () -> Checked.ok(parts), parts.digest(), null, deadline, clock);
      Publication.Step step = publication.step();
      while (step instanceof Publication.Retry retry) {
        Thread.sleep(retry.delay().toMillis());
        step = publication.step();
      }
      Publication.Outcome outcome = ((Publication.Done) step).outcome();
      return print(outcome.status(), outcome.code(), outcome.parts(), outcome.url(), settings);
    }
  }

  private PublishSettings settings() {
    ConfigOptions options = new ConfigOptions();
    options.configFile = configFile;
    put(options, ConfigKey.OFC_BASE_URL, ofc);
    put(options, ConfigKey.OFC_TOKEN_FILE, tokenFile);
    put(options, ConfigKey.OFC_CA_FILE, caFile);
    put(options, ConfigKey.OFC_RETRY_FOR, retryFor);
    EffectiveConfig config = CliSupport.loadConfig(spec, options);
    Optional<PublishSettings> settings =
        CliSupport.orFail(PublishSettings.from(config, PublishSettings.PUBLISH_RETRY_FOR));
    if (settings.isEmpty()) {
      throw new ProblemsException(
          List.of(
              new Problem(
                  OfeCode.INVALID_OFC_BASE_URL,
                  "configuration",
                  "publish needs the OFC's base URL: --ofc <url> (ofc.baseUrl,"
                      + " OFE_OFC_BASE_URL)")));
    }
    return settings.get();
  }

  private static void put(ConfigOptions options, ConfigKey key, @Nullable String value) {
    if (value != null) {
      options.extra.put(key, value);
    }
  }

  /** AC-5: once per run, when an evidence link does not point at the OFC's copies. */
  private static void warnEvidenceUrls(ReportParts parts, PublishSettings settings) {
    String expected = settings.artifactBase();
    for (ReportParts.Evidence evidence : parts.evidence()) {
      if (!evidence.href().startsWith(expected)) {
        OfeEvent.PUBLISH_EVIDENCE_URL_MISMATCH
            .line()
            .with("evidenceUrl", LogUrls.of(evidence.href()))
            .with("ofcArtifacts", LogUrls.of(expected))
            .log();
        return;
      }
    }
  }

  /**
   * AC-16: the token must have the publisher role before anything is uploaded.
   *
   * @return the exit code when the run ends here, or {@code null} to publish
   */
  private @Nullable Integer checkPublisher(
      Publisher publisher, ReportParts parts, Clock clock, Instant deadline)
      throws InterruptedException {
    int attempt = 0;
    while (true) {
      Publisher.PublisherCheck check = publisher.checkPublisher(CHECK_TIMEOUT);
      if (check.check() == Publisher.Check.PUBLISHER) {
        return null;
      }
      String code = check.code() == null ? OfeCode.OFC_NOT_PUBLISHER.name() : check.code();
      if (!check.check().isTransient()) {
        return print(
            Publication.Status.REFUSED,
            OfeCode.OFC_NOT_PUBLISHER.name(),
            List.of(),
            null,
            publisher.settings());
      }
      attempt++;
      Duration wait = RetryPolicy.next(attempt, check.retryAfter(), clock.instant(), deadline);
      if (wait == null) {
        OfeEvent.PUBLISH_FAILED
            .line()
            .with("reportDigest", parts.digest())
            .with("code", code)
            .log();
        return print(Publication.Status.UNAVAILABLE, code, List.of(), null, publisher.settings());
      }
      OfeEvent.PUBLISH_RETRYING
          .line()
          .with("reportDigest", parts.digest())
          .with("attempt", attempt)
          .with("code", code)
          .with("waitMs", wait.toMillis())
          .log();
      Thread.sleep(wait.toMillis());
    }
  }

  private int print(
      Publication.Status status,
      @Nullable String code,
      List<Publisher.Part> parts,
      @Nullable String url,
      PublishSettings settings) {
    Ofe root = CliSupport.root(spec);
    String statusText =
        switch (status) {
          case PUBLISHED -> "published";
          case REFUSED -> "failed";
          case UNAVAILABLE -> "unavailable";
        };
    if (json) {
      Map<String, JsonValue> members = new LinkedHashMap<>();
      members.put("status", CliSupport.string(statusText));
      if (code != null) {
        members.put("code", CliSupport.string(code));
      }
      List<JsonValue> items = new ArrayList<>();
      for (Publisher.Part part : parts) {
        Map<String, JsonValue> item = new LinkedHashMap<>();
        item.put("type", CliSupport.string(part.type()));
        item.put(
            "digest",
            CliSupport.object(
                Map.of(
                    "algorithm", CliSupport.string("sha-256"),
                    "value", CliSupport.string(part.sha256()))));
        item.put("result", CliSupport.string(part.result().text()));
        if (part.code() != null) {
          item.put("code", CliSupport.string(part.code()));
        }
        items.add(new JsonObject(item));
      }
      members.put("parts", new JsonArray(items));
      if (url != null) {
        members.put("url", CliSupport.string(url));
      }
      CliOutput.write(root.stdout(), CliSupport.json(new JsonObject(members)) + "\n");
    } else {
      StringBuilder out = new StringBuilder();
      for (Publisher.Part part : parts) {
        out.append(part.type())
            .append(' ')
            .append(part.sha256())
            .append(' ')
            .append(part.result().text());
        if (part.code() != null) {
          out.append(' ').append(part.code());
        }
        out.append('\n');
      }
      if (url != null) {
        out.append("url ").append(url).append('\n');
      }
      CliOutput.write(root.stdout(), out.toString().getBytes(StandardCharsets.UTF_8));
    }
    PrintWriter err = spec.commandLine().getErr();
    switch (status) {
      case PUBLISHED -> {
        return 0;
      }
      case REFUSED -> {
        err.println(
            "ofe: "
                + code
                + ": "
                + (OfeCode.OFC_NOT_PUBLISHER.name().equals(code)
                    ? "the token has no publisher role at the OFC (GET v1/publisher); nothing was"
                        + " sent"
                    : "the OFC refused the publication; the report was not published"));
        err.flush();
        return EXIT_REFUSED;
      }
      default -> {
        err.println(
            "ofe: "
                + code
                + ": the OFC is still unavailable after "
                + settings.retryFor()
                + "; try again later");
        err.flush();
        return EXIT_UNAVAILABLE;
      }
    }
  }
}
