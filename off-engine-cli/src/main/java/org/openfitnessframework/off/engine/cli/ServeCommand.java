package org.openfitnessframework.off.engine.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.config.UuidV7Generator;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.LoadedKeys;
import org.openfitnessframework.off.engine.keys.SecretFile;
import org.openfitnessframework.off.engine.publish.LogUrls;
import org.openfitnessframework.off.engine.publish.PublishSettings;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.server.HealthSetup;
import org.openfitnessframework.off.engine.server.ManagementPortUnavailableException;
import org.openfitnessframework.off.engine.server.MetricsSetup;
import org.openfitnessframework.off.engine.server.OfeServer;
import org.openfitnessframework.off.engine.server.ServerConfig;
import org.openfitnessframework.off.engine.server.ServicePaths;
import org.openfitnessframework.off.engine.server.ServiceSettings;
import org.openfitnessframework.off.engine.server.ServiceSetup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe serve}: runs the HTTP service (PROJ-13) until the process is stopped.
 *
 * <p>Configuration: {@code PORT} (default 8080), {@code OFE_DATA_DIR}, {@code OFE_JOB_DIR}, the
 * issuer configuration with a signing key (required: the service signs reports and publishes the
 * JWKS), the check settings and the service settings (gateway, {@code publicBaseUrl}, {@code
 * checks.runner}, {@code runnerWait}, bind address, job limits). With {@code checks.runner=remote}
 * (the default) every check runs in the check runner ({@code ofe runner}, PROJ-14). Everything is
 * validated, the signing key loaded and its test signature verified, and the check registry loaded
 * before the service starts; any problem ends {@code serve} with exit code 2. {@code SIGTERM} stops
 * it gracefully.
 */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = {
      "Run the HTTP service (job API, JWKS, evidence) on $PORT (default 8080).",
      "Needs the issuer configuration with a signing key. Checks run in the check runner"
          + " (ofe runner, checks.runner=remote, the default) or, as an explicit opt-in, in this"
          + " process (checks.runner=local). Without a gateway it binds to 127.0.0.1 only.",
      "Environment: PORT, OFE_DATA_DIR, OFE_JOB_DIR, HEALTH_TOKEN_FILE and the OFE_…"
          + " configuration. With an OFC (--ofc, OFE_OFC_BASE_URL) every succeeded job's report"
          + " and evidence are published there in the background."
    })
final class ServeCommand implements Callable<Integer> {

  /** The settings that make up an issuer configuration (the check settings do not). */
  private static final Set<ConfigKey> ISSUER_KEYS =
      EnumSet.of(
          ConfigKey.ISSUER,
          ConfigKey.REPORT_ID_BASE,
          ConfigKey.OPERATOR,
          ConfigKey.VALID_FOR,
          ConfigKey.SIGNING_KEY,
          ConfigKey.KEY_HISTORY);

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin ConfigOptions options = new ConfigOptions();

  @Option(
      names = "--bind",
      paramLabel = "<address>",
      description =
          "Address to bind; default 0.0.0.0 with a gateway, 127.0.0.1 without (then only loopback"
              + " is allowed) (file: bind, environment: OFE_BIND).")
  @Nullable String bind;

  @Option(
      names = "--gateway-issuer",
      paramLabel = "<iss>",
      description = "Issuer of the gateway's tokens (file: gatewayIssuer, OFE_GATEWAY_ISSUER).")
  @Nullable String gatewayIssuer;

  @Option(
      names = "--gateway-audience",
      paramLabel = "<aud>",
      description =
          "Audience the gateway's tokens must name (file: gatewayAudience, OFE_GATEWAY_AUDIENCE).")
  @Nullable String gatewayAudience;

  @Option(
      names = "--gateway-jwks-url",
      paramLabel = "<url>",
      description =
          "URL of the gateway's JWKS, https (file: gatewayJwksUrl, OFE_GATEWAY_JWKS_URL).")
  @Nullable String gatewayJwksUrl;

  @Option(
      names = "--gateway-ca-file",
      paramLabel = "<file>",
      description =
          "PEM file with extra CA certificates trusted for the gateway's JWKS (file: gatewayCaFile,"
              + " environment: OFE_GATEWAY_CA_FILE).")
  @Nullable String gatewayCaFile;

  @Option(
      names = "--gateway-role-claim",
      paramLabel = "<claim>",
      description =
          "Claim with the submit role, default roles (file: gatewayRoleClaim,"
              + " OFE_GATEWAY_ROLE_CLAIM).")
  @Nullable String gatewayRoleClaim;

