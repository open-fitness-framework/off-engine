package org.openfitnessframework.off.engine.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.OffEngine;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.config.UuidV7Generator;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.LoadedKeys;
import org.openfitnessframework.off.engine.keys.SecretFile;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.report.AssessmentSetup;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProtocol;
import org.openfitnessframework.off.engine.server.HealthSetup;
import org.openfitnessframework.off.engine.server.OfeServer;
import org.openfitnessframework.off.engine.server.ServerConfig;
import org.openfitnessframework.off.engine.server.ServicePaths;
import org.openfitnessframework.off.engine.server.ServiceSettings;
import org.openfitnessframework.off.engine.server.ServiceSetup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    description = {
      "Run the HTTP service (job API, JWKS, evidence) on $PORT (default 8080).",
      "Needs the issuer configuration with a signing key. Checks run in the check runner"
          + " (ofe runner, checks.runner=remote, the default) or, as an explicit opt-in, in this"
          + " process (checks.runner=local). Without a gateway it binds to 127.0.0.1 only.",
      "Environment: PORT, OFE_DATA_DIR, OFE_JOB_DIR, HEALTH_TOKEN_FILE and the OFE_…"
          + " configuration."
    })
final class ServeCommand implements Callable<Integer> {

  private static final Logger LOG = LoggerFactory.getLogger(ServeCommand.class);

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
    OfeServer server = OfeServer.start(prepared.config(), prepared.setup());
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
    checkIssuerConfiguration();
    CheckRegistry registry = loadChecks();
    EffectiveConfig effective = config();
    ServiceSettings settings = CliSupport.orFail(ServiceSettings.from(effective));
    Ofe root = CliSupport.root(spec);
    ServerConfig env = ServerConfig.fromEnvironment(root.environment());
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
    RemoteChecks runner = null;
    OffEngine engine;
    if (settings.checksRunner().equals(ServiceSettings.RUNNER_REMOTE)) {
      runner =
          RemoteChecks.start(
              config.jobDirectory(),
              RunnerHello.of(registry, setup.checkConfiguration()),
              setup.execution(),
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
            health));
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
      LOG.info(
          "health.no_token: no health token file is configured (HEALTH_TOKEN_FILE,"
              + " health.tokenFile), so /health answers 401 to every request");
      return null;
    }
    Optional<String> token =
        CliSupport.orFail(SecretFile.read(Path.of(setting.value()), "health token file"));
    if (token.isEmpty()) {
      LOG.warn(
          "health.empty_token: the health token file is empty, so /health answers 401 to every"
              + " request");
      return null;
    }
    LOG.info("health.token_loaded: /health accepts the token from the health token file");
    return token.get();
  }

  private static void logDecisions(
      ServiceSettings settings,
      IssuerConfig issuer,
      @Nullable String evidenceBaseUrl,
      ServicePaths paths) {
    if (settings.checksRunner().equals(ServiceSettings.RUNNER_LOCAL)) {
      LOG.warn(
          "checks.local: checks.runner=local, so check code (plug-ins and external checks) runs in"
              + " the service process; use the check runner (checks.runner=remote, ofe runner)"
              + " in production");
    } else {
      LOG.info(
          "checks.remote: checks run in the check runner on {}/{}; the service is ready once the"
              + " runner's hello matches, and a job waits at most {} for it",
          RunnerProtocol.SOCKET_DIRECTORY,
          RunnerProtocol.SOCKET_FILE_NAME,
          settings.runnerWait());
    }
    if (settings.gateway() == null) {
      LOG.info(
          "service.loopback_only: no gateway is configured (gatewayIssuer, gatewayAudience,"
              + " gatewayJwksUrl), so the job API accepts requests without a token as subject"
              + " {} and the service binds to {} only",
          ServiceSettings.LOCAL_SUBJECT,
          settings.bind());
    }
    if (paths.issuerPath() == null) {
      LOG.info(
          "jwks.external: the issuer {} is not served below publicBaseUrl; the JWKS is served at"
              + " {}, and the operator must host it at the issuer URI",
          issuer.issuer(),
          ServicePaths.WELL_KNOWN_JWKS);
    }
    if (evidenceBaseUrl != null && paths.evidencePrefix() == null) {
      LOG.info(
          "evidence.external: evidenceBaseUrl is not below publicBaseUrl; the operator must"
              + " publish the evidence directory there");
    }
  }

  private EffectiveConfig config() {
    put(ConfigKey.BIND, bind);
    put(ConfigKey.GATEWAY_ISSUER, gatewayIssuer);
    put(ConfigKey.GATEWAY_AUDIENCE, gatewayAudience);
    put(ConfigKey.GATEWAY_JWKS_URL, gatewayJwksUrl);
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
    LOG.info(
        "keys.loaded: kid {} (thumbprint {}), {} previous key(s); test signature verified",
        keys.current().kid(),
        keys.current().thumbprint(),
        keys.history().entries().size());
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
    CheckRegistry registry = CliSupport.checkRegistry(effective);
    Optional<CheckConfiguration> checkConfiguration =
        CliSupport.orFail(CheckConfiguration.from(effective, registry));
    ArtifactDirectories directories = CliSupport.orFail(ArtifactDirectories.from(effective));
    LOG.info(
        "assess.configured: check configuration {}, {} artifact director(ies)",
        checkConfiguration
            .map(c -> c.ref().id() + " sha-256 " + c.ref().digest().value())
            .orElse("(none)"),
        directories.directories().size());
    LOG.info(
        "checks.loaded: {} check(s), registry digest {} {}, parallelism {}, timeout {}",
        registry.checks().size(),
        registry.digest().algorithm(),
        registry.digest().value(),
        settings.parallelism(),
        settings.timeout());
    return registry;
  }
}
