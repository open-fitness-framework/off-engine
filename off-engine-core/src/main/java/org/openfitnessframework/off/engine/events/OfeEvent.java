package org.openfitnessframework.off.engine.events;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * The event catalogue (PROJ-15 AC-3): every log line the OFE writes is one of these events, with
 * its stable name, level and fields. The catalogue in {@code docs/operations.md} is generated from
 * and tested against this list.
 *
 * <p>Fields are top-level members of the JSON line next to {@code ts}, {@code level} and {@code
 * event}. A field name ending in {@code ?} in {@link #fields()} is optional. Besides its own
 * fields, a line carries the context fields of {@link LogContext} ({@code requestId}, {@code
 * jobId}) when it is written inside a request or job.
 *
 * <p>Values are text, whole numbers, booleans or lists of text. No value may hold record contents,
 * tokens, claims, key material or a URL with its query string.
 */
@SuppressWarnings("ImmutableEnumChecker") // immutable lists and a thread-safe logger
public enum OfeEvent {
  // ------------------------------------------------------------------------------ service
  /** A service ({@code serve} or {@code runner}) is ready. */
  SERVICE_STARTED(
      "service.started",
      Level.INFO,
      "service",
      "version",
      "host?",
      "port?",
      "gateway?",
      "checksRunner?",
      "metricsPort?"),
  /** A service begins to stop ({@code SIGTERM}). */
  SERVICE_STOPPING(
      "service.stopping", Level.INFO, "service", "queuedCancelled?", "running?", "graceSeconds?"),
  /** A service has stopped. */
  SERVICE_STOPPED("service.stopped", Level.INFO, "service"),
  /** The configuration was loaded and validated; only the names of the settings, never values. */
  CONFIG_LOADED("config.loaded", Level.INFO, "service", "file", "settings"),
  /** No gateway: the job API binds to loopback and every request runs as the local subject. */
  SERVICE_LOOPBACK_ONLY("service.loopback_only", Level.INFO, "subject", "host"),
  /** The issuer is not below {@code publicBaseUrl}: the operator must host the JWKS there. */
  JWKS_EXTERNAL("jwks.external", Level.INFO, "issuer", "jwksPath"),
  /** {@code evidenceBaseUrl} is not below {@code publicBaseUrl}. */
  EVIDENCE_EXTERNAL("evidence.external", Level.INFO),
  /** {@code checks.runner=local}: check code runs in the service process. */
  CHECKS_LOCAL("checks.local", Level.WARN),
  /**
   * Plug-in JARs are loaded into the process that holds the signing key ({@code assess}, {@code
   * serve} with {@code checks.runner=local}): each JAR with its SHA-256 (PROJ-19 AC-18).
   */
  CHECKS_PLUGINS_IN_PROCESS("checks.plugins_in_process", Level.WARN, "jars"),
  /**
   * {@code serve} or the runner starts with plug-in JARs but without {@code pluginAllowlist}: every
   * JAR in the plug-in directory is accepted (PROJ-21 AC-4).
   */
  CHECKS_ALLOWLIST_MISSING("checks.allowlist_missing", Level.WARN, "jars"),
  /** Entries of {@code pluginAllowlist} match no JAR of the plug-in directory (PROJ-21 AC-8). */
  CHECKS_ALLOWLIST_UNUSED("checks.allowlist_unused", Level.WARN, "entries"),
  /** {@code checks.runner=remote}: checks run in the check runner. */
  CHECKS_REMOTE("checks.remote", Level.INFO, "socket", "runnerWaitSeconds"),
  /** The check registry is loaded. */
  CHECKS_LOADED(
      "checks.loaded",
      Level.INFO,
      "checks",
      "registryDigest",
      "checkConfigurationDigest",
      "parallelism",
      "timeoutSeconds",
      "artifactDirectories",
      "allowlistEntries?"),
  /** The check configuration and artifact directories of {@code serve} are set up. */
  ASSESS_CONFIGURED("assess.configured", Level.INFO, "checkConfiguration?", "artifactDirectories"),
  /** The signing key is loaded and its test signature verified. */
  KEYS_LOADED("keys.loaded", Level.INFO, "kid", "thumbprint", "previousKeys"),
  /** The file system has no POSIX permissions; a key file's permissions are not checked. */
  KEYS_PERMISSIONS_UNCHECKED("keys.permissions_unchecked", Level.WARN, "what", "file"),
  /** No health token file is configured: {@code /health} answers 401. */
  HEALTH_NO_TOKEN("health.no_token", Level.INFO),
  /** The health token file is empty: {@code /health} answers 401. */
  HEALTH_EMPTY_TOKEN("health.empty_token", Level.WARN),
  /** The health token was loaded. */
  HEALTH_TOKEN_LOADED("health.token_loaded", Level.INFO),

  // ------------------------------------------------------------------------------ http
  /** One HTTP request of the job API or another endpoint. */
  HTTP_REQUEST("http.request", Level.DEBUG, "method", "route", "status", "durationMs"),
  /** A request failed with an internal error. */
  REQUEST_ERROR("request.error", Level.ERROR, "method", "route", "exception"),
  /** A job request was refused (401, or 403 without the submit role). */
  AUTH_REJECTED("auth.rejected", Level.INFO, "reason", "forwardedFor?"),
  /** The gateway's JWKS was fetched. */
  GATEWAY_JWKS_FETCHED("gateway_jwks.fetched", Level.INFO, "keys", "url"),
  /** The gateway's JWKS could not be fetched. */
  GATEWAY_JWKS_FETCH_FAILED(
      "gateway_jwks.fetch_failed", Level.WARN, "url", "exception", "keysAvailable"),

  // ------------------------------------------------------------------------------ health
  /** A health component threw instead of answering. */
  HEALTH_CHECK_FAILED("health.check_failed", Level.WARN, "component", "exception"),
  /** A health component is up again. */
  HEALTH_UP("health.up", Level.INFO, "component"),
  /** A health component went down. */
  HEALTH_DOWN("health.down", Level.WARN, "component", "error", "critical"),

  // ------------------------------------------------------------------------------ jobs
  /** A job was accepted and queued. */
  JOB_ACCEPTED("job.accepted", Level.INFO, "jobId", "client", "statements"),
  /** A worker started a job. */
  JOB_STARTED("job.started", Level.INFO, "jobId", "client", "queuedMs"),
  /** A job ended: succeeded, failed or cancelled. */
  JOB_FINISHED(
      "job.finished",
      Level.INFO,
      "jobId",
      "client",
      "status",
      "durationMs",
      "statements",
      "reportId?",
      "code?"),
  /** A job failed with an internal error. */
  JOB_ERROR("job.error", Level.ERROR, "jobId", "client", "exception"),
  /** A cancelled job's worker did not stop in time. */
  JOB_CANCEL_SLOW("job.cancel_slow", Level.WARN, "jobId", "client", "waitSeconds"),
  /** Job directories of an earlier run were deleted at startup. */
  JOBDIR_LEFTOVERS_DELETED("jobdir.leftovers_deleted", Level.INFO, "directories"),
  /** A job directory could not be deleted completely. */
  JOBDIR_CLEANUP_FAILED("jobdir.cleanup_failed", Level.WARN, "exception"),
  /** A report signed after its job was cancelled could not be deleted. */
  REPORT_DISCARD_FAILED("report.discard_failed", Level.WARN, "exception"),

  // ------------------------------------------------------------------------------ assessment
  /** An assessment started. */
  ASSESS_STARTED("assess.started", Level.INFO, "statements", "profile?"),
  /** An assessment was rejected; nothing was signed. */
  ASSESS_REJECTED("assess.rejected", Level.INFO, "codes"),
  /** A download started. */
  DOWNLOAD_STARTED("download.started", Level.INFO, "file", "url"),
  /** A download is tried again. */
  DOWNLOAD_RETRY("download.retry", Level.INFO, "url", "attempt", "attempts", "code"),
  /** A download finished and was checked. */
  DOWNLOAD_FINISHED("download.finished", Level.INFO, "file", "bytes", "durationMs"),
  /** A download failed. */
  DOWNLOAD_FAILED("download.failed", Level.WARN, "file", "code", "bytes", "durationMs"),
  /** The download threads did not stop in time. */
  DOWNLOAD_POOL_NOT_STOPPED("download.pool_not_stopped", Level.WARN),
  /** A statement has no registered check. */
  CHECK_MISSING("check.missing", Level.INFO, "statement", "definition"),
  /** A check did not finish by its deadline. */
  CHECK_TIMEOUT("check.timeout", Level.WARN, "statement", "check", "definition", "timeoutSeconds"),
  /** A check threw, crashed or returned nothing. */
  CHECK_FAILED("check.failed", Level.WARN, "statement", "check", "definition", "cause"),
  /** A check's output is invalid. */
  CHECK_OUTPUT_INVALID(
      "check.output_invalid", Level.WARN, "statement", "check", "definition", "violations"),
  /** A statement's check was judged: its record is the check's result or a replacement. */
  CHECK_FINISHED(
      "check.finished", Level.INFO, "statement", "check", "result", "replaced", "durationMs?"),
  /** A record's evidence exceeds a limit. */
  EVIDENCE_LIMIT_EXCEEDED("evidence.limit_exceeded", Level.WARN, "record", "violations"),
  /** A plug-in's record failed the definition checks. */
  REPORT_PLUGIN_REJECTED("report.plugin_rejected", Level.WARN, "record", "check", "violations"),
  /**
   * A plug-in's {@code DefinitionPlugin} threw; its record is replaced ({@code
   * DEFINITION_PLUGIN_FAILED}). Only the exception's class names, never its message.
   */
  REPORT_PLUGIN_FAILED("report.plugin_failed", Level.WARN, "record", "check", "exception"),
  /** Evidence files were stored. */
  EVIDENCE_STORED("evidence.stored", Level.INFO, "files", "reused"),
  /** An evidence file could not be stored. */
  EVIDENCE_STORE_FAILED("evidence.store_failed", Level.ERROR, "code", "sha256"),
  /** A stored evidence file does not match its digest. */
  EVIDENCE_CORRUPT("evidence.corrupt", Level.ERROR, "sha256"),
  /** The signed report is larger than allowed. */
  REPORT_TOO_LARGE("report.too_large", Level.ERROR, "reportId", "bytes", "limit"),
  /** The report or one of its parts is invalid. */
  REPORT_INVALID("report.invalid", Level.ERROR, "part", "codes"),
  /** The signed report failed its own verification. */
  REPORT_SELF_VERIFICATION_FAILED("report.self_verification_failed", Level.ERROR, "reportId"),
  /** A report was signed. */
  REPORT_ISSUED("report.issued", Level.INFO, "reportId", "records", "evidenceFiles"),

  // ------------------------------------------------------------------------------ external checks
  /** Memory and process limits of external checks are not available on this system. */
  EXTERNAL_CHECK_LIMITS_UNAVAILABLE("external_check.limits_unavailable", Level.WARN),
  /** An external check wrote more output than allowed. */
  EXTERNAL_CHECK_OUTPUT_TOO_LARGE("external_check.output_too_large", Level.WARN, "check"),
  /**
   * A read-only artifact copy of a protocol v2 check could not be created; the process did not
   * start and the record is {@code CHECK_FAILED} (PROJ-24 AC-9).
   */
  EXTERNAL_CHECK_ARTIFACT_COPY_FAILED(
      "external_check.artifact_copy_failed", Level.WARN, "check", "exception"),
  /** An external check's private directory could not be deleted. */
  EXTERNAL_CHECK_CLEANUP_FAILED("external_check.cleanup_failed", Level.WARN, "exception"),
  /** An external check wrote to stderr: up to 64 KiB of it, escaped (PROJ-11). */
  EXTERNAL_CHECK_STDERR(
      "external_check.stderr", Level.INFO, "check", "bytes", "loggedBytes", "stderr"),

  // ------------------------------------------------------------------------------ runner, OFE side
  /** The runner's hello matches: jobs can be sent. */
  RUNNER_CONNECTED(
      "runner.connected", Level.INFO, "registryDigest", "parallelism", "timeoutSeconds"),
  /** The ready runner was lost. */
  RUNNER_LOST("runner.lost", Level.WARN, "reason"),
  /** The other side's hello differs ({@code RUNNER_MISMATCH}). */
  RUNNER_MISMATCH(
      "runner.mismatch",
      Level.WARN,
      "peer",
      "protocol",
      "protocolMatches",
      "registryMatches",
      "checkConfigurationMatches"),
  /** No hello from the runner yet. */
  RUNNER_NOT_CONNECTED("runner.not_connected", Level.INFO),
  /** No ready runner within the wait ({@code RUNNER_UNAVAILABLE}). */
  RUNNER_UNAVAILABLE("runner.unavailable", Level.WARN),
  /** A job could not be sent; it waits for the runner. */
  RUNNER_NOT_SENT("runner.not_sent", Level.WARN, "exception"),
  /** A job was sent to the runner. */
  RUNNER_JOB_SENT("runner.job_sent", Level.INFO, "statements"),
  /** The runner's result arrived. */
  RUNNER_JOB_RESULT("runner.job_result", Level.INFO, "runTimesIgnored"),
  /** Records were sent to the runner for its {@code DefinitionPlugin}s ({@code validate}, v3). */
  RUNNER_VALIDATE_SENT("runner.validate_sent", Level.INFO, "records"),
  /** The runner's {@code validated} answer arrived and was accepted. */
  RUNNER_VALIDATED("runner.validated", Level.INFO, "records", "rejected"),
  /** The runner failed a job ({@code RUNNER_FAILED}). */
  RUNNER_FAILED("runner.failed", Level.WARN, "reason"),
  /** A message broke the runner protocol. */
  RUNNER_PROTOCOL_ERROR("runner.protocol_error", Level.WARN, "peer", "reason"),
  /** A result for another job than the one in progress. */
  RUNNER_RESULT_IGNORED("runner.result_ignored", Level.WARN, "resultJobId"),

  // ------------------------------------------------------------------------------ runner side
  /** The runner listens on its socket. */
  RUNNER_LISTENING("runner.listening", Level.INFO, "clientUser"),
  /** The runner refused a connection. */
  RUNNER_CLIENT_REFUSED("runner.client_refused", Level.WARN, "reason"),
  /** The OFE connected to the runner. */
  RUNNER_CLIENT_CONNECTED("runner.client_connected", Level.INFO),
  /** The OFE disconnected from the runner. */
  RUNNER_CLIENT_DISCONNECTED("runner.client_disconnected", Level.INFO, "exception?"),
  /** The runner started a job. */
  RUNNER_JOB_STARTED("runner.job_started", Level.INFO, "statements"),
  /** The runner finished a job and sent its result. */
  RUNNER_JOB_FINISHED("runner.job_finished", Level.INFO, "durationMs"),
  /** The runner judged the records of a {@code validate} and sent {@code validated}. */
  RUNNER_VALIDATE_FINISHED(
      "runner.validate_finished", Level.INFO, "records", "rejected", "durationMs"),
  /** The runner dropped a job (the OFE went away or cancelled it). */
  RUNNER_JOB_DROPPED("runner.job_dropped", Level.INFO, "reason"),
  /** The runner failed to run a job. */
  RUNNER_JOB_ERROR("runner.job_error", Level.ERROR, "exception"),
  /** The runner could not send a result. */
  RUNNER_RESULT_NOT_SENT("runner.result_not_sent", Level.WARN, "exception"),
  /** A check's output in the runner was invalid. */
  RUNNER_OUTPUT_INVALID("runner.output_invalid", Level.WARN, "record", "violations"),
  /** An output directory could not be shared with the OFE. */
  RUNNER_SHARE_FAILED("runner.share_failed", Level.WARN, "exception"),
  /** A check worker of a job is ready: connected and its source loaded (PROJ-20 AC-16). */
  RUNNER_WORKER_STARTED("runner.worker_started", Level.INFO, "source", "durationMs"),
  /** What a check worker wrote to standard error, at most 64 KiB, escaped (PROJ-20 AC-14). */
  RUNNER_WORKER_STDERR(
      "runner.worker_stderr", Level.INFO, "source", "bytes", "loggedBytes", "stderr"),
  /**
   * A check worker died or could not load its source after it started; its open statements are
   * answered as failed (PROJ-20 AC-10, AC-11).
   */
  RUNNER_WORKER_FAILED("runner.worker_failed", Level.WARN, "source", "reason"),
  /** A check worker could not be started or was not ready in time: the job fails (AC-12). */
  RUNNER_WORKER_NOT_READY("runner.worker_not_ready", Level.WARN, "source", "reason"),
  /** The plug-in JARs were checked against their manifests in verification workers (AC-3). */
  RUNNER_PLUGINS_VERIFIED("runner.plugins_verified", Level.INFO, "jars", "durationMs"),
  /**
   * The host does not stop processes from attaching to processes other than their descendants (Yama
   * {@code ptrace_scope} 1 or higher): memory isolation between workers is not guaranteed (PROJ-20
   * AC-21).
   */
  RUNNER_ISOLATION_DEGRADED("runner.isolation_degraded", Level.WARN, "setting", "value"),

  // ------------------------------------------------------------------------------ publish
  /** Publishing to the OFC is configured ({@code serve}); records found at startup are resumed. */
  PUBLISH_CONFIGURED(
      "publish.configured", Level.INFO, "ofc", "retryForSeconds", "parallelism", "resumed"),
  /** A report and its evidence were published to the OFC. */
  PUBLISH_FINISHED(
      "publish.finished",
      Level.INFO,
      "reportDigest",
      "jobId?",
      "evidenceStored",
      "evidenceUnchanged",
      "url",
      "durationMs"),
  /** A publication failed transiently and is tried again after a wait. */
  PUBLISH_RETRYING(
      "publish.retrying", Level.INFO, "reportDigest", "jobId?", "attempt", "code", "waitMs"),
  /** A publication ended without success: refused by the OFC or retried until its deadline. */
  PUBLISH_FAILED("publish.failed", Level.WARN, "reportDigest", "jobId?", "code"),
  /** The OFC holds another report of the same issuer and id with another payload. */
  PUBLISH_EQUIVOCATION("publish.equivocation", Level.WARN, "reportDigest", "reportId"),
  /** Evidence links would not point at the OFC's copies; publishing goes on. */
  PUBLISH_EVIDENCE_URL_MISMATCH(
      "publish.evidence_url_mismatch", Level.WARN, "evidenceUrl", "ofcArtifacts"),
  /** A publication record could not be written or deleted in the data directory. */
  PUBLISH_RECORD_FAILED("publish.record_failed", Level.WARN, "reportDigest", "exception"),
  /** PROJ-18: the OFE's own artifact set is in the OFC (every artifact held or stored). */
  ARTIFACTS_PUBLISHED("artifacts.published", Level.INFO, "held", "stored", "durationMs"),
  /** PROJ-18: publishing the artifact set failed transiently and is repeated after a wait. */
  ARTIFACTS_RETRYING("artifacts.retrying", Level.INFO, "attempt", "code", "waitMs"),
  /** PROJ-18: ids of the artifact set hold only other digests in the OFC; nothing was sent. */
  ARTIFACTS_COLLISION("artifacts.collision", Level.WARN, "ids", "message"),
  /**
   * PROJ-18: publishing the artifact set ended without success; with the codes of the OFC's
   * violations when its refusal lists them.
   */
  ARTIFACTS_FAILED("artifacts.failed", Level.WARN, "code", "violations?"),

  // ------------------------------------------------------------------------------ libraries
  /**
   * A line of a library (Jetty, Javalin, …); its message is never written, it may quote requests.
   */
  LIBRARY_LOG("library.log", Level.DEBUG, "logger", "exception?");

  /** The marker of every line written through the catalogue. */
  public static final Marker MARKER = MarkerFactory.getMarker("OFE_EVENT");

  /** The prefix of the logger name of every event: {@code ofe.<event name>}. */
  public static final String LOGGER_PREFIX = "ofe.";

  private static final List<EventListener> LISTENERS = new CopyOnWriteArrayList<>();

  private final String eventName;
  private final Level level;
  private final List<String> fields;
  private final List<String> required;
  private final Logger logger;

  OfeEvent(String eventName, Level level, String... fields) {
    this.eventName = eventName;
    this.level = level;
    List<String> names = new ArrayList<>();
    List<String> needed = new ArrayList<>();
    for (String field : fields) {
      boolean optional = field.endsWith("?");
      String name = optional ? field.substring(0, field.length() - 1) : field;
      names.add(name);
      if (!optional) {
        needed.add(name);
      }
    }
    this.fields = List.copyOf(names);
    this.required = List.copyOf(needed);
    this.logger = LoggerFactory.getLogger(LOGGER_PREFIX + eventName);
  }

  /**
   * The stable event name, the {@code event} member of the line.
   *
   * @return e.g. {@code job.finished}
   */
  public String eventName() {
    return eventName;
  }

  /**
   * The level the event is written at.
   *
   * @return the level
   */
  public Level level() {
    return level;
  }

  /**
   * The names of the event's fields, in catalogue order.
   *
   * @return the names
   */
  public List<String> fields() {
    return fields;
  }

  /**
   * The names of the fields every line of this event has.
   *
   * @return the names
   */
  public List<String> requiredFields() {
    return required;
  }

  /**
   * Starts a line of this event.
   *
   * @return the builder; {@link Line#log()} writes it
   */
  public Line line() {
    return new Line(this);
  }

  /**
   * Writes the event without fields.
   *
   * @throws AssertionError with assertions on (tests), if the event has required fields
   */
  public void log() {
    line().log();
  }

  /**
   * Finds an event by name.
   *
   * @param name the event name
   * @return the event, or {@code null}
   */
  public static @Nullable OfeEvent byName(String name) {
    for (OfeEvent event : values()) {
      if (event.eventName.equals(name)) {
        return event;
      }
    }
    return null;
  }

  /**
   * Adds a listener that sees every event, whatever the log level.
   *
   * @param listener the listener
   */
  public static void addListener(EventListener listener) {
    LISTENERS.add(Objects.requireNonNull(listener, "listener"));
  }

  /**
   * Removes a listener.
   *
   * @param listener the listener
   */
  public static void removeListener(EventListener listener) {
    LISTENERS.remove(listener);
  }

  /** One line of an event, with its fields. */
  public static final class Line {

    private final OfeEvent event;
    private final Map<String, Object> values = new LinkedHashMap<>();

    private Line(OfeEvent event) {
      this.event = event;
    }

    /**
     * Sets a text field; {@code null} leaves an optional field out.
     *
     * @param name the field name from the catalogue
     * @param value the value
     * @return this line
     */
    public Line with(String name, @Nullable String value) {
      return put(name, value);
    }

    /**
     * Sets a number field.
     *
     * @param name the field name from the catalogue
     * @param value the value
     * @return this line
     */
    public Line with(String name, long value) {
      return put(name, value);
    }

    /**
     * Sets a boolean field.
     *
     * @param name the field name from the catalogue
     * @param value the value
     * @return this line
     */
    public Line with(String name, boolean value) {
      return put(name, value);
    }

    /**
     * Sets a list field.
     *
     * @param name the field name from the catalogue
     * @param value the texts
     * @return this line
     */
    public Line with(String name, List<String> value) {
      return put(name, List.copyOf(value));
    }

    /**
     * Sets the field {@code exception} to the class names of an exception and its causes (never
     * their messages).
     *
     * @param e the exception
     * @return this line
     */
    public Line exception(Throwable e) {
      return put("exception", exceptionNames(e));
    }

    /**
     * Sets a number field that may be unknown.
     *
     * @param name the field name from the catalogue
     * @param value the value, or {@code null} to leave the optional field out
     * @return this line
     */
    public Line withNumber(String name, @Nullable Long value) {
      return put(name, value);
    }

    private Line put(String name, @Nullable Object value) {
      assert event.fields.contains(name) : event.eventName + " has no field " + name;
      if (value != null) {
        values.put(name, value);
      }
      return this;
    }

    /**
     * Tells the listeners and writes the line if its level is enabled. Never throws (EC-2), except
     * an {@link AssertionError} with assertions on (tests) if a required field is missing.
     */
    public void log() {
      assert values.keySet().containsAll(event.required)
          : event.eventName + " lacks fields of " + event.required;
      Map<String, Object> fields = Collections.unmodifiableMap(values);
      for (EventListener listener : LISTENERS) {
        try {
          listener.onEvent(event, fields);
        } catch (RuntimeException e) {
          // a listener never breaks the caller
        }
      }
      try {
        if (!event.logger.isEnabledForLevel(event.level)) {
          return;
        }
        LoggingEventBuilder builder = event.logger.atLevel(event.level).addMarker(MARKER);
        for (Map.Entry<String, Object> entry : values.entrySet()) {
          builder = builder.addKeyValue(entry.getKey(), entry.getValue());
        }
        builder.log(event.eventName);
      } catch (RuntimeException e) {
        // logging never breaks the caller (EC-2)
      }
    }
  }

  /**
   * The class names of an exception and its causes, outermost first, at most 8.
   *
   * @param e the exception
   * @return the names
   */
  @SuppressWarnings("ReferenceEquality") // a cause that is the exception itself ends the chain
  public static List<String> exceptionNames(Throwable e) {
    List<String> names = new ArrayList<>();
    Throwable current = e;
    while (current != null && names.size() < 8) {
      names.add(current.getClass().getName());
      current = current.getCause() == current ? null : current.getCause();
    }
    return List.copyOf(names);
  }
}
