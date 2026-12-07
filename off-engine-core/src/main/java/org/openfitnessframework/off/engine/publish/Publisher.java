package org.openfitnessframework.off.engine.publish;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.openfitnessframework.off.engine.publish.internal.OfcClient;
import tools.jackson.databind.JsonNode;

/**
 * One publication attempt to the OFF Catalogue (PROJ-17 AC-6 to AC-9) and the publisher check
 * (AC-14, AC-16). The token is read from the token file before every attempt and every check.
 *
 * <p>An attempt uploads every evidence file of the report first ({@code POST
 * v1/artifacts?artifactType=evidence}: exact bytes, the sidecar's media type, {@code
 * Content-Digest}); only when each one answered {@code 201} or {@code 200} is the report's exact
 * JWS sent ({@code POST v1/reports}). Each answer is classified: no answer, {@code 5xx}, {@code
 * 429} and {@code 401} are transient, as is an unreadable token file; every other answer is
 * permanent with the OFC's problem {@code code} or {@code OFC_HTTP_<status>}.
 */
public final class Publisher implements AutoCloseable {

  /** The time limit of the publisher check of the {@code ofc} health component. */
  public static final Duration HEALTH_TIMEOUT = Duration.ofMillis(2500);

  /** The part type of an evidence file. */
  public static final String EVIDENCE = "evidence";

  /** The part type of the report. */
  public static final String REPORT = "report";

  /** What the OFC did with one part. */
  public enum Result {
    /** {@code 201}: stored now. */
    STORED("stored"),
    /** {@code 200}: the OFC held it already. */
    UNCHANGED("unchanged"),
    /** The OFC refused it, or it could not be sent. */
    REFUSED("refused");

    private final String text;

    Result(String text) {
      this.text = text;
    }

    /**
     * The result as printed.
     *
     * @return {@code stored}, {@code unchanged} or {@code refused}
     */
    public String text() {
      return text;
    }
  }

  /**
   * One part of a publication with its result.
   *
   * @param type {@value #EVIDENCE} or {@value #REPORT}
   * @param sha256 the SHA-256 hex of the part's bytes
   * @param result the result
   * @param code the refusal code, or {@code null}
   */
  public record Part(String type, String sha256, Result result, @Nullable String code) {}

  /** The kind of an attempt's end. */
  public enum Kind {
    /** Every part answered 201 or 200. */
    PUBLISHED,
    /** A transient failure: repeat the whole publication later. */
    TRANSIENT,
    /** A permanent failure: do not repeat. */
    PERMANENT
  }

  /**
   * The end of one attempt.
   *
   * @param kind published, transient or permanent
   * @param code the failure code, or {@code null} when published
   * @param retryAfter the OFC's {@code Retry-After}, or {@code null}
   * @param parts the parts that got an answer, in order (a refused part last)
   * @param url the absolute URL of the report's {@code Location}, or {@code null}
   * @param equivocation whether the OFC flags the report as an equivocation
   */
  public record Attempt(
      Kind kind,
      @Nullable String code,
      @Nullable Duration retryAfter,
      List<Part> parts,
      @Nullable String url,
      boolean equivocation) {
    /** Copies the parts. */
    public Attempt {
      Objects.requireNonNull(kind, "kind");
      parts = List.copyOf(parts);
    }
  }

  /** The outcome of the publisher check. */
  public enum Check {
    /** {@code 200} with {@code publisher: true}. */
    PUBLISHER(false, null),
    /** {@code 200} with {@code publisher: false}, or another permanent answer. */
    NOT_PUBLISHER(false, "not_publisher"),
    /** {@code 401}. */
    TOKEN_REJECTED(true, "token_rejected"),
    /** The token file could not be read. */
    TOKEN_UNREADABLE(true, "token_rejected"),
    /** No answer, {@code 5xx} or {@code 429}. */
    UNREACHABLE(true, "unreachable"),
    /** No answer in time. */
    TIMEOUT(true, "timeout");

    private final boolean transientFailure;
    private final @Nullable String healthError;

    Check(boolean transientFailure, @Nullable String healthError) {
      this.transientFailure = transientFailure;
      this.healthError = healthError;
    }

    /**
     * Whether the check should be repeated.
     *
     * @return {@code true} for a transient failure
     */
    public boolean isTransient() {
      return transientFailure;
    }

    /**
     * The fixed error text of the {@code ofc} health component.
     *
     * @return {@code null} for {@link #PUBLISHER}, else {@code unreachable}, {@code timeout},
     *     {@code token_rejected} or {@code not_publisher}
     */
    public @Nullable String healthError() {
      return healthError;
    }
  }

