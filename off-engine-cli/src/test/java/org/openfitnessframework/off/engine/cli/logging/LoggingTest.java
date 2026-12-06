package org.openfitnessframework.off.engine.cli.logging;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Level;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.slf4j.LoggerFactory;

/** The log lines of the CLI and the services (PROJ-15 AC-1, AC-2, EC-2). */
class LoggingTest {

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  @AfterEach
  void restore() {
    Logging.configure(Logging.Format.TEXT, System.err, Level.INFO);
  }

  private List<String> lines() {
    return out.toString(UTF_8).lines().toList();
  }

  private static JsonObject json(String line) {
    var parsed = OffJson.parse(line.getBytes(UTF_8));
    assertThat(parsed.isValid()).as(line).isTrue();
    return (JsonObject) parsed.value();
  }

  private static JsonValue member(JsonObject object, String name) {
    return object.get(name).orElseThrow(() -> new AssertionError("no " + name + " in " + object));
  }

  private static String string(JsonObject object, String name) {
    return ((JsonString) member(object, name)).value();
  }

  private static void finished() {
    OfeEvent.JOB_FINISHED
        .line()
        .with("jobId", "job-1")
        .with("client", "github|1")
        .with("status", "failed")
        .with("durationMs", 1234)
        .with("statements", 2)
        .with("code", "ASSESSMENT_REJECTED")
        .log();
  }

  @Test
  void jsonLinesHaveTheEventAndItsFieldsAtTheTopLevel() {
    Logging.configure(Logging.Format.JSON, out, Level.INFO);
    LogContext.within("req-1", "job-1", LoggingTest::finished);
    OfeEvent.HEALTH_DOWN
        .line()
        .with("component", "runner")
        .with("error", "quote \" backslash \\ newline \n tab \t bell \u0007 sep \u2028")
        .with("critical", true)
        .log();
    OfeEvent.ASSESS_REJECTED.line().with("codes", List.of("A", "B\"")).log();

    List<String> lines = lines();
    assertThat(lines).hasSize(3);
    JsonObject job = json(lines.get(0));
    assertThat(string(job, "ts")).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z");
    assertThat(string(job, "level")).isEqualTo("INFO");
    assertThat(string(job, "event")).isEqualTo("job.finished");
    assertThat(string(job, "requestId")).isEqualTo("req-1");
    assertThat(string(job, "jobId")).isEqualTo("job-1");
    assertThat(string(job, "client")).isEqualTo("github|1");
    assertThat(((JsonNumber) member(job, "durationMs")).bigDecimalValue().longValue())
        .isEqualTo(1234);
    assertThat(string(job, "code")).isEqualTo("ASSESSMENT_REJECTED");
    assertThat(job.members().keySet())
        .containsExactly(
            "ts",
            "level",
            "event",
            "requestId",
            "jobId",
            "client",
            "status",
            "durationMs",
            "statements",
            "code");

    JsonObject down = json(lines.get(1));
    assertThat(string(down, "level")).isEqualTo("WARN");
    assertThat(string(down, "error"))
        .isEqualTo("quote \" backslash \\ newline \n tab \t bell \u0007 sep \u2028");
    assertThat(member(down, "critical")).isEqualTo(JsonBoolean.TRUE);
    assertThat(down.members()).doesNotContainKey("requestId");
    assertThat(lines.get(1)).doesNotContain("\u2028").doesNotContain("\u0007");

    JsonArray codes = (JsonArray) member(json(lines.get(2)), "codes");
    assertThat(codes.elements()).containsExactly(new JsonString("A"), new JsonString("B\""));
  }

  @Test
  void textLinesAreReadable() {
    Logging.configure(Logging.Format.TEXT, out, Level.INFO);
    LogContext.within("req-1", null, LoggingTest::finished);
    OfeEvent.HEALTH_DOWN
        .line()
        .with("component", "runner")
        .with("error", "not connected")
        .with("critical", false)
        .log();
    List<String> lines = lines();
    assertThat(lines).hasSize(2);
    assertThat(lines.get(0))
        .matches(
            "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z INFO  job\\.finished requestId=req-1"
                + " jobId=job-1 client=github\\|1 status=failed durationMs=1234 statements=2"
                + " code=ASSESSMENT_REJECTED");
    assertThat(lines.get(1))
        .endsWith("WARN  health.down component=runner error=\"not connected\" critical=false");
  }

