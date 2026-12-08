package org.openfitnessframework.off.engine.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.execution.LocalChecks;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginLoading;
import org.openfitnessframework.off.engine.report.ArtifactDirectories;
import org.openfitnessframework.off.engine.report.CheckConfiguration;
import org.openfitnessframework.off.engine.runner.JobVolume;
import org.openfitnessframework.off.engine.runner.RunnerHello;
import org.openfitnessframework.off.engine.runner.RunnerProbe;
import org.openfitnessframework.off.engine.runner.RunnerServer;
import org.openfitnessframework.off.engine.server.HealthSetup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * {@code ofe runner}: the check runner (PROJ-14). It loads the checks exactly like the OFE
 * (built-in checks, plug-in directory, external checks, {@code checks.disable}, check
 * configuration, artifact directories, limits) and serves the runner protocol on {@code
 * run/runner.sock} on the job volume until the process is stopped. Every setting that is not
 * check-related (issuer, signing key, key history, gateway, evidence, downloads, service settings)
 * ends it with exit code 2 and {@code RUNNER_CONFIG_NOT_ALLOWED}.
 *
 * <p>With {@code --probe} it only checks, without network and without the socket, whether a runner
 * process in this container is alive and has loaded its registry (exit code 0 or 1): the
 * container's health check.
 */
@Command(
    name = "runner",
    description = {
      "Run the check runner on the Unix socket run/runner.sock on the job volume.",
      "Takes only check settings (plug-in and external-checks directories, checks.disable, check"
          + " configuration, artifact directories, check limits).",
      "Environment: OFE_JOB_DIR (default /var/lib/ofe/jobs) and the check-related OFE_…"
          + " configuration."
    })
final class RunnerCommand implements Callable<Integer> {

  /** Environment variable with the job directory, shared with {@code ofe serve}. */
  static final String ENV_JOB_DIR = "OFE_JOB_DIR";

  /** Job directory used when {@value #ENV_JOB_DIR} is not set. */
  static final String DEFAULT_JOB_DIR = "/var/lib/ofe/jobs";

  /** The only settings the runner takes (AC-2). */
  static final Set<ConfigKey> ALLOWED =
      EnumSet.of(
          ConfigKey.PLUGIN_DIRECTORY,
          ConfigKey.EXTERNAL_CHECKS_DIRECTORY,
          ConfigKey.CHECKS_DISABLE,
          ConfigKey.PLUGIN_ALLOWLIST,
          ConfigKey.EXTERNAL_CHECK_MAX_MEMORY_BYTES,
          ConfigKey.EXTERNAL_CHECK_MAX_PROCESSES,
          ConfigKey.CHECK_PARALLELISM,
          ConfigKey.CHECK_TIMEOUT,
          ConfigKey.ARTIFACT_DIRECTORIES,
          ConfigKey.CHECK_CONFIGURATION,
          ConfigKey.LOG_LEVEL);

  @Spec CommandSpec spec = CommandSpec.create();

  @Mixin ConfigOptions options = new ConfigOptions();

  @Option(
      names = "--probe",
      description =
          "Only check that a runner in this container is alive and has loaded its registry;"
              + " exit 0 if it is, else 1. Uses neither network nor the socket.")
  boolean probe;

  @Option(
      names = "--job-dir",
      paramLabel = "<dir>",
      description = "Job directory (overrides OFE_JOB_DIR).")
  @Nullable Path jobDirectory;

  @Option(
      names = "--state-dir",
      paramLabel = "<dir>",
      description =
          "Directory of the runner's ready file, read by --probe (default: the temporary"
              + " directory).")
  @Nullable Path stateDirectory;

  @Override
  public Integer call() throws InterruptedException {
    if (probe) {
      boolean alive = RunnerProbe.probe(readyFile(), CliSupport.root(spec).clock());
      spec.commandLine().getOut().println(alive ? "runner alive" : "no runner ready");
      return alive ? 0 : 1;
    }
    EffectiveConfig effective = CliSupport.loadConfig(spec, options);
    refuseOtherSettings(effective);
    ServeCommand.configLoaded("runner", effective);
    ExecutionSettings execution = CliSupport.orFail(ExecutionSettings.from(effective));
    // the runner is where plug-in code runs: classes are loaded and must match their manifests
    CheckRegistry registry = CliSupport.checkRegistry(effective, PluginLoading.LOAD_CLASSES);
    CliSupport.warnAllowlistMissing(registry);
    Optional<CheckConfiguration> checkConfiguration =
        CliSupport.orFail(CheckConfiguration.from(effective, registry));
    ArtifactDirectories artifacts = CliSupport.orFail(ArtifactDirectories.from(effective));
    RunnerHello hello = RunnerHello.of(registry, checkConfiguration.orElse(null));
    LocalChecks checks =
        new LocalChecks(
            registry, execution, CliSupport.root(spec).clock(), artifacts.artifactAccess());
    Path privateRoot;
    try {
      privateRoot = Files.createTempDirectory("ofe-runner-");
    } catch (IOException e) {
      throw new UncheckedIOException("cannot create the runner's temporary directory", e);
    }
    RunnerServer server =
        RunnerServer.start(jobDirectory(), registry, checks, hello, privateRoot, null);
    RunnerProbe probeFile = RunnerProbe.start(readyFile());
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  OfeEvent.SERVICE_STOPPING.line().with("service", "runner").log();
                  probeFile.close();
                  server.close();
                  JobVolume.delete(privateRoot);
                  OfeEvent.SERVICE_STOPPED.line().with("service", "runner").log();
                },
                "ofe-runner-shutdown"));
    CliSupport.withAllowlistEntries(OfeEvent.CHECKS_LOADED.line(), registry)
        .with("checks", registry.checks().size())
        .with("registryDigest", hello.registryDigest())
        .with("checkConfigurationDigest", hello.checkConfigurationDigest())
        .with("parallelism", execution.parallelism())
        .with("timeoutSeconds", execution.timeout().toSeconds())
        .with("artifactDirectories", artifacts.directories().size())
        .log();
    OfeEvent.SERVICE_STARTED
        .line()
        .with("service", "runner")
        .with("version", HealthSetup.version(CliSupport.root(spec).environment()))
        .log();
    server.awaitClose();
    return 0;
  }

  /** Every setting that is not check-related stops the runner (AC-2). */
  static void refuseOtherSettings(EffectiveConfig effective) {
    List<Problem> problems = new ArrayList<>();
    for (ConfigKey key : ConfigKey.values()) {
      Setting setting = effective.get(key);
      if (setting != null && !ALLOWED.contains(key)) {
        problems.add(
            new Problem(
                OfeCode.RUNNER_CONFIG_NOT_ALLOWED,
                setting.source(),
                key.fileName()
                    + " is not a check setting; the check runner takes only check settings and"
                    + " never the issuer, keys, gateway or evidence settings"));
      }
    }
    if (!problems.isEmpty()) {
      throw new ProblemsException(problems);
    }
  }

  private Path readyFile() {
    return stateDirectory == null ? RunnerProbe.defaultFile() : RunnerProbe.file(stateDirectory);
  }

  private Path jobDirectory() {
    if (jobDirectory != null) {
      return jobDirectory;
    }
    String env = CliSupport.root(spec).environment().get(ENV_JOB_DIR);
    return Path.of(env == null || env.isBlank() ? DEFAULT_JOB_DIR : env.strip());
  }
}
