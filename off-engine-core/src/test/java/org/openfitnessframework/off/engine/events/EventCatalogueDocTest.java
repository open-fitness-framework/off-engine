package org.openfitnessframework.off.engine.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The event catalogue in {@code docs/operations.md} equals {@link OfeEvent} (PROJ-15 AC-3). */
class EventCatalogueDocTest {

  private static final Pattern ROW =
      Pattern.compile("^\\| `([a-z_.]+)` \\| (ERROR|WARN|INFO|DEBUG) \\| ([^|]+) \\| [^|]+ \\|$");

  private static String row(OfeEvent event) {
    List<String> fields = new ArrayList<>();
    for (String field : event.fields()) {
      fields.add("`" + field + (event.requiredFields().contains(field) ? "" : "?") + "`");
    }
    return event.eventName()
        + " "
        + event.level()
        + " "
        + (fields.isEmpty() ? "–" : String.join(", ", fields));
  }

  @Test
  void theDocumentedCatalogueIsTheCodes() throws IOException {
    Path operations = Path.of("..", "docs", "operations.md");
    List<String> documented = new ArrayList<>();
    for (String line : Files.readAllLines(operations, StandardCharsets.UTF_8)) {
      Matcher m = ROW.matcher(line);
      if (m.matches()) {
        documented.add(m.group(1) + " " + m.group(2) + " " + m.group(3).strip());
      }
    }
    List<String> code = new ArrayList<>();
    for (OfeEvent event : OfeEvent.values()) {
      code.add(row(event));
    }
    assertThat(documented).containsExactlyElementsOf(code);
  }
}
