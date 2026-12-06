package org.openfitnessframework.off.engine.server.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.runner.RemoteChecks;
import org.openfitnessframework.off.engine.server.HealthSetup;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * The health components of the OFE (PROJ-3, {@code docs/operations.md} section "Health"): only the
 * configured ones are listed (EC-1).
 *
 * <ul>
 *   <li>{@value #SIGNING_KEY} (critical): the private key loads and its {@code kid} is in the
 *       published JWKS (AC-6);
 *   <li>{@value #STORAGE} (critical): the data and the job directory are writable;
 *   <li>{@value #RUNNER} (critical, only with {@code checks.runner=remote}): connected, last {@code
 *       hello} matched, a {@code ping} is answered (AC-7);
 *   <li>{@value #GATEWAY_JWKS} (never critical, only with a gateway): a fresh copy or a successful
 *       refresh (AC-8).
 * </ul>
 */
public final class HealthComponents {

  /** Name of the signing key component. */
  public static final String SIGNING_KEY = "signing-key";

  /** Name of the storage component. */
  public static final String STORAGE = "storage";

  /** Name of the runner component. */
  public static final String RUNNER = "runner";

  /** Name of the gateway JWKS component. */
  public static final String GATEWAY_JWKS = "gateway-jwks";

  /** How long the runner probe waits for the answer to its {@code ping}; below the 3 s timeout. */
  static final Duration PING_TIMEOUT = Duration.ofMillis(2500);

  private HealthComponents() {}

  /**
   * The configured components.
   *
   * @param signingKey the probe of the signing key, or {@code null} (then only the published JWKS
   *     must have a key)
   * @param issuerJwks the published JWKS
   * @param data the data directory
   * @param jobs the job directory
   * @param runner the check runner connection, or {@code null} with {@code checks.runner=local}
   * @param gatewayJwks the gateway's JWKS cache, or {@code null} without a gateway
   * @return the components in report order
   */
  public static List<HealthComponent> of(
      HealthSetup.@Nullable SigningKeyProbe signingKey,
      String issuerJwks,
      DirectoryProbe data,
      DirectoryProbe jobs,
      @Nullable RemoteChecks runner,
      @Nullable GatewayJwks gatewayJwks) {
    Set<String> published = kids(issuerJwks);
    List<HealthComponent> components = new ArrayList<>();
    components.add(new HealthComponent(SIGNING_KEY, true, () -> signingKey(signingKey, published)));
    components.add(
        new HealthComponent(
            STORAGE,
            true,
            () -> {
              if (!data.isWritable()) {
                return "data directory not writable";
              }
              return jobs.isWritable() ? null : "job directory not writable";
            }));
    if (runner != null) {
      components.add(new HealthComponent(RUNNER, true, () -> runner(runner)));
    }
    if (gatewayJwks != null) {
      components.add(
          new HealthComponent(
              GATEWAY_JWKS, false, () -> gatewayJwks.checkHealth() ? null : "refresh failed"));
    }
    return List.copyOf(components);
  }

  static @Nullable String signingKey(
      HealthSetup.@Nullable SigningKeyProbe probe, Set<String> published) {
    if (probe == null) {
      return published.isEmpty() ? "kid not in JWKS" : null;
    }
    String kid = probe.currentKid();
    if (kid == null) {
      return "key not loadable";
    }
    return published.contains(kid) ? null : "kid not in JWKS";
  }

  static @Nullable String runner(RemoteChecks runner) throws InterruptedException {
    return runnerError(runner.probe(PING_TIMEOUT));
  }

  /**
   * The error text of a runner probe; a runner that does not answer the ping is reported like any
   * other component that does not respond (PROJ-3 AC-9).
   */
  static @Nullable String runnerError(RemoteChecks.Probe probe) {
    return switch (probe) {
      case READY -> null;
      case NOT_CONNECTED -> "not connected";
      case HELLO_MISMATCH -> "hello mismatch";
      case PING_UNANSWERED -> HealthChecks.TIMEOUT_ERROR;
    };
  }

  /** The {@code kid}s of a JWKS; empty when it cannot be read. */
  static Set<String> kids(String jwks) {
    Set<String> kids = new HashSet<>();
    try {
      JsonNode keys = Json.MAPPER.readTree(jwks).path("keys");
      for (JsonNode key : keys) {
        JsonNode kid = key.path("kid");
        if (kid.isString()) {
          kids.add(kid.asString());
        }
      }
    } catch (JacksonException e) {
      // no kids: the signing-key component reports "kid not in JWKS"
    }
    return Set.copyOf(kids);
  }
}