  /**
   * The publisher check with the code and wait of a transient failure.
   *
   * @param check the outcome
   * @param code the code (e.g. {@code OFC_HTTP_503}), or {@code null} for {@link Check#PUBLISHER}
   * @param retryAfter the OFC's {@code Retry-After}, or {@code null}
   */
  public record PublisherCheck(Check check, @Nullable String code, @Nullable Duration retryAfter) {}

  /** What happened to one artifact of the OFE's artifact set (PROJ-18 AC-11). */
  public enum ArtifactResult {
    /** The OFC holds the id with the artifact's digest. */
    HELD("held"),
    /** Sent now and accepted ({@code 201} or {@code 200}). */
    STORED("stored"),
    /** The id holds only other digests. */
    COLLISION("collision"),
    /** Not sent (or refused, then with a code). */
    NOT_SENT("not sent");

    private final String text;

    ArtifactResult(String text) {
      this.text = text;
    }

    /**
     * The result as printed.
     *
     * @return {@code held}, {@code stored}, {@code collision} or {@code not sent}
     */
    public String text() {
      return text;
    }
  }

  /**
   * One artifact of the set with its result.
   *
   * @param artifact the artifact
   * @param result the result
   * @param code the OFC's code when this artifact was refused, or {@code null}
   */
  public record ArtifactPart(OfeArtifact artifact, ArtifactResult result, @Nullable String code) {}

  /**
   * The end of one attempt to publish the artifact set.
   *
   * @param kind published, transient or permanent (a collision is permanent)
   * @param code the failure code ({@code ARTIFACT_ID_COLLISION} for a collision), or {@code null}
   * @param retryAfter the OFC's {@code Retry-After}, or {@code null}
   * @param artifacts every artifact of the set with its result, in order
   * @param collisions the colliding ids, in order
   * @param violations the codes of the {@code violations} of the OFC's permanent refusal (e.g. a
   *     {@code 422} for a definition), only the codes; empty otherwise
   */
  public record SetAttempt(
      Kind kind,
      @Nullable String code,
      @Nullable Duration retryAfter,
      List<ArtifactPart> artifacts,
      List<String> collisions,
      List<String> violations) {
    /** Copies the lists. */
    public SetAttempt {
      Objects.requireNonNull(kind, "kind");
      artifacts = List.copyOf(artifacts);
      collisions = List.copyOf(collisions);
      violations = List.copyOf(violations);
    }
  }

  private final PublishSettings settings;
  private final OfcClient client;