  @Test
  void otherLinesKeepOnlyTheLoggerAndExceptionClasses() {
    Logging.configure(Logging.Format.JSON, out, Level.INFO);
    LoggerFactory.getLogger("com.example.Library")
        .warn(
            "token {} leaked",
            "secret-value",
            new UncheckedIOException("secret-message", new IOException("secret-cause")));
    List<String> lines = lines();
    assertThat(lines).singleElement().satisfies(l -> assertThat(l).doesNotContain("secret"));
    JsonObject line = json(lines.get(0));
    assertThat(string(line, "event")).isEqualTo("library.log");
    assertThat(string(line, "level")).isEqualTo("WARN");
    assertThat(string(line, "logger")).isEqualTo("com.example.Library");
    assertThat(((JsonArray) member(line, "exception")).elements())
        .containsExactly(
            new JsonString(UncheckedIOException.class.getName()),
            new JsonString(IOException.class.getName()));
  }

  @Test
  void linesBelowTheLevelAreNotWritten() {
    Logging.configure(Logging.Format.JSON, out, Level.WARN);
    finished(); // INFO
    OfeEvent.CHECKS_LOCAL.line().log(); // WARN
    assertThat(lines()).singleElement().satisfies(l -> assertThat(l).contains("checks.local"));

    out.reset();
    Logging.setLevel(Level.DEBUG);
    OfeEvent.HTTP_REQUEST
        .line()
        .with("method", "GET")
        .with("route", "/v1/jobs/{id}")
        .with("status", 200)
        .with("durationMs", 1)
        .log();
    LoggerFactory.getLogger("org.eclipse.jetty.server.Server").info("jetty chatter");
    assertThat(lines()).singleElement().satisfies(l -> assertThat(l).contains("http.request"));

    out.reset();
    Logging.setLevel(Level.ERROR);
    OfeEvent.CHECKS_LOCAL.line().log();
    assertThat(lines()).isEmpty();
  }

  @Test
  void levelsAndFormatsAreReadInAnyCase() {
    assertThat(Logging.level("debug")).isEqualTo(Level.DEBUG);
    assertThat(Logging.level(" Warn ")).isEqualTo(Level.WARN);
    assertThat(Logging.level("TRACE")).isNull();
    assertThat(Logging.level("verbose")).isNull();
    assertThat(Logging.level(null)).isNull();
    assertThat(Logging.format("JSON")).isEqualTo(Logging.Format.JSON);
    assertThat(Logging.format("text")).isEqualTo(Logging.Format.TEXT);
    assertThat(Logging.format("xml")).isNull();
    assertThat(Logging.format(null)).isNull();
  }

  @Test
  void aBrokenOutputNeverBreaksTheCaller() {
    // EC-2: stdout closed or broken
    OutputStream broken =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            throw new IOException("closed");
          }

          @Override
          public void write(byte[] b, int off, int len) throws IOException {
            throw new IOException("closed");
          }
        };
    Logging.configure(Logging.Format.JSON, broken, Level.INFO);
    assertThatCode(
            () -> {
              for (int i = 0; i < 3; i++) {
                finished();
                LoggerFactory.getLogger("x").error("failure", new IllegalStateException());
              }
            })
        .doesNotThrowAnyException();
  }

  @Test
  void configuringKeepsAppendersItDidNotAdd() {
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> other =
        new ch.qos.logback.core.read.ListAppender<>();
    other.start();
    root.addAppender(other);
    try {
      Logging.configure(Logging.Format.JSON, out, Level.INFO);
      Logging.configure(Logging.Format.JSON, out, Level.INFO);
      finished();
      assertThat(other.list).hasSize(1);
      assertThat(lines()).hasSize(1); // the earlier appender of Logging was replaced
    } finally {
      root.detachAppender(other);
    }
  }

  @Test
  void configuringDoesNotCloseTheStream() {
    boolean[] closed = new boolean[1];
    OutputStream stream =
        new ByteArrayOutputStream() {
          @Override
          public void close() {
            closed[0] = true;
          }
        };
    Logging.configure(Logging.Format.JSON, stream, Level.INFO);
    Logging.configure(Logging.Format.TEXT, out, Level.INFO);
    assertThat(closed[0]).isFalse();
  }
}
