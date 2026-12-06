package org.openfitnessframework.off.engine.cli.logging;

import java.util.List;
import java.util.Map;

/**
 * One JSON object per line (PROJ-15 AC-1): {@code ts} (UTC, RFC 3339), {@code level}, {@code
 * event}, then {@code requestId} and {@code jobId} when the line belongs to a request or job, then
 * the event's fields, all as top-level members. Numbers and booleans stay JSON numbers and
 * booleans; lists become arrays of strings.
 */
public final class JsonLineEncoder extends LineEncoder {

  /** Creates the encoder; Logback configures and starts it. */
  public JsonLineEncoder() {
    super();
  }

  @Override
  String format(Line line) {
    StringBuilder out = new StringBuilder(128);
    out.append("{\"ts\":");
    string(out, line.ts());
    out.append(",\"level\":");
    string(out, line.level());
    out.append(",\"event\":");
    string(out, line.event());
    for (Map.Entry<String, Object> field : line.fields().entrySet()) {
      out.append(',');
      string(out, field.getKey());
      out.append(':');
      value(out, field.getValue());
    }
    return out.append('}').toString();
  }

  private static void value(StringBuilder out, Object value) {
    if (value instanceof Long || value instanceof Integer || value instanceof Boolean) {
      out.append(value);
    } else if (value instanceof List<?> list) {
      out.append('[');
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) {
          out.append(',');
        }
        string(out, String.valueOf(list.get(i)));
      }
      out.append(']');
    } else {
      string(out, String.valueOf(value));
    }
  }

  /** A JSON string: quotes, backslashes and every control character escaped. */
  static void string(StringBuilder out, String text) {
    out.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x7f || c == 0x2028 || c == 0x2029) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}
