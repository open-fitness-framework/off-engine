package org.openfitnessframework.off.engine.runner;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.report.CheckConfiguration;

/**
 * What one side of the runner protocol says in its {@code hello} (PROJ-14 AC-4, AC-5). OFE and
 * runner work together only if all three values are equal.
 *
 * @param protocol the protocol id and version, {@value RunnerProtocol#ID}
 * @param registryDigest the registry digest (PROJ-6), {@code <algorithm>:<hex>}
 * @param checkConfigurationDigest the SHA-256 of the pinned check configuration (PROJ-7), {@code
 *     <algorithm>:<hex>}, or {@value RunnerProtocol#NO_CHECK_CONFIGURATION}
 */
public record RunnerHello(String protocol, String registryDigest, String checkConfigurationDigest) {

  /** Checks the components. */
  public RunnerHello {
    Objects.requireNonNull(protocol, "protocol");
    Objects.requireNonNull(registryDigest, "registryDigest");
    Objects.requireNonNull(checkConfigurationDigest, "checkConfigurationDigest");
  }

  /**
   * The hello of this build for a registry and check configuration.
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

  private static String text(Digest digest) {
    return digest.algorithm() + ":" + digest.value();
  }
}
