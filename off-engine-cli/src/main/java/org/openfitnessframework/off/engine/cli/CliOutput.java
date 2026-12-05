package org.openfitnessframework.off.engine.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.EngineViolation;

/** Shared output of the binding commands: results as bytes on stdout, diagnostics on stderr. */
final class CliOutput {

  private CliOutput() {}

  /**
   * Prints violations to stderr, one per line: {@code ofe: <input> [<location>]: <CODE>: message}.
   *
   * @param err stderr
   * @param violations the violations
   * @param snapshotLabel how to name the snapshot path (e.g. the argument as given)
   */
  static void printViolations(
      PrintWriter err, List<EngineViolation> violations, String snapshotLabel) {
    for (EngineViolation v : violations) {
      StringBuilder line = new StringBuilder("ofe: ");
      if (v.input().equals(EngineViolation.SNAPSHOT)) {
        line.append(v.location().isEmpty() ? snapshotLabel : "entry \"" + v.location() + "\"");
      } else {
        line.append(label(v.input()));
        if (!v.location().isEmpty()) {
          line.append(" at ").append(v.location());
        }
      }
      line.append(": ").append(v.code()).append(": ").append(v.message());
      err.println(line);
    }
    err.flush();
  }

  /**
   * Returns the option that supplies an input.
   *
   * @param input the engine input name
   * @return the option name, or the input name if no option supplies it
   */
  static String label(String input) {
    return switch (input) {
      case EngineViolation.ASSET_ID -> "--asset-id";
      case EngineViolation.REPRESENTATION_ID -> "--representation-id";
      case EngineViolation.SNAPSHOT_ID -> "--snapshot-id";
      case EngineViolation.MANIFEST -> "--manifest";
      case EngineViolation.BINDING -> "--binding";
      case EngineViolation.REPORT -> "--from-report";
      case EngineViolation.REQUEST -> "--from-request";
      case EngineViolation.DECISION -> "--decision";
      case EngineViolation.ORDER -> "order";
      case EngineViolation.PROFILE -> "profile";
      default -> input;
    };
  }

  /**
   * Writes a JSON value as JCS bytes.
   *
   * @param value the value (integers only)
   * @return the bytes
   */
  static byte[] jcs(JsonValue value) {
    Validation<byte[]> bytes = Jcs.write(value);
    if (!bytes.isValid()) {
      throw new IllegalStateException("output cannot be written as JCS");
    }
    return bytes.value();
  }

  /**
   * Writes bytes to stdout and flushes.
   *
   * @param out stdout
   * @param bytes the bytes
   */
  static void write(OutputStream out, byte[] bytes) {
    try {
      out.write(bytes);
      out.flush();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Writes text as UTF-8 to stdout and flushes.
   *
   * @param out stdout
   * @param text the text
   */
  static void write(OutputStream out, String text) {
    write(out, text.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Writes a file.
   *
   * @param file the file
   * @param bytes the content
   * @throws IllegalArgumentException if the file cannot be written (a usage error: e.g. the folder
   *     does not exist)
   */
  static void writeFile(Path file, byte[] bytes) {
    try {
      Files.write(file, bytes);
    } catch (IOException e) {
      throw new IllegalArgumentException(
          "cannot write " + file + " (" + e.getClass().getSimpleName() + ")", e);
    }
  }

  /**
   * Reads an input file.
   *
   * @param file the file
   * @param option the option that named it
   * @return the bytes
   * @throws IllegalArgumentException if the file cannot be read
   */
  static byte[] readFile(Path file, String option) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new IllegalArgumentException(
          option + ": cannot read " + file + " (" + e.getClass().getSimpleName() + ")", e);
    }
  }
}
