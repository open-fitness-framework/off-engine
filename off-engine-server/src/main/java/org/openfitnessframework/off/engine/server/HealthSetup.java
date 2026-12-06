package org.openfitnessframework.off.engine.server;

import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the health endpoints need from startup (PROJ-3): the health token, the version and commit of
 * the build, and the probe of the signing key. {@link #toString()} never shows the token.
 */
public final class HealthSetup {

  /** Environment variable with the commit the image was built from (set by the image). */
  public static final String ENV_COMMIT = "GIT_COMMIT";

  /** Environment variable with the version of the image (set by the image). */
  public static final String ENV_VERSION = "APP_VERSION";

  /** Environment variable with the path of the health token file. */
  public static final String ENV_TOKEN_FILE = "HEALTH_TOKEN_FILE";

  /** Environment variable that is refused: the token is read only from a file. */
  public static final String ENV_TOKEN = "HEALTH_TOKEN";

  /** The commit when {@value #ENV_COMMIT} is not set (outside the image). */
  public static final String UNKNOWN_COMMIT = "unknown";

  /** The version when neither {@value #ENV_VERSION} nor a JAR version is known. */
  public static final String DEV_VERSION = "dev";

  /** Loads the configured private signing key again and tells its {@code kid}. */
  @FunctionalInterface
  public interface SigningKeyProbe {
    /**
     * Loads the key with the startup checks of PROJ-5.
     *
     * @return the {@code kid} of the loaded key, or {@code null} if it cannot be loaded
     */
    @Nullable String currentKid();
  }

  private final @Nullable String token;
  private final String version;
  private final String commit;
  private final @Nullable SigningKeyProbe signingKey;

  /**
   * Creates the setup.
   *
   * @param token the health token, or {@code null} when none is configured ({@code /health} then
   *     always answers 401)
   * @param version the version reported in {@code /health}
   * @param commit the commit reported in {@code /health}
   * @param signingKey the probe of the signing key, or {@code null}: then the {@code signing-key}
   *     component only checks that the published JWKS has a key
   */
  public HealthSetup(
      @Nullable String token, String version, String commit, @Nullable SigningKeyProbe signingKey) {
    this.token = token == null || token.isBlank() ? null : token.strip();
    this.version = Objects.requireNonNull(version, "version");
    this.commit = Objects.requireNonNull(commit, "commit");
    this.signingKey = signingKey;
  }

  /**
   * A setup without a token and without a signing-key probe, with version and commit from the
   * process environment.
   *
   * @return the setup
   */
  public static HealthSetup withoutToken() {
    Map<String, String> env = System.getenv();
    return new HealthSetup(null, version(env), commit(env), null);
  }

  /**
   * The version to report: {@value #ENV_VERSION}, else the JAR's version, else {@value
   * #DEV_VERSION}.
   *
   * @param env the environment
   * @return the version
   */
  public static String version(Map<String, String> env) {
    String value = env.get(ENV_VERSION);
    if (value != null && !value.isBlank()) {
      return value.strip();
    }
    String jar = HealthSetup.class.getPackage().getImplementationVersion();
    return jar == null ? DEV_VERSION : jar;
  }

  /**
   * The commit to report: {@value #ENV_COMMIT}, else {@value #UNKNOWN_COMMIT}.
   *
   * @param env the environment
   * @return the commit
   */
  public static String commit(Map<String, String> env) {
    String value = env.get(ENV_COMMIT);
    return value == null || value.isBlank() ? UNKNOWN_COMMIT : value.strip();
  }

  /**
   * The health token.
   *
   * @return the token, or {@code null} when none is configured
   */
  public @Nullable String token() {
    return token;
  }

  /**
   * The version reported in {@code /health}.
   *
   * @return the version
   */
  public String version() {
    return version;
  }

  /**
   * The commit reported in {@code /health}.
   *
   * @return the commit
   */
  public String commit() {
    return commit;
  }

  /**
   * The probe of the signing key.
   *
   * @return the probe, or {@code null}
   */
  public @Nullable SigningKeyProbe signingKey() {
    return signingKey;
  }

  @Override
  public String toString() {
    return "HealthSetup[token="
        + (token == null ? "none" : "set")
        + ", version="
        + version
        + ", commit="
        + commit
        + "]";
  }
}
