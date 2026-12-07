package org.openfitnessframework.off.engine.publish;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.download.TestTls;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stand-in OFF Catalogue for the PROJ-17 tests (AC-22): HTTPS on {@code 127.0.0.1} with the
 * server certificate of the test CA ({@link TestTls}, generated at test time), serving {@code GET
 * /v1/publisher}, {@code POST /v1/artifacts} (evidence) and {@code POST /v1/reports} below {@value
 * #BASE_PATH}. It behaves like the OFC where the tests need it (gateway tokens with or without the
 * publisher role, the evidence media-type allowlist, {@code Content-Digest}, {@code 200} for what
 * it holds, {@code 201} for new bytes) and answers scripted refusals or outages on demand. Every
 * request and answer is checked against the pinned copy of the OFC's {@code openapi.yaml} ({@link
 * OfcContract}); {@link #violations()} lists every mismatch.
 */
public final class StandInOfc implements AutoCloseable {

  /** The path the stand-in serves below; the base URL ends with it. */
  public static final String BASE_PATH = "/ofc/";

  /** The evidence media types the OFC accepts by default (its openapi.yaml). */
  public static final Set<String> EVIDENCE_MEDIA_TYPES =
      Set.of(
          "application/json",
          "application/ld+json",
          "application/geo+json",
          "text/csv",
          "text/plain",
          "application/xml",
          "application/pdf",
          "application/zip",
          "application/gzip",
          "image/png",
          "image/jpeg");

  /** The operations. */
  public enum Op {
    /** {@code GET /v1/publisher}. */
    PUBLISHER("GET", "/v1/publisher"),
    /** {@code POST /v1/artifacts} (evidence, and method, schema or configuration with an id). */
    EVIDENCE("POST", "/v1/artifacts"),
    /** {@code POST /v1/reports}. */
    REPORT("POST", "/v1/reports"),
    /** {@code GET /v1/artifacts?id=} (public, PROJ-18). */
    LOOKUP("GET", "/v1/artifacts"),
    /** {@code POST /v1/definitions} (PROJ-18). */
    DEFINITION("POST", "/v1/definitions");

    final String method;
    final String path;

    Op(String method, String path) {
      this.method = method;
      this.path = path;
    }
  }

  /**
   * A received request.
   *
   * @param op the operation
   * @param query the query parameters
   * @param headers the headers, lower-case names
   * @param body the body
   */
  @SuppressWarnings("ArrayRecordComponent") // test data, never mutated
  public record Request(
      Op op, Map<String, String> query, Map<String, String> headers, byte[] body) {
    /**
     * A header.
     *
     * @param name the name, any case
     * @return the value, or {@code null}
     */
    public @Nullable String header(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }
  }

  private record Scripted(
      int status, String code, @Nullable Integer retryAfter, List<String> violations) {}

  private record Stored(
      String artifactType,
      String mediaType,
      int size,
      Instant storedAt,
      @Nullable ObjectNode report) {}

  /** An id held by the stand-in: its owner (a token), artifact type and digests, oldest first. */
  private record Held(String owner, String artifactType, List<String> digests) {}

  /** The media types of the typed uploads the stand-in accepts (the OFC's default lists). */
  private static final Map<String, Set<String>> TYPED_MEDIA_TYPES =
      Map.of(
          "method", Set.of("text/markdown", "text/plain", "application/pdf", "application/json"),
          "schema",
              Set.of(
                  "application/schema+json",
                  "application/json",
                  "application/xml",
                  "text/turtle",
                  "application/ld+json"),
          "configuration", Set.of("application/json", "application/yaml", "text/plain"));

  private final Map<String, Held> ids = new ConcurrentHashMap<>();
  private final Map<String, String> versions = new ConcurrentHashMap<>();
  private volatile int pageSize = 1000;
  private final HttpsServer server;
  private final Map<String, Boolean> tokens = new ConcurrentHashMap<>();
  private final Map<String, Stored> stored = new ConcurrentHashMap<>();
  private final Map<Op, Deque<Scripted>> scripted = new EnumMap<>(Op.class);
  private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
  private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
  private volatile boolean equivocation;
  private volatile boolean relativeLocation;

  /**
   * Starts the stand-in on a free port.
   *
   * @throws IOException if it cannot listen
   */
  public StandInOfc() throws IOException {
    this(0);
  }

  /**
   * Starts the stand-in on a port.
   *
   * @param port the port, or 0 for a free one
   * @throws IOException if it cannot listen
   */
  public StandInOfc(int port) throws IOException {
    server =
        HttpsServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(TestTls.get().trustedServer()));
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(BASE_PATH, this::handle);
    for (Op op : Op.values()) {
      scripted.put(op, new ArrayDeque<>());
    }
    server.start();
  }

  /**
   * The base URL, {@code https://localhost:<port>/ofc/}.
   *
   * @return the URL
   */
  public String baseUrl() {
    return "https://localhost:" + port() + BASE_PATH;
  }

  /**
   * The port.
   *
   * @return the port
   */
  public int port() {
    return server.getAddress().getPort();
  }

  /**
   * The PEM file of the test CA that signed the stand-in's certificate (for {@code ofc.caFile}).
   *
   * @return the file
   */
  public static Path caPem() {
    return TestTls.get().caPem();
  }

  /**
   * Accepts a gateway token.
   *
   * @param token the token
   * @param publisher whether it carries the publisher role
   * @return this stand-in
   */
  public StandInOfc token(String token, boolean publisher) {
    tokens.put(token, publisher);
    return this;
  }

  /**
   * Answers the next request of an operation with a problem, before any other check.
   *
   * @param op the operation
   * @param status the status, documented for the operation
   * @param code the problem code
   * @param retryAfter the {@code Retry-After} seconds, or {@code null}
   * @return this stand-in
   */
  public StandInOfc script(Op op, int status, String code, @Nullable Integer retryAfter) {
    return script(op, status, code, retryAfter, List.of());
  }

  /**
   * Answers the next request of an operation with a problem that lists violations.
   *
   * @param op the operation
   * @param status the status, documented for the operation
   * @param code the problem code
   * @param retryAfter the {@code Retry-After} seconds, or {@code null}
   * @param violations the codes of the problem's {@code violations}
   * @return this stand-in
   */
  public StandInOfc script(
      Op op, int status, String code, @Nullable Integer retryAfter, List<String> violations) {
    synchronized (scripted) {
      java.util.Objects.requireNonNull(scripted.get(op))
          .addLast(new Scripted(status, code, retryAfter, List.copyOf(violations)));
    }
    return this;
  }

  /**
   * Flags every stored report as an equivocation.
   *
   * @param on whether to flag
   * @return this stand-in
   */
  public StandInOfc equivocation(boolean on) {
    equivocation = on;
    return this;
  }

  /**
   * Sends {@code Location} as an absolute path instead of an absolute URL.
   *
   * @param on whether to send it relative
   * @return this stand-in
   */
  public StandInOfc relativeLocation(boolean on) {
    relativeLocation = on;
    return this;
  }

  /**
   * Holds bytes under an id as if a publisher had stored them before (PROJ-18 tests).
   *
   * @param owner the owning publisher's token (another token makes it "another publisher")
   * @param artifactType the artifact type, e.g. {@code method} or {@code definition}
   * @param id the id
   * @param bytes the bytes
   * @param mediaType the media type
   * @return the SHA-256 hex of the bytes
   */
  public String hold(String owner, String artifactType, String id, byte[] bytes, String mediaType) {
    String hex = Digests.sha256(bytes).value();
    stored.putIfAbsent(hex, new Stored(artifactType, mediaType, bytes.length, Instant.now(), null));
    ids.compute(
        id,
        (k, held) -> {
          List<String> digests = new ArrayList<>(held == null ? List.of() : held.digests());
          if (!digests.contains(hex)) {
            digests.add(hex);
          }
          return new Held(
              held == null ? owner : held.owner(),
              held == null ? artifactType : held.artifactType(),
              List.copyOf(digests));
        });
    if (artifactType.equals("definition")) {
      JsonNode doc = OfcContract.JSON.readTree(bytes);
      versions.putIfAbsent(id + " " + doc.path("version").asString(""), hex);
    }
    return hex;
  }

  /**
   * The digests held under an id.
   *
   * @param id the id
   * @return the digests, oldest first (empty when the id is not held)
   */
  public List<String> digests(String id) {
    Held held = ids.get(id);
    return held == null ? List.of() : held.digests();
  }

  /**
   * Sets the page size of the id lookup (to test paging).
   *
   * @param size the number of refs per page
   * @return this stand-in
   */
  public StandInOfc pageSize(int size) {
    pageSize = size;
    return this;
  }

  /**
   * The received requests.
   *
   * @return a copy
   */
  public List<Request> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  /**
   * The number of requests of an operation.
   *
   * @param op the operation
   * @return the count
   */
  public long count(Op op) {
    return requests().stream().filter(r -> r.op() == op).count();
  }

  /**
   * Whether the stand-in holds bytes with this digest.
   *
   * @param sha256 the SHA-256 hex
   * @return {@code true} when stored
   */
  public boolean holds(String sha256) {
    return stored.containsKey(sha256);
  }

  /**
   * The mismatches with the pinned OpenAPI document.
   *
   * @return a copy
   */
  public List<String> violations() {
    synchronized (violations) {
      return List.copyOf(violations);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }

  // ------------------------------------------------------------------------------ handling

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getRawPath().substring(BASE_PATH.length() - 1);
      Op op = null;
      for (Op candidate : Op.values()) {
        if (candidate.path.equals(path) && candidate.method.equals(exchange.getRequestMethod())) {
          op = candidate;
        }
      }
      byte[] body;
      try (InputStream in = exchange.getRequestBody()) {
        body = in.readNBytes(32 * 1024 * 1024);
      }
      if (op == null) {
        violations.add(exchange.getRequestMethod() + " " + path + ": not an OFC operation");
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      Map<String, String> headers = new LinkedHashMap<>();
      exchange
          .getRequestHeaders()
          .forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), String.join(", ", v)));
      Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
      Request request = new Request(op, query, headers, body);
      requests.add(request);
      violations.addAll(OfcContract.get().checkRequest(op.method, op.path, query, headers));
      Answer answer = answer(request);
      Map<String, String> out = new LinkedHashMap<>(answer.headers);
      out.put("Cache-Control", "no-store");
      if (answer.body != null) {
        out.put("Content-Type", answer.contentType);
      }
      violations.addAll(
          OfcContract.get()
              .checkAnswer(
                  op.method,
                  op.path,
                  answer.status,
                  out,
                  answer.body == null ? null : answer.contentType,
                  answer.body));
      out.forEach((k, v) -> exchange.getResponseHeaders().set(k, v));
      byte[] bytes = answer.body == null ? new byte[0] : answer.body;
      exchange.sendResponseHeaders(answer.status, bytes.length == 0 ? -1 : bytes.length);
      if (bytes.length > 0) {
        try (OutputStream os = exchange.getResponseBody()) {
          os.write(bytes);
        }
      }
    } catch (RuntimeException e) {
      violations.add("stand-in failed: " + e);
      throw e;
    }
  }

  private static final class Answer {
    final int status;
    final Map<String, String> headers = new LinkedHashMap<>();
    byte @Nullable [] body;
    String contentType = "application/json";

    Answer(int status) {
      this.status = status;
    }
  }

  private Answer answer(Request request) {
    Scripted next;
    synchronized (scripted) {
      next = java.util.Objects.requireNonNull(scripted.get(request.op())).pollFirst();
    }
    if (next != null) {
      Answer a = problem(next.status(), next.code());
      if (!next.violations().isEmpty()) {
        addViolations(a, next.violations());
      }
      if (next.retryAfter() != null) {
        a.headers.put("Retry-After", Integer.toString(next.retryAfter()));
      }
      if (next.status() == 401) {
        a.headers.put("WWW-Authenticate", "Bearer");
      }
      return a;
    }
    if (request.op() == Op.LOOKUP) {
      return lookup(request);
    }
    String authorization = request.header("Authorization");
    Boolean publisher =
        (authorization != null && authorization.startsWith("Bearer "))
            ? tokens.get(authorization.substring("Bearer ".length()))
            : null;
    if (publisher == null) {
      Answer a = problem(401, "AUTHENTICATION_FAILED");
      a.headers.put("WWW-Authenticate", "Bearer");
      return a;
    }
    return switch (request.op()) {
      case PUBLISHER -> {
        ObjectNode node = OfcContract.JSON.createObjectNode();
        node.put(
            "sub", "stand-in-" + Integer.toHexString(String.valueOf(authorization).hashCode()));
        node.put("publisher", publisher);
        yield json(200, node);
      }
      case EVIDENCE -> {
        if (!publisher) {
          yield problem(403, "PUBLISHER_ROLE_REQUIRED");
        }
        String type = request.query().get("artifactType");
        yield "evidence".equals(type) || !TYPED_MEDIA_TYPES.containsKey(String.valueOf(type))
            ? evidence(request)
            : typed(request, String.valueOf(type), String.valueOf(authorization));
      }
      case REPORT -> publisher ? report(request) : problem(403, "PUBLISHER_ROLE_REQUIRED");
      case DEFINITION ->
          publisher
              ? definition(request, String.valueOf(authorization))
              : problem(403, "PUBLISHER_ROLE_REQUIRED");
      case LOOKUP -> lookup(request);
    };
  }

  private Answer evidence(Request request) {
    String type = String.valueOf(request.header("Content-Type"));
    String bare = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!"evidence".equals(request.query().get("artifactType"))) {
      return problem(422, "ARTIFACT_TYPE_NOT_ACCEPTED");
    }
    if (!EVIDENCE_MEDIA_TYPES.contains(bare)) {
      return problem(415, "UNSUPPORTED_MEDIA_TYPE");
    }
    if (request.body().length > 16 * 1024 * 1024) {
      return problem(413, "UPLOAD_TOO_LARGE");
    }
    String hex = Digests.sha256(request.body()).value();
    Answer digest = checkDigest(request, hex);
    if (digest != null) {
      return digest;
    }
    Stored held = stored.get(hex);
    if (held != null) {
      if (!held.artifactType().equals("evidence") || !held.mediaType().equals(type)) {
        return problem(409, "CONFLICTING_DIGEST");
      }
      return metadata(200, hex, held);
    }
    Stored fresh = new Stored("evidence", type, request.body().length, Instant.now(), null);
    stored.put(hex, fresh);
    return metadata(201, hex, fresh);
  }

  private Answer lookup(Request request) {
    String id = request.query().get("id");
    if (id == null || id.isEmpty()) {
      return problem(400, "MISSING_PARAMETER");
    }
    Held held = ids.get(id);
    List<String> digests = held == null ? List.of() : held.digests();
    int from = 0;
    String cursor = request.query().get("cursor");
    if (cursor != null) {
      try {
        from = Integer.parseInt(cursor);
      } catch (NumberFormatException e) {
        return problem(400, "INVALID_CURSOR");
      }
    }
    int size = Math.max(1, pageSize);
    ObjectNode page = OfcContract.JSON.createObjectNode();
    ArrayNode items = page.putArray("items");
    int to = Math.min(digests.size(), from + size);
    for (int i = from; i < to; i++) {
      String hex = digests.get(i);
      Stored s = java.util.Objects.requireNonNull(stored.get(hex));
      ObjectNode item = items.addObject();
      item.put("id", id);
      ObjectNode digest = item.putObject("digest");
      digest.put("algorithm", "sha-256");
      digest.put("value", hex);
      item.put("mediaType", s.mediaType());
      item.put("size", s.size());
      item.put("artifactType", s.artifactType());
      item.put("storedAt", s.storedAt().toString());
      item.put("href", baseUrl() + "artifacts/sha256/" + hex);
    }
    Answer a;
    if (to < digests.size()) {
      String next =
          baseUrl()
              + "v1/artifacts?id="
              + java.net.URLEncoder.encode(id, StandardCharsets.UTF_8)
              + "&cursor="
              + to;
      page.put("next", next);
      a = json(200, page);
      a.headers.put("Link", "<" + next + ">; rel=\"next\"");
    } else {
      a = json(200, page);
    }
    return a;
  }

  /** {@code POST /v1/artifacts} for method, schema and configuration (OFC PROJ-16). */
  private Answer typed(Request request, String artifactType, String authorization) {
    String id = request.query().get("id");
    if (id == null || id.isEmpty()) {
      return problem(400, "MISSING_PARAMETER");
    }
    String type = String.valueOf(request.header("Content-Type"));
    String bare = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!java.util.Objects.requireNonNull(TYPED_MEDIA_TYPES.get(artifactType)).contains(bare)) {
      return problem(415, "UNSUPPORTED_MEDIA_TYPE");
    }
    String hex = Digests.sha256(request.body()).value();
    Answer digest = checkDigest(request, hex);
    if (digest != null) {
      return digest;
    }
    return storeUnderId(request.body(), hex, artifactType, type, id, authorization, null);
  }

  /** {@code POST /v1/definitions} (OFC PROJ-6). */
  private Answer definition(Request request, String authorization) {
    String type = String.valueOf(request.header("Content-Type"));
    String bare = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    if (!bare.equals("application/json")) {
      return problem(415, "UNSUPPORTED_MEDIA_TYPE");
    }
    String hex = Digests.sha256(request.body()).value();
    Answer digest = checkDigest(request, hex);
    if (digest != null) {
      return digest;
    }
    JsonNode doc;
    try {
      doc = OfcContract.JSON.readTree(request.body());
    } catch (RuntimeException e) {
      doc = null;
    }
    if (doc == null
        || !doc.path("type").asString("").equals("AssertionDefinition")
        || !doc.path("id").isString()
        || !doc.path("version").isString()) {
      Answer a = problem(422, "INVALID_DEFINITION");
      addViolation(a, "INVALID_DEFINITION");
      return a;
    }
    String id = doc.path("id").asString();
    String version = doc.path("version").asString();
    return storeUnderId(
        request.body(), hex, "definition", "application/json", id, authorization, version);
  }

  private synchronized Answer storeUnderId(
      byte[] body,
      String hex,
      String artifactType,
      String mediaType,
      String id,
      String authorization,
      @Nullable String version) {
    String owner = authorization.substring("Bearer ".length());
    Held held = ids.get(id);
    if (held != null && !held.owner().equals(owner)) {
      return problem(403, "ID_OWNED_BY_ANOTHER_PUBLISHER");
    }
    if (held != null && !held.artifactType().equals(artifactType)) {
      return problem(409, "CONFLICTING_ID_TYPE");
    }
    Stored known = stored.get(hex);
    if (known != null
        && (!known.artifactType().equals(artifactType) || !known.mediaType().equals(mediaType))) {
      return problem(409, "CONFLICTING_DIGEST");
    }
    if (version != null) {
      String taken = versions.get(id + " " + version);
      if (taken != null && !taken.equals(hex)) {
        return problem(409, "VERSION_TAKEN");
      }
    }
    if (held != null && held.digests().contains(hex)) {
      return metadata(200, hex, java.util.Objects.requireNonNull(known));
    }
    hold(owner, artifactType, id, body, mediaType);
    return metadata(201, hex, java.util.Objects.requireNonNull(stored.get(hex)));
  }

  private Answer report(Request request) {
    String type = String.valueOf(request.header("Content-Type"));
    if (!type.equalsIgnoreCase("application/vc+jwt")) {
      return problem(415, "UNSUPPORTED_MEDIA_TYPE");
    }
    String hex = Digests.sha256(request.body()).value();
    Answer digest = checkDigest(request, hex);
    if (digest != null) {
      return digest;
    }
    Stored held = stored.get(hex);
    if (held != null) {
      return held.artifactType().equals("report")
          ? metadata(200, hex, held)
          : problem(409, "CONFLICTING_DIGEST");
    }
    String[] parts = new String(request.body(), StandardCharsets.US_ASCII).split("\\.", -1);
    ObjectNode report = OfcContract.JSON.createObjectNode();
    try {
      JsonNode header = OfcContract.JSON.readTree(Base64.getUrlDecoder().decode(parts[0]));
      JsonNode payload = OfcContract.JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
      report.put("id", payload.path("id").asString());
      report.put("issuer", payload.path("issuer").asString());
      report.put("kid", header.path("kid").asString());
    } catch (RuntimeException e) {
      Answer a = problem(422, "REPORT_REJECTED");
      addViolation(a, "MALFORMED_JWS");
      return a;
    }
    Stored fresh =
        new Stored("report", "application/vc+jwt", request.body().length, Instant.now(), report);
    stored.put(hex, fresh);
    return metadata(201, hex, fresh);
  }

  private static @Nullable Answer checkDigest(Request request, String hex) {
    String header = request.header("Content-Digest");
    if (header == null) {
      return null;
    }
    String prefix = "sha-256=:";
    if (!header.startsWith(prefix) || !header.endsWith(":")) {
      return problem(400, "INVALID_CONTENT_DIGEST");
    }
    byte[] expected;
    try {
      expected = Base64.getDecoder().decode(header.substring(prefix.length(), header.length() - 1));
    } catch (IllegalArgumentException e) {
      return problem(400, "INVALID_CONTENT_DIGEST");
    }
    if (expected.length != 32) {
      return problem(400, "INVALID_CONTENT_DIGEST");
    }
    return java.util.HexFormat.of().formatHex(expected).equals(hex)
        ? null
        : problem(422, "DIGEST_MISMATCH");
  }

  private Answer metadata(int status, String hex, Stored held) {
    ObjectNode node = OfcContract.JSON.createObjectNode();
    ObjectNode digest = node.putObject("digest");
    digest.put("algorithm", "sha-256");
    digest.put("value", hex);
    node.put("size", held.size());
    node.put("mediaType", held.mediaType());
    node.put("artifactType", held.artifactType());
    node.put("storedAt", held.storedAt().toString());
    ArrayNode idList = node.putArray("ids");
    ids.entrySet().stream()
        .filter(e -> e.getValue().digests().contains(hex))
        .map(Map.Entry::getKey)
        .sorted()
        .forEach(idList::add);
    ObjectNode report = held.report();
    if (report != null) {
      idList.add(report.path("id").asString());
      ObjectNode r = report.deepCopy();
      r.put("equivocation", equivocation);
      node.set("report", r);
    }
    node.put("idsTruncated", false);
    node.put("href", baseUrl() + "artifacts/sha256/" + hex);
    Answer a = json(status, node);
    String location = BASE_PATH + "v1/artifacts/sha256/" + hex;
    a.headers.put(
        "Location", relativeLocation ? location : "https://localhost:" + port() + location);
    return a;
  }

  private static Answer json(int status, JsonNode node) {
    Answer a = new Answer(status);
    a.body = OfcContract.JSON.writeValueAsBytes(node);
    return a;
  }

  private static Answer problem(int status, String code) {
    ObjectNode node = OfcContract.JSON.createObjectNode();
    node.put("type", "about:blank");
    node.put("title", code.toLowerCase(Locale.ROOT).replace('_', ' '));
    node.put("status", status);
    node.put("code", code);
    Answer a = json(status, node);
    a.contentType = "application/problem+json";
    if (code.equals("REPORT_REJECTED")) {
      addViolation(a, "UNKNOWN_KEY");
    }
    return a;
  }

  private static void addViolation(Answer a, String code) {
    addViolations(a, List.of(code));
  }

  private static void addViolations(Answer a, List<String> codes) {
    ObjectNode node = (ObjectNode) OfcContract.JSON.readTree(a.body);
    ArrayNode list = node.putArray("violations");
    for (String code : codes) {
      ObjectNode v = list.addObject();
      v.put("code", code);
      v.put("pointer", "");
      v.put("message", "stand-in: " + code);
    }
    a.body = OfcContract.JSON.writeValueAsBytes(node);
  }

  private static Map<String, String> query(@Nullable String raw) {
    Map<String, String> out = new LinkedHashMap<>();
    if (raw == null || raw.isEmpty()) {
      return out;
    }
    for (String pair : raw.split("&", -1)) {
      int eq = pair.indexOf('=');
      String k = eq < 0 ? pair : pair.substring(0, eq);
      String v = eq < 0 ? "" : pair.substring(eq + 1);
      out.put(
          URLDecoder.decode(k, StandardCharsets.UTF_8),
          URLDecoder.decode(v, StandardCharsets.UTF_8));
    }
    return out;
  }
}