  @Option(
      names = "--gateway-role-value",
      paramLabel = "<role>",
      description =
          "Role that allows submitting jobs, default ofe:submit (file: gatewayRoleValue,"
              + " OFE_GATEWAY_ROLE_VALUE).")
  @Nullable String gatewayRoleValue;

  @Option(
      names = "--public-base-url",
      paramLabel = "<url>",
      description =
          "External base URL ending with /, https; required with a gateway (file: publicBaseUrl,"
              + " OFE_PUBLIC_BASE_URL).")
  @Nullable String publicBaseUrl;

  @Option(
      names = "--checks-runner",
      paramLabel = "<mode>",
      description =
          "Where checks run: remote (the check runner on run/runner.sock in the job directory, the"
              + " default) or local (in this process) (file: checksRunner, OFE_CHECKS_RUNNER).")
  @Nullable String checksRunner;

  @Option(
      names = "--runner-wait",
      paramLabel = "<duration>",
      description =
          "How long a job waits for a ready check runner, default PT5M (file: runnerWait,"
              + " OFE_RUNNER_WAIT).")
  @Nullable String runnerWait;

  @Option(
      names = "--health-token-file",
      paramLabel = "<file>",
      description =
          "File with the token for /health, mode 0600; without one /health always answers 401"
              + " (file: health.tokenFile, environment: HEALTH_TOKEN_FILE). A HEALTH_TOKEN"
              + " environment variable is refused.")
  @Nullable String healthTokenFile;

  @Option(
      names = "--ofc",
      paramLabel = "<url>",
      description =
          "Base URL of the OFF Catalogue, https, ending with /: publish every succeeded job's"
              + " report and evidence there (file: ofc.baseUrl, environment: OFE_OFC_BASE_URL).")
  @Nullable String ofc;

  @Option(
      names = "--token-file",
      paramLabel = "<file>",
      description =
          "File with the bearer token for the OFC, mode 0600, read before every attempt (file:"
              + " ofc.tokenFile, environment: OFE_OFC_TOKEN_FILE). An OFE_OFC_PUBLISH_TOKEN"
              + " variable is refused.")
  @Nullable String ofcTokenFile;

  @Option(
      names = "--ofc-ca-file",
      paramLabel = "<file>",
      description =
          "PEM file with extra CA certificates trusted for the OFC (file: ofc.caFile,"
              + " environment: OFE_OFC_CA_FILE).")
  @Nullable String ofcCaFile;

  @Option(
      names = "--retry-for",
      paramLabel = "<duration>",
      description =
          "How long transient publication failures are retried from the job's success, default"
              + " PT24H (file: ofc.retryFor, environment: OFE_OFC_RETRY_FOR).")
  @Nullable String ofcRetryFor;

  @Option(
      names = "--ofc-parallelism",
      paramLabel = "<n>",
      description =
          "Publications running at the same time, default 2 (file: ofc.parallelism, environment:"
              + " OFE_OFC_PARALLELISM).")
  @Nullable String ofcParallelism;

  @Option(
      names = "--job-queue-size",
      paramLabel = "<n>",
      description = "Largest number of queued jobs, default 100 (OFE_JOB_QUEUE_SIZE).")
  @Nullable String jobQueueSize;

  @Option(
      names = "--job-workers",
      paramLabel = "<n>",
      description = "Jobs running at the same time, default 2 (OFE_JOB_WORKERS).")
  @Nullable String jobWorkers;

  @Option(
      names = "--jobs-per-subject",
      paramLabel = "<n>",
      description =
          "Largest number of queued or running jobs per subject, default 10"
              + " (OFE_JOBS_PER_SUBJECT).")
  @Nullable String jobsPerSubject;

  @Option(
      names = "--job-retention",
      paramLabel = "<duration>",
      description = "How long finished jobs are kept, default PT24H (OFE_JOB_RETENTION).")
  @Nullable String jobRetention;

  @Option(
      names = "--shutdown-grace-period",
      paramLabel = "<duration>",
      description =
          "How long running jobs may finish after SIGTERM, default PT30S"
              + " (OFE_SHUTDOWN_GRACE_PERIOD).")
  @Nullable String shutdownGracePeriod;

  /** The service, ready to start. */
  record Prepared(ServerConfig config, ServiceSetup setup) {}

