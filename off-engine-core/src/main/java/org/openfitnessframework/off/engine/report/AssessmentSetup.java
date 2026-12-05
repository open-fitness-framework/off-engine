package org.openfitnessframework.off.engine.report;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.ReportIdGenerator;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.keys.KeyStore;
import org.openfitnessframework.off.engine.keys.LoadedKeys;
import org.openfitnessframework.off.engine.keys.SigningKey;
import org.openfitnessframework.off.engine.registry.CheckRegistry;

/**
 * Everything an engine needs to assess orders, loaded and checked once at startup.
 *
 * @param registry the registered checks
 * @param execution parallelism and timeout of checks
 * @param issuer the issuer configuration (issuer, report id base, operator, validity)
 * @param signingKey the current signing key, whose test signature was verified
 * @param checkConfiguration the pinned check configuration, or {@code null} without one
 * @param artifactDirectories the local profile sources
 * @param clock the clock for times in reports
 * @param ids the generator of report and run ids (UUIDv7)
 * @param workDirectory the existing directory below which each assessment gets a fresh work
 *     directory, deleted at its end
 */
public record AssessmentSetup(
    CheckRegistry registry,
    ExecutionSettings execution,
    IssuerConfig issuer,
    SigningKey signingKey,
    @Nullable CheckConfiguration checkConfiguration,
    ArtifactDirectories artifactDirectories,
    Clock clock,
    ReportIdGenerator ids,
    Path workDirectory) {

  /** Checks that no required component is {@code null}. */
  public AssessmentSetup {
    Objects.requireNonNull(registry, "registry");
    Objects.requireNonNull(execution, "execution");
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(signingKey, "signingKey");
    Objects.requireNonNull(artifactDirectories, "artifactDirectories");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(ids, "ids");
    Objects.requireNonNull(workDirectory, "workDirectory");
  }

  /**
   * Loads the setup from the configuration: issuer configuration, signing key and key history (with
   * test signature), execution settings, check configuration and artifact directories. Every
   * problem is reported at once; the issuer configuration and the keys come first, so that a
   * missing signing key is reported before anything runs.
   *
   * @param config the merged configuration
   * @param registry the loaded check registry
   * @param keyStore the key store
   * @param clock the clock
   * @param ids the id generator
   * @param workDirectory the work directory
   * @return the setup, or every problem
   */
  public static Checked<AssessmentSetup> load(
      EffectiveConfig config,
      CheckRegistry registry,
      KeyStore keyStore,
      Clock clock,
      ReportIdGenerator ids,
      Path workDirectory) {
    List<Problem> problems = new ArrayList<>();
    Checked<IssuerConfig> issuer = IssuerConfig.from(config);
    problems.addAll(issuer.problems());
    Checked<LoadedKeys> keys = null;
    if (issuer.isOk()) {
      keys = keyStore.load(issuer.value());
      problems.addAll(keys.problems());
    }
    Checked<ExecutionSettings> execution = ExecutionSettings.from(config);
    problems.addAll(execution.problems());
    Checked<Optional<CheckConfiguration>> checkConfiguration =
        CheckConfiguration.from(config, registry);
    problems.addAll(checkConfiguration.problems());
    Checked<ArtifactDirectories> directories = ArtifactDirectories.from(config);
    problems.addAll(directories.problems());
    if (!problems.isEmpty() || keys == null) {
      return Checked.failed(problems);
    }
    return Checked.ok(
        new AssessmentSetup(
            registry,
            execution.value(),
            issuer.value(),
            keys.value().current(),
            checkConfiguration.value().orElse(null),
            directories.value(),
            clock,
            ids,
            workDirectory));
  }
}
