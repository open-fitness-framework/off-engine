package org.openfitnessframework.off.engine.server.internal;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code /readyz} and {@code /health} (PROJ-3).
 *
 * <ul>
 *   <li>{@code /readyz}: 200 when every critical component is up, otherwise 503; the body is only
 *       {@code {"status":"ok"}} or {@code {"status":"unavailable"}} (AC-2).
 *   <li>{@code /health}: 401 without details unless the request carries the health token (AC-3);
 *       otherwise {@code status}, {@code version}, {@code commit}, {@code checksRunner} and one
 *       entry per configured component in {@code checks}; 503 when a critical component is down
 *       (AC-4, AC-5).
 * </ul>
 */
public final class HealthEndpoints {

  private static final String JSON = "application/json";
  private static final String NO_STORE = "no-store";
  private static final String OK = "{\"status\":\"ok\"}";
  private static final String UNAVAILABLE = "{\"status\":\"unavailable\"}";

  private final HealthChecks checks;
  private final HealthToken token;
  private final String version;
  private final String commit;
  private final String checksRunner;

  /**
   * Creates the endpoints.
   *
   * @param checks the configured components
   * @param token the health token
   * @param version the version reported in {@code /health}
   * @param commit the commit reported in {@code /health}
   * @param checksRunner where checks run ({@code remote} or {@code local}, EC-4)
   */
  public HealthEndpoints(
      HealthChecks checks, HealthToken token, String version, String commit, String checksRunner) {
    this.checks = Objects.requireNonNull(checks, "checks");
    this.token = Objects.requireNonNull(token, "token");
    this.version = Objects.requireNonNull(version, "version");
    this.commit = Objects.requireNonNull(commit, "commit");
    this.checksRunner = Objects.requireNonNull(checksRunner, "checksRunner");
  }

  /**
   * Whether every critical component is up.
   *
   * @return {@code true} if the service is ready
   */
  public boolean isReady() {
    return HealthChecks.status(checks.check(true)) != HealthChecks.Status.DOWN;
  }

  /**
   * Answers {@code /readyz}.
   *
   * @param ctx the request
   */
  public void readyz(Context ctx) {
    boolean ok = isReady();
    ctx.status(ok ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
        .header("Cache-Control", NO_STORE)
        .contentType(JSON)
        .result(ok ? OK : UNAVAILABLE);
  }

  /**
   * Answers {@code /health}.
   *
   * @param ctx the request
   * @throws ApiException {@code 401} without the health token
   */
  public void health(Context ctx) {
    if (!token.accepts(ctx.header("Authorization"))) {
      throw new ApiException(
          ServiceCode.UNAUTHORIZED,
          "unauthorized",
          List.of(),
          Map.of("WWW-Authenticate", "Bearer"));
    }
    List<HealthChecks.Result> results = checks.check(false);
    HealthChecks.Status status = HealthChecks.status(results);
    ObjectNode out = Json.object();
    out.put("status", status.text());
    out.put("version", version);
    out.put("commit", commit);
    out.put("checksRunner", checksRunner);
    ObjectNode entries = out.putObject("checks");
    for (HealthChecks.Result result : results) {
      ObjectNode entry = entries.putObject(result.name());
      entry.put("status", result.up() ? "up" : "down");
      entry.put("critical", result.critical());
      String error = result.error();
      if (result.up() || error == null) {
        entry.put("latencyMs", result.latencyMs());
      } else {
        entry.put("error", error);
      }
      result.details().entrySet().stream()
          .sorted(Map.Entry.comparingByKey())
          .forEach(d -> entry.set(d.getKey(), Json.MAPPER.valueToTree(d.getValue())));
    }
    ctx.status(status == HealthChecks.Status.DOWN ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK)
        .header("Cache-Control", NO_STORE)
        .contentType(JSON)
        .result(Json.bytes(out));
  }
}
