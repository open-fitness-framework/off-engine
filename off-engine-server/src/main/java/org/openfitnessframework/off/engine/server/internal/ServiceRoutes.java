package org.openfitnessframework.off.engine.server.internal;

import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.http.HttpStatus;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.order.ManifestLocation;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.SnapshotLocation;
import org.openfitnessframework.off.engine.server.ServicePaths;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The endpoints of the HTTP service (PROJ-13), all described in {@code openapi/openapi.yaml}: the
 * job API under {@code /v1/jobs}, the issuer's JWKS, the evidence files and the operational
 * endpoints. Errors are RFC 9457 problem JSON with a stable code.
 */
public final class ServiceRoutes {

  /** The largest request body, in bytes (1 MiB). */
  public static final int MAX_BODY_BYTES = 1024 * 1024;

  /** Default page size of the job listing. */
  public static final int DEFAULT_LIMIT = 20;

  /** Largest page size of the job listing. */
  public static final int MAX_LIMIT = 100;

  /** Media type of the signed report. */
  public static final String VC_JWT = "application/vc+jwt";

  /** Media type of the JWKS. */
  public static final String JWK_SET = "application/jwk-set+json";

  /** Media type of problems. */
  public static final String PROBLEM_JSON = "application/problem+json";

  private static final String FORWARDED_FOR = "X-Forwarded-For";
  private static final String JSON = "application/json";
  private static final String NO_STORE = "no-store";
  private static final Pattern UUID_V4 =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
  private static final String OK = "{\"status\":\"ok\"}";

  /** Authenticates job requests. */
  @FunctionalInterface
  public interface Authenticator {
    /**
     * Authenticates a request.
     *
     * @param authorization the {@code Authorization} header, or {@code null}
     * @param forwardedFor the {@code X-Forwarded-For} header, or {@code null} (logged with {@code
     *     auth.rejected})
     * @return the caller
     * @throws ApiException {@code 401} or {@code 503}
     */
    GatewayTokens.Caller authenticate(
        @Nullable String authorization, @Nullable String forwardedFor);
  }

  private final JobService jobs;
  private final Authenticator auth;
  private final Supplier<String> baseUrl;
  private final ServicePaths paths;
  private final byte[] issuerJwks;
  private final String openApi;
  private final HealthEndpoints health;
  private final EvidenceFiles evidence;
  private final Path orderBase;

  /**
   * Creates the routes.
   *
   * @param jobs the job service
   * @param auth the authenticator of job requests
   * @param baseUrl the public base URL (ending with {@code /}) every link is built from
   * @param paths the issuer and evidence paths
   * @param issuerJwks the issuer's JWKS
   * @param openApi the OpenAPI document as JSON
   * @param health {@code /readyz} and {@code /health} (PROJ-3)
   * @param evidence the evidence files
   * @param orderBase the folder relative paths of orders resolve against (they are refused anyway)
   */
  public ServiceRoutes(
      JobService jobs,
      Authenticator auth,
      Supplier<String> baseUrl,
      ServicePaths paths,
      byte[] issuerJwks,
      String openApi,
      HealthEndpoints health,
      EvidenceFiles evidence,
      Path orderBase) {
    this.jobs = Objects.requireNonNull(jobs, "jobs");
    this.auth = Objects.requireNonNull(auth, "auth");
    this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
    this.paths = Objects.requireNonNull(paths, "paths");
    this.issuerJwks = issuerJwks.clone();
    this.openApi = Objects.requireNonNull(openApi, "openApi");
    this.health = Objects.requireNonNull(health, "health");
    this.evidence = Objects.requireNonNull(evidence, "evidence");
    this.orderBase = Objects.requireNonNull(orderBase, "orderBase");
  }

