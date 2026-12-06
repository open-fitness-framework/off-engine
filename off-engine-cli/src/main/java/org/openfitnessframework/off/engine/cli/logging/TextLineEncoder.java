package org.openfitnessframework.off.engine.cli.logging;

import java.util.List;
import java.util.Map;

/**
 * The CLI's readable lines (PROJ-15 AC-1): {@code <ts> <LEVEL> <event> key=value …}; a value with
 * spaces, quotes, {@code =} or control characters is quoted and escaped like a JSON string, so a
 * line never breaks.
 */
public final class TextLineEncoder extends LineEncoder {

  /** Creates the encoder; Logback configures and starts it. */
  public TextLineEncoder() {
    super();
  }

  @Override
  String format(Line line) {
    StringBuilder out = new StringBuilder(128);
    out.append(line.ts()).append(' ').append(String.format("%-5s", line.level())).append(' ');
    out.append(line.event());
    for (Map.Entry<String, Object> field : line.fields().entrySet()) {
      out.append(' ').append(field.getKey()).append('=');
      Object value = field.getValue();
      if (value instanceof List<?> list) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
          if (i > 0) {
            items.append(',');
          }
          items.append(list.get(i));
        }
        text(out, "[" + items + "]");
      } else {
        text(out, String.valueOf(value));
      }
    }
    return out.toString();
  }

  private static void text(StringBuilder out, String value) {
    boolean plain = !value.isEmpty();
    for (int i = 0; i < value.length() && plain; i++) {
      char c = value.charAt(i);
      plain = c > 0x20 && c != '"' && c != '=' && c != 0x7f && c != 0x2028 && c != 0x2029;
    }
    if (plain) {
      out.append(value);
    } else {
      JsonLineEncoder.string(out, value);
    }
  }
}
