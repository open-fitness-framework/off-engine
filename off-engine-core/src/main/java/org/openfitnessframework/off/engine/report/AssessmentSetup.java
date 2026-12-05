package org.openfitnessframework.off.engine.report;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.IssuerConfig;
import org.openfitnessframework.off.engine.config.ReportIdGenerator;
import org.openfitnessframework.off.engine.download.DownloadSettings;
import org.openfitnessframework.off.engine.evidence.EvidenceSettings;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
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
 * @param workDirectory the existing directory below which each assessment gets a fresh job
 *     directory (downloads, check inputs and outputs), deleted at its end
 * @param evidence whether and where evidence is published, and the size limits (PROJ-8)
 * @param evidenceStore where the evidence files of issued reports are stored; required when
 *     evidence is on, {@code null} (and ignored) when it is off
 * @param downloads the controls of snapshot downloads (PROJ-12)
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
    Path workDirectory,
    EvidenceSettings evidence,
    @Nullable EvidenceStore evidenceStore,
    DownloadSettings downloads) {

  /**
   * Checks that no required component is {@code null}.
   *
   * @throws IllegalArgumentException if evidence is on but there is no evidence store
   */
  public AssessmentSetup {
    Objects.requireNonNull(registry, "registry");
    Objects.requireNonNull(execution, "execution");
    Objects.requireNonNull(issuer, "issuer");
    Objects.requireNonNull(signingKey, "signingKey");
    Objects.requireNonNull(artifactDirectories, "artifactDirectories");
    Objects.requireNonNull(clock, "clock");
    Objects.requireNonNull(ids, "ids");
    Objects.requireNonNull(workDirectory, "workDirectory");
    Objects.requireNonNull(evidence, "evidence");
    if (evidence.isOn() && evidenceStore == null) {
      throw new IllegalArgumentException("evidence is on but there is no evidence store");
    }
    if (!evidence.isOn()) {
      evidenceStore = null;
    }
    Objects.requireNonNull(downloads, "downloads");
  }

  /**
   * A setup with the given evidence settings and the default download controls.
   *
   * @param registry the registered checks
   * @param execution parallelism and timeout of checks
   * @param issuer the issuer configuration
   * @param signingKey the current signing key
   * @param checkConfiguration the pinned check configuration, or {@code null}
   * @param artifactDirectories the local profile sources
   * @param clock the clock
   * @param ids the id generator
   * @param workDirectory the work directory
   * @param evidence whether and where evidence is published, and the size limits
   * @param evidenceStore the evidence store; required when evidence is on
   */
  public AssessmentSetup(
      CheckRegistry registry,
      ExecutionSettings execution,
      IssuerConfig issuer,
      SigningKey signingKey,
      @Nullable CheckConfiguration checkConfiguration,
      ArtifactDirectories artifactDirectories,
      Clock clock,
      ReportIdGenerator ids,
      Path workDirectory,
      EvidenceSettings evidence,
      @Nullable EvidenceStore evidenceStore) {
    this(
        registry,
        execution,
        issuer,
        signingKey,
        checkConfiguration,
        artifactDirectories,
        clock,
        ids,
        workDirectory,
        evidence,
        evidenceStore,
        DownloadSettings.defaults());
  }

  /**
   * A setup with evidence off, the default size limits and the default download controls.
   *
   * @param registry the registered checks
   * @param execution parallelism and timeout of checks
   * @param issuer the issuer configuration
   * @param signingKey the current signing key
   * @param checkConfiguration the pinned check configuration, or {@code null}
   * @param artifactDirectories the local profile sources
   * @param clock the clock
   * @param ids the id generator
   * @param workDirectory the work directory
   */
  public AssessmentSetup(
      CheckRegistry registry,
      ExecutionSettings execution,
      IssuerConfig issuer,
      SigningKey signingKey,
      @Nullable CheckConfiguration checkConfiguration,
      ArtifactDirectories artifactDirectories,
      Clock clock,
      ReportIdGenerator ids,
      Path workDirectory) {
    this(
        registry,
        execution,
        issuer,
        signingKey,
        checkConfiguration,
        artifactDirectories,
        clock,
        ids,
        workDirectory,
        EvidenceSettings.off(),
        null);
  }

  /**
   * Loads the setup without an evidence directory: see {@link #load(EffectiveConfig, CheckRegistry,
   * KeyStore, Clock, ReportIdGenerator, Path, Path)}.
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
    return load(config, registry, keyStore, clock, ids, workDirectory, null);
  }

  /**
   * Loads the setup from the configuration: issuer configuration, signing key and key history (with
   * test signature), execution settings, check configuration, artifact directories, the evidence
   * settings (PROJ-8) and the download settings (PROJ-12). Every problem is reported at once; the
   * issuer configuration and the keys come first, so that a missing signing key is reported before
   * anything runs.
   *
   * @param config the merged configuration
   * @param registry the loaded check registry
   * @param keyStore the key store
   * @param clock the clock
   * @param ids the id generator
   * @param workDirectory the work directory
   * @param evidenceDirectory the directory evidence files are stored in (the CLI's {@code
   *     --evidence-dir}, the service's {@code <data directory>/evidence}), or {@code null};
   *     required when evidence is on ({@link OfeCode#EVIDENCE_DIR_REQUIRED}), ignored when it is
   *     off
   * @return the setup, or every problem
   */
  public static Checked<AssessmentSetup> load(
      EffectiveConfig config,
      CheckRegistry registry,
      KeyStore keyStore,
      Clock clock,
      ReportIdGenerator ids,
      Path workDirectory,
      @Nullable Path evidenceDirectory) {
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
    Checked<EvidenceSettings> evidence = EvidenceSettings.from(config);
    problems.addAll(evidence.problems());
    if (evidence.isOk() && evidence.value().isOn() && evidenceDirectory == null) {
      problems.add(
          new Problem(
              OfeCode.EVIDENCE_DIR_REQUIRED,
              "configuration",
              "evidence is on ("
                  + ConfigKey.EVIDENCE_BASE_URL.fileName()
                  + " is configured) but no evidence directory is given (--evidence-dir for"
                  + " ofe assess); without it reports would link to files that exist nowhere"));
    }
    Checked<DownloadSettings> downloads = DownloadSettings.from(config);
    problems.addAll(downloads.problems());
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
            workDirectory,
            evidence.value(),
            evidenceDirectory == null ? null : new EvidenceStore(evidenceDirectory),
            downloads.value()));
  }
}