  /**
   * Registers every endpoint, the security headers and the error handling.
   *
   * @param cfg the Javalin configuration
   */
  public void register(JavalinConfig cfg) {
    cfg.http.prefer405over404 = true;
    cfg.http.maxRequestSize = MAX_BODY_BYTES;
    cfg.routes.before(ctx -> {
      RequestIds.begin(ctx);
      ctx.header("X-Content-Type-Options", "nosniff");
    });
    cfg.requestLogger.http(RequestIds::finished);

    cfg.routes.get("/livez", ctx -> status(ctx, HttpStatus.OK, OK));
    cfg.routes.get("/readyz", health::readyz);
    cfg.routes.get("/health", health::health);
    cfg.routes.get("/openapi.json", ctx -> status(ctx, HttpStatus.OK, openApi));
    cfg.routes.get(ServicePaths.WELL_KNOWN_JWKS, this::jwks);
    String issuerPath = paths.issuerPath();
    if (issuerPath != null) {
      cfg.routes.get(issuerPath, this::jwks);
    }
    String evidencePrefix = paths.evidencePrefix();
    if (evidencePrefix != null) {
      cfg.routes.get(
          evidencePrefix + "{sha256}", ctx -> evidence.serve(ctx, ctx.pathParam("sha256")));
    }

    cfg.routes.post("/v1/jobs", this::submit);
    cfg.routes.get("/v1/jobs", this::list);
    cfg.routes.get("/v1/jobs/{id}", this::get);
    cfg.routes.delete("/v1/jobs/{id}", this::cancel);
    cfg.routes.get("/v1/jobs/{id}/report", this::report);

    cfg.routes.exception(ApiException.class, (e, ctx) -> problem(ctx, e));
    cfg.routes.exception(
        HttpResponseException.class,
        (e, ctx) -> problem(ctx, new ApiException(codeOf(e.getStatus()), detailOf(e.getStatus()))));
    cfg.routes.exception(
        Exception.class,
        (e, ctx) -> {
          OfeEvent.REQUEST_ERROR
              .line()
              .with("method", ctx.method().name())
              .with("route", RequestIds.route(ctx))
              .exception(e)
              .log();
          problem(ctx, new ApiException(ServiceCode.INTERNAL_ERROR, "internal error"));
        });
    cfg.routes.error(
        HttpStatus.NOT_FOUND,
        ctx -> {
          if (!isProblem(ctx)) {
            problem(ctx, new ApiException(ServiceCode.NOT_FOUND, "not found"));
          }
        });
    cfg.routes.error(
        HttpStatus.METHOD_NOT_ALLOWED,
        ctx -> {
          if (!isProblem(ctx)) {
            problem(ctx, new ApiException(ServiceCode.METHOD_NOT_ALLOWED, "method not allowed"));
          }
        });
  }

  // ------------------------------------------------------------------------------------ jobs

  private void submit(Context ctx) {
    GatewayTokens.Caller caller = authenticate(ctx);
    if (!caller.maySubmit()) {
      GatewayTokens.rejected(GatewayTokens.ROLE_MISSING, ctx.header(FORWARDED_FOR));
      throw new ApiException(ServiceCode.FORBIDDEN, "the token lacks the role to submit jobs");
    }
    if (jobs.isShuttingDown()) {
      throw new ApiException(ServiceCode.SHUTTING_DOWN, "the service is shutting down");
    }
    String type = ctx.header("Content-Type");
    if (type == null || !mediaType(type).equals(JSON)) {
      throw new ApiException(
          ServiceCode.UNSUPPORTED_MEDIA_TYPE, "the order must be sent as application/json");
    }
    byte[] body = body(ctx);
    EngineValidation<Order> read = Order.read(body, orderBase);
    if (!read.isValid()) {
      throw invalid(ServiceCode.ORDER_INVALID, "the order is invalid", read.violations());
    }
    Order order = read.value();
    List<EngineViolation> local = localPaths(order);
    if (!local.isEmpty()) {
      throw invalid(
          ServiceCode.LOCAL_PATH_NOT_ALLOWED,
          "the service reads data only from URLs, never from its own file system",
          local);
    }
    List<EngineViolation> violations = jobs.runner().validate(order);
    if (!violations.isEmpty()) {
      throw invalid(ServiceCode.ORDER_INVALID, "the order cannot be assessed", violations);
    }
    JobView job = jobs.submit(caller.subject(), order);
    ctx.header("Location", jobUrl(job.id()));
    job(ctx, HttpStatus.ACCEPTED, job);
  }

  private void list(Context ctx) {
    GatewayTokens.Caller caller = authenticate(ctx);
    int limit = limit(ctx.queryParam("limit"));
    String cursor = ctx.queryParam("cursor");
    if (cursor != null && cursor.isEmpty()) {
      throw new ApiException(ServiceCode.INVALID_PARAMETER, "cursor is not a valid cursor");
    }
    JobService.Page page = jobs.list(caller.subject(), limit, cursor);
    ObjectNode out = Json.object();
    ArrayNode array = out.putArray("jobs");
    for (JobView view : page.jobs()) {
      array.add(jobJson(view));
    }
    String next = page.nextCursor();
    if (next == null) {
      out.putNull("nextCursor");
    } else {
      out.put("nextCursor", next);
    }
    ctx.status(HttpStatus.OK)
        .header("Cache-Control", NO_STORE)
        .contentType(JSON)
        .result(Json.bytes(out));
  }

