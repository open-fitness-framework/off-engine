package org.openfitnessframework.off.engine.report;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.openfitnessframework.off.core.OffException;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.resolve.ArtifactResolver;
import org.openfitnessframework.off.core.resolve.ContentAddressedResolver;
import org.openfitnessframework.off.core.resolve.LocalDirectoryResolver;
import org.openfitnessframework.off.core.resolve.Resolution;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.config.ConfigKey;
import org.openfitnessframework.off.engine.config.ConfigLoader;
import org.openfitnessframework.off.engine.config.EffectiveConfig;
import org.openfitnessframework.off.engine.config.Setting;
import org.openfitnessframework.off.engine.spi.ArtifactAccess;

/**
 * The local directories profiles and check artifacts (e.g. schemas named in a statement's
 * parameters, PROJ-6 AC-24) are resolved from, opened at startup. Each directory is an index
 * directory ({@value LocalDirectoryResolver#INDEX_FILE}, off-core's {@link LocalDirectoryResolver})
 * or a content-addressed directory ({@code sha-256/<hex>}, off-core's {@link
 * ContentAddressedResolver}); one with both layouts is asked by index first. The directories are
 * asked in the configured order. Nothing is ever downloaded.
 *
 * <p>A missing directory, one with neither layout or an invalid index stops startup ({@link
 * OfeCode#INVALID_CONFIG}).
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3</a>
 */
public final class ArtifactDirectories {

  private static final ArtifactDirectories NONE = new ArtifactDirectories(List.of(), List.of());

  private final List<Path> directories;
  private final List<ArtifactResolver> resolvers;

  private ArtifactDirectories(List<Path> directories, List<ArtifactResolver> resolvers) {
    this.directories = List.copyOf(directories);
    this.resolvers = List.copyOf(resolvers);
  }

  /**
   * No artifact directory.
   *
   * @return the empty set
   */
  public static ArtifactDirectories none() {
    return NONE;
  }

  /**
   * Opens the configured directories ({@code artifactDirectories}).
   *
   * @param config the merged configuration
   * @return the directories, {@link #none()} if none are configured, or every problem
   */
  public static Checked<ArtifactDirectories> from(EffectiveConfig config) {
    Setting setting = config.get(ConfigKey.ARTIFACT_DIRECTORIES);
    if (setting == null) {
      return Checked.ok(NONE);
    }
    List<Path> paths = new ArrayList<>();
    ConfigLoader.split(setting.value()).forEach(p -> paths.add(Path.of(p)));
    return open(paths, setting.source());
  }

  /**
   * Opens directories.
   *
   * @param paths the directories, in the order they are asked
   * @param source where they came from, for problems
   * @return the directories, or every problem
   */
  public static Checked<ArtifactDirectories> open(List<Path> paths, String source) {
    List<Problem> problems = new ArrayList<>();
    List<ArtifactResolver> resolvers = new ArrayList<>();
    for (Path dir : paths) {
      String where = source + " (" + dir + ")";
      if (!Files.isDirectory(dir)) {
        problems.add(
            new Problem(OfeCode.INVALID_CONFIG, where, "the artifact directory does not exist"));
        continue;
      }
      boolean index = Files.isRegularFile(dir.resolve(LocalDirectoryResolver.INDEX_FILE));
      boolean addressed = Files.isDirectory(dir.resolve(ContentAddressedResolver.SUBDIRECTORY));
      if (!index && !addressed) {
        problems.add(
            new Problem(
                OfeCode.INVALID_CONFIG,
                where,
                "the artifact directory has neither "
                    + LocalDirectoryResolver.INDEX_FILE
                    + " nor "
                    + ContentAddressedResolver.SUBDIRECTORY
                    + "/"));
        continue;
      }
      try {
        if (index) {
          Validation<LocalDirectoryResolver> opened = LocalDirectoryResolver.open(dir);
          if (!opened.isValid()) {
            Set<String> codes = new TreeSet<>();
            opened.violations().forEach(v -> codes.add(v.code().name()));
            problems.add(
                new Problem(
                    OfeCode.INVALID_CONFIG,
                    where,
                    LocalDirectoryResolver.INDEX_FILE
                        + " is invalid ("
                        + String.join(", ", codes)
                        + ")"));
            continue;
          }
          resolvers.add(opened.value());
        }
        if (addressed) {
          resolvers.add(ContentAddressedResolver.open(dir));
        }
      } catch (OffException e) {
        problems.add(
            new Problem(OfeCode.INVALID_CONFIG, where, "the artifact directory cannot be read"));
      }
    }
    return problems.isEmpty()
        ? Checked.ok(new ArtifactDirectories(paths, resolvers))
        : Checked.failed(problems);
  }

  /**
   * The directories in the order they are asked.
   *
   * @return the directories
   */
  public List<Path> directories() {
    return directories;
  }

  /**
   * Read-only access for checks (PROJ-6 AC-24): the bytes of an artifact verified against the exact
   * reference, from these directories only, with off-core's per-artifact size limit ({@value
   * VerifiedResolution#DEFAULT_MAX_BYTES} bytes). A missing artifact, a digest mismatch, an
   * artifact above the limit or one that cannot be read is not available. Each call returns a fresh
   * copy.
   *
   * @return the access; {@link ArtifactAccess#none()} without directories
   */
  public ArtifactAccess artifactAccess() {
    if (resolvers.isEmpty()) {
      return ArtifactAccess.none();
    }
    VerifiedResolution resolution = VerifiedResolution.of(resolvers);
    return ref -> read(resolution, ref);
  }

  private static Optional<byte[]> read(VerifiedResolution resolution, ArtifactRef ref) {
    Resolution resolved;
    try {
      resolved = resolution.resolve(Objects.requireNonNull(ref, "ref"));
    } catch (OffException | UncheckedIOException e) {
      return Optional.empty();
    }
    return resolved instanceof Resolution.Verified verified
        ? Optional.of(verified.bytes().clone())
        : Optional.empty();
  }

  /**
   * The resolvers, in the order they are asked.
   *
   * @return the resolvers
   */
  public List<ArtifactResolver> resolvers() {
    return resolvers;
  }
}