  /**
   * Creates the publisher with its HTTPS client.
   *
   * @param settings the settings
   * @param clock the clock
   */
  public Publisher(PublishSettings settings, Clock clock) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.client = new OfcClient(settings.baseUrl(), settings.caCertificates(), clock);
  }

  /**
   * The settings.
   *
   * @return the settings
   */
  public PublishSettings settings() {
    return settings;
  }

  /**
   * Checks the current token with {@code GET v1/publisher}.
   *
   * @param timeout the time limit of the request
   * @return the outcome
   * @throws InterruptedException if interrupted
   */
  public PublisherCheck checkPublisher(Duration timeout) throws InterruptedException {
    Optional<String> token = settings.readToken();
    if (token.isEmpty()) {
      return new PublisherCheck(Check.TOKEN_UNREADABLE, OfeCode.OFC_TOKEN_UNREADABLE.name(), null);
    }
    OfcClient.Answer answer = client.publisher(token.get(), timeout);
    if (answer.failure() == OfcClient.Failure.TIMEOUT) {
      return new PublisherCheck(Check.TIMEOUT, OfeCode.OFC_UNREACHABLE.name(), null);
    }
    if (answer.failure() != null) {
      return new PublisherCheck(Check.UNREACHABLE, OfeCode.OFC_UNREACHABLE.name(), null);
    }
    int status = answer.status();
    if (status == 200) {
      JsonNode body = answer.body();
      JsonNode publisher = body == null ? null : body.get("publisher");
      return publisher != null && publisher.isBoolean() && publisher.asBoolean()
          ? new PublisherCheck(Check.PUBLISHER, null, null)
          : new PublisherCheck(Check.NOT_PUBLISHER, OfeCode.OFC_NOT_PUBLISHER.name(), null);
    }
    String code = code(answer);
    if (status == 401) {
      return new PublisherCheck(Check.TOKEN_REJECTED, code, answer.retryAfter());
    }
    if (isTransient(answer)) {
      return new PublisherCheck(Check.UNREACHABLE, code, answer.retryAfter());
    }
    return new PublisherCheck(Check.NOT_PUBLISHER, code, null);
  }

  /**
   * Makes one attempt to publish the report and its evidence.
   *
   * @param parts the report and its evidence files
   * @return how the attempt ended
   * @throws InterruptedException if interrupted (e.g. at shutdown)
   */
  public Attempt attempt(ReportParts parts) throws InterruptedException {
    Optional<String> read = settings.readToken();
    if (read.isEmpty()) {
      return failure(Kind.TRANSIENT, OfeCode.OFC_TOKEN_UNREADABLE.name(), null, List.of());
    }
    String token = read.get();
    List<Part> done = new ArrayList<>();
    for (ReportParts.Evidence evidence : parts.evidence()) {
      Attempt refused = upload(token, evidence, done);
      if (refused != null) {
        return refused;
      }
    }
    byte[] jws = parts.jws();
    OfcClient.Answer answer = client.postReport(token, jws, raw(parts.digest()));
    if (!answer.ok()) {
      return refused(answer, REPORT, parts.digest(), done);
    }
    done.add(new Part(REPORT, parts.digest(), result(answer), null));
    String location = answer.location();
    String url = location == null ? null : client.resolve(location);
    if (url == null) {
      // the OFC always sends Location; its documented value is the digest's metadata URL
      url = settings.baseUrl() + "v1/artifacts/sha256/" + parts.digest();
    }
    JsonNode body = answer.body();
    JsonNode equivocation = body == null ? null : body.path("report").get("equivocation");
    return new Attempt(
        Kind.PUBLISHED,
        null,
        null,
        done,
        url,
        equivocation != null && equivocation.isBoolean() && equivocation.asBoolean());
  }

  /**
   * Makes one attempt to publish the OFE's artifact set (PROJ-18 AC-3 to AC-6): looks every id up
   * first, sends nothing on a collision, and otherwise sends only the artifacts the OFC does not
   * hold, in order.
   *
   * @param set the artifact set
   * @return how the attempt ended
   * @throws InterruptedException if interrupted (e.g. at shutdown)
   */
  public SetAttempt attemptArtifacts(ArtifactSet set) throws InterruptedException {
    List<OfeArtifact> artifacts = set.artifacts();
    List<ArtifactResult> results = new ArrayList<>();
    List<String> collisions = new ArrayList<>();
    for (OfeArtifact artifact : artifacts) {
      OfcClient.Lookup lookup = client.lookup(artifact.id());
      OfcClient.Answer failed = lookup.failure();
      if (failed != null) {
        return setFailure(
            isTransient(failed) ? Kind.TRANSIENT : Kind.PERMANENT,
            code(failed),
            failed.retryAfter(),
            artifacts,
            List.of(),
            -1,
            null,
            List.of());
      }
      if (lookup.digests().contains(artifact.sha256())) {
        results.add(ArtifactResult.HELD);
      } else if (lookup.digests().isEmpty()) {
        results.add(ArtifactResult.NOT_SENT);
      } else {
        results.add(ArtifactResult.COLLISION);
        collisions.add(artifact.id());
      }
    }
    if (!collisions.isEmpty()) {
      List<ArtifactPart> parts = new ArrayList<>();
      for (int i = 0; i < artifacts.size(); i++) {
        parts.add(new ArtifactPart(artifacts.get(i), results.get(i), null));
      }
      return new SetAttempt(
          Kind.PERMANENT, OfeCode.ARTIFACT_ID_COLLISION.name(), null, parts, collisions, List.of());
    }
    String token = null;
    for (int i = 0; i < artifacts.size(); i++) {
      if (results.get(i) != ArtifactResult.NOT_SENT) {
        continue;
      }
      if (token == null) {
        Optional<String> read = settings.readToken();
        if (read.isEmpty()) {
          return setFailure(
              Kind.TRANSIENT,
              OfeCode.OFC_TOKEN_UNREADABLE.name(),
              null,
              artifacts,
              results,
              -1,
              null,
              List.of());
        }
        token = read.get();
      }
      OfeArtifact artifact = artifacts.get(i);
      byte[] bytes = artifact.bytes();
      byte[] sha = raw(artifact.sha256());
      OfcClient.Answer answer =
          artifact.kind() == OfeArtifact.Kind.DEFINITION
              ? client.postDefinition(token, bytes, sha)
              : client.uploadArtifact(
                  token,
                  artifact.kind().artifactType(),
                  artifact.id(),
                  bytes,
                  sha,
                  artifact.kind().mediaType());
      if (!answer.ok()) {
        Kind kind = isTransient(answer) ? Kind.TRANSIENT : Kind.PERMANENT;
        String code = code(answer);
        return setFailure(
            kind,
            code,
            answer.retryAfter(),
            artifacts,
            results,
            i,
            kind == Kind.PERMANENT ? code : null,
            kind == Kind.PERMANENT ? answer.violationCodes() : List.of());
      }
      results.set(i, ArtifactResult.STORED);
    }
    List<ArtifactPart> parts = new ArrayList<>();
    for (int i = 0; i < artifacts.size(); i++) {
      parts.add(new ArtifactPart(artifacts.get(i), results.get(i), null));
    }
    return new SetAttempt(Kind.PUBLISHED, null, null, parts, List.of(), List.of());
  }

  /**
   * A failed set attempt: the artifacts held or stored so far keep their result, the others are
   * {@code not sent}; the artifact at {@code refusedAt} carries {@code refusedCode}; {@code
   * violations} are the codes of the refusal's violations.
   */
  private static SetAttempt setFailure(
      Kind kind,
      String code,
      @Nullable Duration retryAfter,
      List<OfeArtifact> artifacts,
      List<ArtifactResult> results,
      int refusedAt,
      @Nullable String refusedCode,
      List<String> violations) {
    List<ArtifactPart> parts = new ArrayList<>();
    for (int i = 0; i < artifacts.size(); i++) {
      ArtifactResult result =
          i < results.size() && results.get(i) != ArtifactResult.COLLISION
              ? results.get(i)
              : ArtifactResult.NOT_SENT;
      parts.add(new ArtifactPart(artifacts.get(i), result, i == refusedAt ? refusedCode : null));
    }
    return new SetAttempt(kind, code, retryAfter, parts, List.of(), violations);
  }

  /** Uploads one evidence file; returns the attempt's end if it was not accepted. */
  private @Nullable Attempt upload(String token, ReportParts.Evidence evidence, List<Part> done)
      throws InterruptedException {
    String hex = evidence.sha256();
    var file = evidence.file();
    byte[] bytes;
    try {
      if (file == null) {
        throw new IOException("no evidence directory");
      }
      bytes = ReportParts.read(file);
    } catch (IOException e) {
      return failure(Kind.PERMANENT, OfeCode.PUBLICATION_INPUT_MISSING.name(), null, done);
    }
    String actual = Digests.sha256(bytes).value();
    if (!actual.equals(hex)) {
      OfeEvent.EVIDENCE_CORRUPT.line().with("sha256", hex).log();
      return failure(Kind.PERMANENT, OfeCode.EVIDENCE_CORRUPT.name(), null, done);
    }
    String mediaType = ReportParts.mediaType(evidence);
    if (mediaType == null) {
      return failure(Kind.PERMANENT, OfeCode.PUBLICATION_INPUT_MISSING.name(), null, done);
    }
    OfcClient.Answer answer = client.uploadEvidence(token, bytes, raw(hex), mediaType);
    if (!answer.ok()) {
      return refused(answer, EVIDENCE, hex, done);
    }
    done.add(new Part(EVIDENCE, hex, result(answer), null));
    return null;
  }

  private static Attempt refused(
      OfcClient.Answer answer, String type, String sha256, List<Part> done) {
    String code = code(answer);
    List<Part> parts = new ArrayList<>(done);
    Kind kind = isTransient(answer) ? Kind.TRANSIENT : Kind.PERMANENT;
    if (kind == Kind.PERMANENT) {
      parts.add(new Part(type, sha256, Result.REFUSED, code));
    }
    return failure(kind, code, answer.retryAfter(), parts);
  }

  private static Attempt failure(
      Kind kind, String code, @Nullable Duration retryAfter, List<Part> parts) {
    return new Attempt(kind, code, retryAfter, parts, null, false);
  }

  /** AC-8: no answer, 5xx, 429 and 401 are transient. */
  static boolean isTransient(OfcClient.Answer answer) {
    int status = answer.status();
    return answer.failure() != null || status >= 500 || status == 429 || status == 401;
  }

  /** The OFC's problem code, {@code OFC_HTTP_<status>}, or {@code OFC_UNREACHABLE}. */
  static String code(OfcClient.Answer answer) {
    if (answer.failure() != null) {
      return OfeCode.OFC_UNREACHABLE.name();
    }
    String code = answer.problemCode();
    return code != null ? code : "OFC_HTTP_" + answer.status();
  }

  private static Result result(OfcClient.Answer answer) {
    return answer.status() == 201 ? Result.STORED : Result.UNCHANGED;
  }

  private static byte[] raw(String hex) {
    return HexFormat.of().parseHex(hex);
  }

  @Override
  public void close() {
    client.close();
  }
}