  private void get(Context ctx) {
    GatewayTokens.Caller caller = authenticate(ctx);
    job(ctx, HttpStatus.OK, find(ctx, caller));
  }

  private void cancel(Context ctx) {
    GatewayTokens.Caller caller = authenticate(ctx);
    UUID id = jobId(ctx);
    job(ctx, HttpStatus.OK, jobs.cancel(id, caller.subject()));
  }

  private void report(Context ctx) {
    GatewayTokens.Caller caller = authenticate(ctx);
    JobView job = find(ctx, caller);
    JobView.ReportSummary summary = job.report();
    if (job.status() != JobStatus.SUCCEEDED || summary == null) {
      throw new ApiException(
          ServiceCode.JOB_NOT_SUCCEEDED,
          "the job is " + job.status().json() + "; only a succeeded job has a report");
    }
    byte[] jws;
    try {
      jws = jobs.reports().read(summary.digest().value());
    } catch (IOException e) {
      throw new UncheckedIOException("the stored report cannot be read", e);
    }
    ctx.status(HttpStatus.OK).header("Cache-Control", NO_STORE).contentType(VC_JWT).result(jws);
  }

  private GatewayTokens.Caller authenticate(Context ctx) {
    return auth.authenticate(ctx.header("Authorization"), ctx.header(FORWARDED_FOR));
  }

  private JobView find(Context ctx, GatewayTokens.Caller caller) {
    UUID id = jobId(ctx);
    return jobs.find(id, caller.subject())
        .orElseThrow(() -> new ApiException(ServiceCode.NOT_FOUND, "no such job"));
  }

  /** A job id that is not a UUIDv4 is answered like a job that does not exist (EC-5). */
  private static UUID jobId(Context ctx) {
    String text = ctx.pathParam("id");
    if (!UUID_V4.matcher(text).matches()) {
      throw new ApiException(ServiceCode.NOT_FOUND, "no such job");
    }
    return UUID.fromString(text);
  }

  private void job(Context ctx, HttpStatus status, JobView view) {
    ctx.status(status)
        .header("Cache-Control", NO_STORE)
        .contentType(JSON)
        .result(Json.bytes(jobJson(view)));
  }

  private ObjectNode jobJson(JobView view) {
    ObjectNode node = Json.object();
    node.put("id", view.id().toString());
    node.put("status", view.status().json());
    Json.putTime(node, "createdAt", view.createdAt());
    Json.putTime(node, "startedAt", view.startedAt());
    Json.putTime(node, "finishedAt", view.finishedAt());
    ObjectNode links = node.putObject("links");
    links.put("self", jobUrl(view.id()));
    JobView.ReportSummary report = view.report();
    if (report != null) {
      String href = jobUrl(view.id()) + "/report";
      links.put("report", href);
      ObjectNode r = node.putObject("report");
      r.put("id", report.reportId());
      ObjectNode jws = r.putObject("jws");
      jws.put("id", report.reportId());
      ObjectNode digest = jws.putObject("digest");
      digest.put("algorithm", report.digest().algorithm());
      digest.put("value", report.digest().value());
      r.put("href", href);
      ObjectNode counts = node.putObject("counts");
      report.counts().forEach(counts::put);
    }
    JobView.JobProblem problem = view.problem();
    if (problem != null) {
      ObjectNode p = node.putObject("problem");
      p.put("code", problem.code());
      p.put("detail", problem.detail());
      Json.addViolations(p.putArray("violations"), problem.violations());
    }
    JobView.Publication publication = view.publication();
    if (publication != null) {
      ObjectNode p = node.putObject("publication");
      p.put("status", publication.status());
      if (publication.url() != null) {
        p.put("url", publication.url());
      }
      if (publication.code() != null) {
        p.put("code", publication.code());
      }
    }
    return node;
  }

  private String jobUrl(UUID id) {
    return baseUrl.get() + "v1/jobs/" + id;
  }

  private static int limit(@Nullable String text) {
    if (text == null) {
      return DEFAULT_LIMIT;
    }
    try {
      int limit = Integer.parseInt(text);
      if (limit >= 1 && limit <= MAX_LIMIT) {
        return limit;
      }
    } catch (NumberFormatException e) {
      // answered below
    }
    throw new ApiException(
        ServiceCode.INVALID_PARAMETER, "limit must be a whole number from 1 to " + MAX_LIMIT);
  }

