package org.openfitnessframework.off.engine.runner;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.execution.ExecutionSettings;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.CheckConfiguration;

/**
 * What one side of the runner protocol says in its {@code hello} (PROJ-14 AC-4, AC-5). OFE and
 * runner work together only if the protocol and the two digests are equal ({@link #matches}).
 *
 * <p>Since protocol v5 (PROJ-27) the runner's {@code hello} also announces the runner's execution
 * settings ({@code checkParallelism} and {@code checkTimeout}); the OFE computes a job's deadline
 * and its waits from them. They are never compared: a difference from the OFE's own settings is not
 * a mismatch.
 *
 * @param protocol the protocol id and version, {@value RunnerProtocol#ID}
 * @param registryDigest the registry digest (PROJ-6), {@code <algorithm>:<hex>}
 * @param checkConfigurationDigest the SHA-256 of the pinned check configuration (PROJ-7), {@code
 *     <algorithm>:<hex>}, or {@value RunnerProtocol#NO_CHECK_CONFIGURATION}
 * @param settings the runner's execution settings (only in a runner's v5 {@code hello}), or {@code
 *     null} in the OFE's {@code hello} and in a {@code hello} of another protocol version
 */
public record RunnerHello(
    String protocol,
    String registryDigest,
    String checkConfigurationDigest,
    @Nullable ExecutionSettings settings) {

  /** Checks the components. */
  public RunnerHello {
    Objects.requireNonNull(protocol, "protocol");
    Objects.requireNonNull(registryDigest, "registryDigest");
    Objects.requireNonNull(checkConfigurationDigest, "checkConfigurationDigest");
  }

  /**
   * A hello without execution settings (the OFE's).
   *
   * @param protocol the protocol id and version
   * @param registryDigest the registry digest
   * @param checkConfigurationDigest the check-configuration digest
   */
  public RunnerHello(String protocol, String registryDigest, String checkConfigurationDigest) {
    this(protocol, registryDigest, checkConfigurationDigest, null);
  }

  /**
   * The hello of this build for a registry and check configuration, without execution settings.
   *
   * @param registry the loaded registry
   * @param checkConfiguration the pinned check configuration, or {@code null}
   * @return the hello
   */
  public static RunnerHello of(
      CheckRegistry registry, @Nullable CheckConfiguration checkConfiguration) {
    return new RunnerHello(
        RunnerProtocol.ID,
        text(registry.digest()),
        checkConfiguration == null
            ? RunnerProtocol.NO_CHECK_CONFIGURATION
            : text(checkConfiguration.ref().digest()));
  }

  /**
   * This hello with the runner's execution settings (the runner's v5 hello).
   *
   * @param execution the settings the runner runs its jobs with
   * @return the hello
   */
  public RunnerHello withSettings(ExecutionSettings execution) {
    return new RunnerHello(
        protocol,
        registryDigest,
        checkConfigurationDigest,
        Objects.requireNonNull(execution, "execution"));
  }

  /**
   * Whether the other side's hello matches: the protocol and both digests are equal. The execution
   * settings are never compared (PROJ-27 AC-1).
   *
   * @param other the other side's hello
   * @return {@code true} if jobs may be exchanged
   */
  public boolean matches(RunnerHello other) {
    return protocol.equals(other.protocol)
        && registryDigest.equals(other.registryDigest)
        && checkConfigurationDigest.equals(other.checkConfigurationDigest);
  }

  private static String text(Digest digest) {
    return digest.algorithm() + ":" + digest.value();
  }
}
