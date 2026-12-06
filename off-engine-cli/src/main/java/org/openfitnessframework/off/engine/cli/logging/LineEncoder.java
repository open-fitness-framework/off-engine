package org.openfitnessframework.off.engine.cli.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.encoder.EncoderBase;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;

/**
 * The common part of the OFE's encoders: turns a logging event into its catalogue line — time,
 * level, event name, context ids and fields. A line from a library (no catalogue marker) becomes
 * {@code library.log} with its logger name and exception class names only, never its message.
 * Encoding never throws (PROJ-15 EC-2).
 */
abstract class LineEncoder extends EncoderBase<ILoggingEvent> {

  /** RFC 3339 in UTC with milliseconds. */
  static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private static final byte[] NOTHING = new byte[0];

  /**
   * One line, ready to be written.
   *
   * @param ts the time
   * @param level the level
   * @param event the event name
   * @param fields context ids, then the event's fields, in order
   */
  record Line(String ts, String level, String event, Map<String, Object> fields) {}

  @Override
  public byte[] headerBytes() {
    return NOTHING;
  }

  @Override
  public byte[] footerBytes() {
    return NOTHING;
  }

  @Override
  public byte[] encode(ILoggingEvent event) {
    try {
      return (format(line(event)) + "\n").getBytes(StandardCharsets.UTF_8);
    } catch (RuntimeException e) {
      return NOTHING; // a line that cannot be encoded is dropped, never the caller's work
    }
  }

  /**
   * Formats one line, without the line break.
   *
   * @param line the line
   * @return the text
   */
  abstract String format(Line line);

  static Line line(ILoggingEvent event) {
    String ts = TS.format(Instant.ofEpochMilli(event.getTimeStamp()));
    String level = event.getLevel().toString();
    Map<String, Object> fields = new LinkedHashMap<>();
    Map<String, String> mdc = event.getMDCPropertyMap();
    if (mdc != null) {
      putContext(fields, mdc, LogContext.REQUEST_ID);
      putContext(fields, mdc, LogContext.JOB_ID);
    }
    if (isCatalogue(event)) {
      List<KeyValuePair> pairs = event.getKeyValuePairs();
      if (pairs != null) {
        for (KeyValuePair pair : pairs) {
          if (pair.value != null) {
            fields.put(pair.key, pair.value);
          }
        }
      }
      return new Line(ts, level, String.valueOf(event.getMessage()), fields);
    }
    fields.put("logger", event.getLoggerName());
    IThrowableProxy thrown = event.getThrowableProxy();
    if (thrown != null) {
      fields.put("exception", exceptionNames(thrown));
    }
    return new Line(ts, level, OfeEvent.LIBRARY_LOG.eventName(), fields);
  }

  private static void putContext(Map<String, Object> fields, Map<String, String> mdc, String key) {
    String value = mdc.get(key);
    if (value != null) {
      fields.put(key, value);
    }
  }

  private static boolean isCatalogue(ILoggingEvent event) {
    List<Marker> markers = event.getMarkerList();
    return markers != null && markers.contains(OfeEvent.MARKER);
  }

  private static List<String> exceptionNames(IThrowableProxy thrown) {
    List<String> names = new ArrayList<>();
    @Nullable IThrowableProxy current = thrown;
    while (current != null && names.size() < 8) {
      names.add(current.getClassName());
      current = current.getCause();
    }
    return names;
  }
}
