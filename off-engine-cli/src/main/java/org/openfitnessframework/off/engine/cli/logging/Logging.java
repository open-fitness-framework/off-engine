package org.openfitnessframework.off.engine.cli.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.OutputStreamAppender;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;

/**
 * Switches the OFE's log output (PROJ-15 AC-1, AC-2): {@code serve} and {@code runner} write JSON
 * lines to stdout, every other command readable text to stderr ({@code --log-format json} for JSON
 * lines there too). The level is {@code ERROR}, {@code WARN}, {@code INFO} (default) or {@code
 * DEBUG}; libraries (Jetty, Javalin) log at {@code WARN} at most.
 */
public final class Logging {

  /** The output format. */
  public enum Format {
    /** Readable text lines. */
    TEXT,
    /** JSON lines. */
    JSON
  }

  /** The levels that may be configured, lowest last. */
  public static final List<String> LEVELS = List.of("ERROR", "WARN", "INFO", "DEBUG");

  /** The default level. */
  public static final String DEFAULT_LEVEL = "INFO";

  private static final String APPENDER = "ofe";

  /** The appenders a new configuration replaces: its own and the default one of logback.xml. */
  private static final List<String> REPLACED = List.of(APPENDER, "STDERR");

  private static final List<String> LIBRARIES = List.of("org.eclipse.jetty", "io.javalin");

  private Logging() {}

  /**
   * Reads a level.
   *
   * @param value the value, any case
   * @return the level, or {@code null} if it is not one of {@link #LEVELS}
   */
  public static @Nullable Level level(@Nullable String value) {
    if (value == null) {
      return null;
    }
    String upper = value.strip().toUpperCase(Locale.ROOT);
    return LEVELS.contains(upper) ? Level.toLevel(upper) : null;
  }

  /**
   * Reads a format.
   *
   * @param value {@code text} or {@code json}, any case
   * @return the format, or {@code null} if it is neither
   */
  public static @Nullable Format format(@Nullable String value) {
    if (value == null) {
      return null;
    }
    return switch (value.strip().toLowerCase(Locale.ROOT)) {
      case "text" -> Format.TEXT;
      case "json" -> Format.JSON;
      default -> null;
    };
  }

  /**
   * Sends every log line to one stream in one format and sets the level. Does nothing if Logback is
   * not the SLF4J backend.
   *
   * @param format the format
   * @param out the stream; it is never closed by logging
   * @param level the level
   */
  public static synchronized void configure(Format format, OutputStream out, Level level) {
    LoggerContext context = context();
    if (context == null) {
      return;
    }
    Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    for (String name : REPLACED) {
      Appender<ILoggingEvent> old = root.getAppender(name);
      if (old != null) {
        root.detachAppender(old);
        old.stop();
      }
    }
    LineEncoder encoder = format == Format.JSON ? new JsonLineEncoder() : new TextLineEncoder();
    encoder.setContext(context);
    encoder.start();
    OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();
    appender.setContext(context);
    appender.setName(APPENDER);
    appender.setEncoder(encoder);
    appender.setImmediateFlush(true);
    appender.setOutputStream(new Unclosable(Objects.requireNonNull(out, "out")));
    appender.start();
    root.addAppender(appender);
    setLevel(level);
  }

  /**
   * Sets the level; libraries stay at {@code WARN} or above.
   *
   * @param level the level
   */
  public static synchronized void setLevel(Level level) {
    LoggerContext context = context();
    if (context == null) {
      return;
    }
    context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(level);
    Level libraries = level.isGreaterOrEqual(Level.WARN) ? level : Level.WARN;
    for (String library : LIBRARIES) {
      context.getLogger(library).setLevel(libraries);
    }
  }

  private static @Nullable LoggerContext context() {
    ILoggerFactory factory = LoggerFactory.getILoggerFactory();
    return factory instanceof LoggerContext context ? context : null;
  }

  /** Keeps logging from closing stdout or stderr when the appender stops. */
  private static final class Unclosable extends FilterOutputStream {

    Unclosable(OutputStream out) {
      super(out);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      out.write(b, off, len);
    }

    @Override
    public void close() throws IOException {
      flush();
    }
  }
}