  @Override
  public Integer call() throws InterruptedException {
    Prepared prepared = prepare();
    OfeServer server;
    try {
      server = OfeServer.start(prepared.config(), prepared.setup());
    } catch (ManagementPortUnavailableException e) {
      // the management port is in use (PROJ-15 EC-4): a clear message and exit code 2
      throw new ProblemsException(
          java.util.List.of(
              new org.openfitnessframework.off.engine.Problem(
                  OfeCode.INVALID_CONFIG, "metrics.port", String.valueOf(e.getMessage()))));
    }
    CountDownLatch stopped = new CountDownLatch(1);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.close();
                  stopped.countDown();
                },
                "ofe-serve-shutdown"));
    stopped.await();
    return 0;
  }

  /**
   * Loads and checks everything the service needs; every problem ends {@code serve} with exit code
   * 2 before anything listens.
   */
  Prepared prepare() {
    refuseHealthTokenVariable();
    Problem ofcToken = PublishSettings.tokenVariableProblem(CliSupport.root(spec).environment());
    if (ofcToken != null) {
      throw new ProblemsException(List.of(ofcToken));
    }
    checkIssuerConfiguration();
    CheckRegistry registry = loadChecks();
    EffectiveConfig effective = config();
    configLoaded("serve", effective);
    ServiceSettings settings = CliSupport.orFail(ServiceSettings.from(effective));
    Ofe root = CliSupport.root(spec);
    ServerConfig env = ServerConfig.fromEnvironment(root.environment());
    MetricsSetup metrics =
        CliSupport.orFail(
            MetricsSetup.from(
                effective,
                env.port(),
                HealthSetup.version(root.environment()),
                HealthSetup.commit(root.environment()),
                RunnerHello.of(registry, null).registryDigest()));
    ServerConfig config =
        new ServerConfig(settings.bind(), env.port(), env.dataDirectory(), env.jobDirectory());
    IssuerConfig issuer = CliSupport.orFail(IssuerConfig.from(effective));
    if (issuer.signingKey() == null) {
      CliSupport.orFail(
          Checked.failed(
              OfeCode.INVALID_CONFIG,
              "configuration",
              "serve signs reports: a signing key is required (signingKey,"
                  + " OFE_SIGNING_KEY_FILE)"));
    }
    LoadedKeys keys = CliSupport.orFail(CliSupport.keyStore(spec).load(issuer));
    String healthToken = healthToken(effective);
    PublishSettings publish =
        CliSupport.orFail(PublishSettings.from(effective, PublishSettings.SERVE_RETRY_FOR))
            .orElse(null);
    AssessmentSetup setup =
        CliSupport.orFail(
            AssessmentSetup.load(
                effective,
                registry,
                CliSupport.keyStore(spec),
                root.clock(),
                new UuidV7Generator(root.clock(), root.random()),
                config.jobDirectory(),
                EvidenceStore.inDataDirectory(config.dataDirectory()).directory()));
    String evidenceBaseUrl = setup.evidence().baseUrl();
    ServicePaths paths =
        CliSupport.orFail(
            ServicePaths.from(settings.publicBaseUrl(), issuer.issuer(), evidenceBaseUrl));
    logDecisions(settings, issuer, evidenceBaseUrl, paths);
    if (publish != null
        && evidenceBaseUrl != null
        && !evidenceBaseUrl.equals(publish.artifactBase())) {
      // PROJ-17 AC-5: evidence links would not point at the OFC's copies; publishing goes on
      OfeEvent.PUBLISH_EVIDENCE_URL_MISMATCH
          .line()
          .with("evidenceUrl", LogUrls.of(evidenceBaseUrl))
          .with("ofcArtifacts", LogUrls.of(publish.artifactBase()))
          .log();
    }
    RemoteChecks runner = null;
    OffEngine engine;
    if (settings.checksRunner().equals(ServiceSettings.RUNNER_REMOTE)) {
      runner =
          RemoteChecks.start(
              config.jobDirectory(),
              RunnerHello.of(registry, setup.checkConfiguration()),
              settings.runnerWait(),
              root.clock());
      engine = OffEngine.create(setup, runner);
    } else {
      engine = OffEngine.create(setup);
    }
    KeyStore keyStore = CliSupport.keyStore(spec);
    HealthSetup health =
        new HealthSetup(
            healthToken,
            HealthSetup.version(root.environment()),
            HealthSetup.commit(root.environment()),
            () -> {
              Checked<LoadedKeys> loaded = keyStore.load(issuer);
              return loaded.isOk() ? loaded.value().current().kid() : null;
            });
    return new Prepared(
        config,
        new ServiceSetup(
            settings,
            engine,
            issuer.issuer(),
            new String(keys.jwksBytes(), StandardCharsets.UTF_8),
            paths,
            root.clock(),
            runner,
            health,
            metrics,
            publish,
            publish == null ? null : CliSupport.artifactSet(setup.checkConfiguration())));
  }

  /**
   * {@code config.loaded} (PROJ-15): whether a file was read and the names of the settings that are
   * set, never their values.
   *
   * @param service {@code serve} or {@code runner}
   * @param effective the merged configuration
   */
  static void configLoaded(String service, EffectiveConfig effective) {
    OfeEvent.CONFIG_LOADED
        .line()
        .with("service", service)
        .with("file", effective.configFile() != null)
        .with(
            "settings",
            effective.settings().keySet().stream().map(ConfigKey::fileName).sorted().toList())
        .log();
  }

  /** A set {@code HEALTH_TOKEN} variable ends {@code serve} with exit code 2 (PROJ-3 AC-15). */
  private void refuseHealthTokenVariable() {
    String value = CliSupport.root(spec).environment().get(HealthSetup.ENV_TOKEN);
    if (value != null) {
      CliSupport.orFail(
          Checked.failed(
              OfeCode.HEALTH_TOKEN_IN_ENVIRONMENT,
              "environment " + HealthSetup.ENV_TOKEN,
              "the health token is never read from an environment variable: remove "
                  + HealthSetup.ENV_TOKEN
                  + " and put the token into a file (mode 0600) named by "
                  + HealthSetup.ENV_TOKEN_FILE
                  + " (or health.tokenFile)"));
    }
  }

  /**
   * Reads the health token once (PROJ-3 AC-14): {@code null} without a configured file or with an
   * empty one (EC-2, EC-5); an unsafe or unreadable file ends {@code serve} with exit code 2.
   */
  private static @Nullable String healthToken(EffectiveConfig effective) {
    Setting setting = effective.get(ConfigKey.HEALTH_TOKEN_FILE);
    if (setting == null || setting.value().isBlank()) {
      OfeEvent.HEALTH_NO_TOKEN.log();
      return null;
    }
    Optional<String> token =
        CliSupport.orFail(SecretFile.read(Path.of(setting.value()), "health token file"));
    if (token.isEmpty()) {
      OfeEvent.HEALTH_EMPTY_TOKEN.log();
      return null;
    }
    OfeEvent.HEALTH_TOKEN_LOADED.log();
    return token.get();
  }

  private static void logDecisions(
      ServiceSettings settings,
      IssuerConfig issuer,
      @Nullable String evidenceBaseUrl,
      ServicePaths paths) {
    if (settings.checksRunner().equals(ServiceSettings.RUNNER_LOCAL)) {
      OfeEvent.CHECKS_LOCAL.log();
    } else {
      OfeEvent.CHECKS_REMOTE
          .line()
          .with("socket", RunnerProtocol.SOCKET_DIRECTORY + "/" + RunnerProtocol.SOCKET_FILE_NAME)
          .with("runnerWaitSeconds", settings.runnerWait().toSeconds())
          .log();
    }
    if (settings.gateway() == null) {
      OfeEvent.SERVICE_LOOPBACK_ONLY
          .line()
          .with("subject", ServiceSettings.LOCAL_SUBJECT)
          .with("host", settings.bind())
          .log();
    }
    if (paths.issuerPath() == null) {
      OfeEvent.JWKS_EXTERNAL
          .line()
          .with("issuer", issuer.issuer())
          .with("jwksPath", ServicePaths.WELL_KNOWN_JWKS)
          .log();
    }
    if (evidenceBaseUrl != null && paths.evidencePrefix() == null) {
      OfeEvent.EVIDENCE_EXTERNAL.log();
    }
  }

  private EffectiveConfig config() {
    put(ConfigKey.BIND, bind);
    put(ConfigKey.GATEWAY_ISSUER, gatewayIssuer);
    put(ConfigKey.GATEWAY_AUDIENCE, gatewayAudience);
    put(ConfigKey.GATEWAY_JWKS_URL, gatewayJwksUrl);
    put(ConfigKey.GATEWAY_CA_FILE, gatewayCaFile);
    put(ConfigKey.GATEWAY_ROLE_CLAIM, gatewayRoleClaim);
    put(ConfigKey.GATEWAY_ROLE_VALUE, gatewayRoleValue);
    put(ConfigKey.PUBLIC_BASE_URL, publicBaseUrl);
    put(ConfigKey.CHECKS_RUNNER, checksRunner);
    put(ConfigKey.RUNNER_WAIT, runnerWait);
    put(ConfigKey.JOB_QUEUE_SIZE, jobQueueSize);
    put(ConfigKey.JOB_WORKERS, jobWorkers);
    put(ConfigKey.JOBS_PER_SUBJECT, jobsPerSubject);
    put(ConfigKey.JOB_RETENTION, jobRetention);
    put(ConfigKey.SHUTDOWN_GRACE_PERIOD, shutdownGracePeriod);
    put(ConfigKey.HEALTH_TOKEN_FILE, healthTokenFile);
    put(ConfigKey.OFC_BASE_URL, ofc);
    put(ConfigKey.OFC_TOKEN_FILE, ofcTokenFile);
    put(ConfigKey.OFC_CA_FILE, ofcCaFile);
    put(ConfigKey.OFC_RETRY_FOR, ofcRetryFor);
    put(ConfigKey.OFC_PARALLELISM, ofcParallelism);
    return CliSupport.loadConfig(spec, options);
  }

  private void put(ConfigKey key, @Nullable String value) {
    if (value != null) {
      options.extra.put(key, value);
    }
  }

  /**
   * Validates the issuer configuration when one is given; problems end {@code serve} with exit code
   * 2 before the service starts.
   */
  void checkIssuerConfiguration() {
    EffectiveConfig effective = config();
    if (ISSUER_KEYS.stream().noneMatch(key -> effective.get(key) != null)) {
      return;
    }
    IssuerConfig issuer = CliSupport.orFail(IssuerConfig.from(effective));
    if (issuer.signingKey() == null) {
      return;
    }
    LoadedKeys keys = CliSupport.orFail(CliSupport.keyStore(spec).load(issuer));
    OfeEvent.KEYS_LOADED
        .line()
        .with("kid", keys.current().kid())
        .with("thumbprint", keys.current().thumbprint())
        .with("previousKeys", keys.history().entries().size())
        .log();
  }

  /**
   * PROJ-19 AC-5: with the check runner ({@code checks.runner=remote}, the default) no plug-in code
   * runs in this process, so plug-in JARs are read as data only; with {@code checks.runner=local}
   * the classes are loaded here.
   *
   * @param effective the configuration
   * @return how plug-in JARs join the registry
   */
  static PluginLoading pluginLoading(EffectiveConfig effective) {
    Setting runner = effective.get(ConfigKey.CHECKS_RUNNER);
    return runner != null && runner.value().strip().equals(ServiceSettings.RUNNER_LOCAL)
        ? PluginLoading.LOAD_CLASSES
        : PluginLoading.MANIFEST_ONLY;
  }

  /**
   * Loads the check registry (built-in checks and the configured plug-in directory), pins the check
   * configuration, opens the artifact directories and validates the execution settings; any problem
   * ends {@code serve} with exit code 2 before the service starts, so the engine never runs with a
   * partial plug-in set.
   *
   * @return the registry
   */
  CheckRegistry loadChecks() {
    EffectiveConfig effective = config();
    ExecutionSettings settings = CliSupport.orFail(ExecutionSettings.from(effective));
    PluginLoading loading = pluginLoading(effective);
    CheckRegistry registry = CliSupport.checkRegistry(effective, loading);
    CliSupport.warnAllowlistMissing(registry);
    if (loading == PluginLoading.LOAD_CLASSES) {
      CliSupport.warnPluginsInProcess(registry);
    }
    Optional<CheckConfiguration> checkConfiguration =
        CliSupport.orFail(CheckConfiguration.from(effective, registry));
    ArtifactDirectories directories = CliSupport.orFail(ArtifactDirectories.from(effective));
    OfeEvent.ASSESS_CONFIGURED
        .line()
        .with(
            "checkConfiguration",
            checkConfiguration.map(c -> c.ref().id() + " " + c.ref().digest().value()).orElse(null))
        .with("artifactDirectories", directories.directories().size())
        .log();
    RunnerHello hello = RunnerHello.of(registry, checkConfiguration.orElse(null));
    CliSupport.withAllowlistEntries(OfeEvent.CHECKS_LOADED.line(), registry)
        .with("checks", registry.checks().size())
        .with("registryDigest", hello.registryDigest())
        .with("checkConfigurationDigest", hello.checkConfigurationDigest())
        .with("parallelism", settings.parallelism())
        .with("timeoutSeconds", settings.timeout().toSeconds())
        .with("artifactDirectories", directories.directories().size())
        .log();
    return registry;
  }
}