  /** Every local path of an order: the service never reads its own file system (AC-8). */
  static List<EngineViolation> localPaths(Order order) {
    List<EngineViolation> out = new java.util.ArrayList<>();
    if (order.snapshot().location() instanceof SnapshotLocation.Local) {
      out.add(
          new EngineViolation(
              ServiceCode.LOCAL_PATH_NOT_ALLOWED.name(),
              EngineViolation.ORDER,
              "/snapshot/location/path",
              "snapshot.location must be a URL ({\"url\"} or {\"files\"}), not a path"));
    }
    if (order.snapshot().manifest() instanceof ManifestLocation.Local) {
      out.add(
          new EngineViolation(
              ServiceCode.LOCAL_PATH_NOT_ALLOWED.name(),
              EngineViolation.ORDER,
              "/snapshot/manifest/path",
              "snapshot.manifest must be a URL ({\"url\"}), not a path"));
    }
    return out;
  }

  private static byte[] body(Context ctx) {
    String length = ctx.header("Content-Length");
    if (length != null) {
      try {
        if (Long.parseLong(length.strip()) > MAX_BODY_BYTES) {
          throw tooLarge();
        }
      } catch (NumberFormatException e) {
        // Jetty answers a malformed Content-Length itself; the read below is capped anyway
      }
    }
    try (InputStream in = ctx.req().getInputStream()) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        out.write(buffer, 0, n);
        if (out.size() > MAX_BODY_BYTES) {
          throw tooLarge();
        }
      }
      return out.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException("the request body cannot be read", e);
    }
  }

  private static ApiException tooLarge() {
    return new ApiException(
        ServiceCode.REQUEST_TOO_LARGE,
        "the request body is larger than " + MAX_BODY_BYTES + " bytes");
  }

  private static ApiException invalid(
      ServiceCode code, String detail, List<EngineViolation> violations) {
    return new ApiException(code, detail, violations, Map.of());
  }

  private static String mediaType(String header) {
    int semicolon = header.indexOf(';');
    return (semicolon < 0 ? header : header.substring(0, semicolon))
        .strip()
        .toLowerCase(Locale.ROOT);
  }

  // ------------------------------------------------------------------------------------ public

  private void jwks(Context ctx) {
    ctx.status(HttpStatus.OK)
        .header("Cache-Control", "public, max-age=300")
        .contentType(JWK_SET)
        .result(issuerJwks);
  }

  private static void status(Context ctx, HttpStatus status, String body) {
    ctx.status(status).header("Cache-Control", NO_STORE).contentType(JSON).result(body);
  }

  // ------------------------------------------------------------------------------------ problems

  private static final String PROBLEM_ATTRIBUTE = "ofe.problem";

  private static boolean isProblem(Context ctx) {
    return ctx.attribute(PROBLEM_ATTRIBUTE) != null;
  }

  /**
   * Writes a problem: {@code type}, {@code title}, {@code status}, {@code code}, {@code detail} and
   * for invalid orders {@code violations}.
   *
   * @param ctx the context
   * @param e the problem
   */
  public static void problem(Context ctx, ApiException e) {
    ServiceCode code = e.code();
    ObjectNode node = Json.object();
    node.put("type", "https://open-fitness-framework.org/ofe/problems/" + code.name());
    node.put("title", code.title());
    node.put("status", code.status());
    node.put("code", code.name());
    String detail = e.getMessage();
    if (detail != null) {
      node.put("detail", detail);
    }
    if (!e.violations().isEmpty()) {
      Json.addViolations(node.putArray("violations"), e.violations());
    }
    ctx.attribute(PROBLEM_ATTRIBUTE, "yes");
    e.headers().forEach(ctx::header);
    ctx.status(code.status())
        .header("Cache-Control", NO_STORE)
        .contentType(PROBLEM_JSON)
        .result(Json.bytes(node));
  }

  private static ServiceCode codeOf(int status) {
    return switch (status) {
      case 404 -> ServiceCode.NOT_FOUND;
      case 405 -> ServiceCode.METHOD_NOT_ALLOWED;
      case 413 -> ServiceCode.REQUEST_TOO_LARGE;
      default -> ServiceCode.INTERNAL_ERROR;
    };
  }

  private static String detailOf(int status) {
    return switch (status) {
      case 404 -> "not found";
      case 405 -> "method not allowed";
      case 413 -> "the request body is larger than " + MAX_BODY_BYTES + " bytes";
      default -> "internal error";
    };
  }
}
