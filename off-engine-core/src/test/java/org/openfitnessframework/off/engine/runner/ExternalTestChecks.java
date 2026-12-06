package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Collectors;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions.Definition;

/**
 * Writes external check directories at test time: a {@code check.json}, the definition documents
 * and a Python program (the check itself may be written in any language; Python keeps the JSON
 * handling short).
 */
final class ExternalTestChecks {

  /**
   * The head of every test program: reads the request into {@code req}; {@code respond(obj)} writes
   * the response and exits 0.
   */
  static final String HEAD =
      """
      #!/usr/bin/env python3
      import json, os, sys, time, signal, resource
      req = json.loads(sys.stdin.buffer.read() or b'null')
      P = "https://open-fitness-framework.org/ofe/check-protocol/v1"
      def respond(obj):
          sys.stdout.write(json.dumps(obj))
          sys.stdout.flush()
          sys.exit(0)
      """;

  private ExternalTestChecks() {}

  static String ref(Definition d) {
    return "{\"id\":\""
        + d.ref().id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + d.ref().digest().value()
        + "\"}}";
  }

  static String declaration(String id, List<Definition> definitions, List<String> command) {
    return "{\"id\":\""
        + id
        + "\",\"version\":\"1.0.0\",\"protocol\":\""
        + CheckProtocol.ID
        + "\",\"definitions\":["
        + definitions.stream().map(ExternalTestChecks::ref).collect(Collectors.joining(","))
        + "],\"command\":["
        + command.stream().map(ExternalTestChecks::quote).collect(Collectors.joining(","))
        + "]}";
  }

  static String quote(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  /** A check directory with the given declaration text, definitions and an executable program. */
  static Path directory(
      Path root, String name, String declaration, List<Definition> definitions, String program)
      throws IOException {
    Path directory = Files.createDirectories(root.resolve(name));
    Files.writeString(directory.resolve("check.json"), declaration, StandardCharsets.UTF_8);
    Path folder = Files.createDirectories(directory.resolve("definitions"));
    for (int i = 0; i < definitions.size(); i++) {
      Files.write(folder.resolve("definition-" + i + ".json"), definitions.get(i).bytes());
    }
    Path script = directory.resolve("check.py");
    Files.writeString(script, program, StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
    return directory;
  }

  /** A check directory whose program is {@link #HEAD} plus the body. */
  static Path python(Path root, String name, String id, List<Definition> definitions, String body)
      throws IOException {
    return directory(
        root,
        name,
        declaration(id, definitions, List.of("./check.py")),
        definitions,
        HEAD + body.stripIndent() + "\n");
  }

  /** Loads the one check below {@code root}. */
  static ExternalCheck load(Path root, LaunchSettings settings) {
    Checked<List<ExternalCheck>> loaded = ExternalChecks.load(root, settings);
    if (!loaded.isOk()) {
      throw new IllegalStateException(loaded.problems().toString());
    }
    return loaded.value().get(0);
  }
}
