package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssertionDefinition;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.runner.internal.Commands;
import org.openfitnessframework.off.engine.runner.internal.Declarations;

/**
 * Reads the external-checks directory at startup (PROJ-11 AC-7, AC-8): every direct subdirectory
 * with a {@code check.json} is one external check; other subdirectories and files are ignored.
 *
 * <p>Every problem is collected and names the check directory: a declaration that is not valid
 * against the schema of its protocol, including an artifact pointer that is not a JSON Pointer or
 * artifact pointers in a v1 declaration ({@link OfeCode#INVALID_DECLARATION}, PROJ-24 AC-3, AC-4),
 * a protocol other than v1 and v2 ({@link OfeCode#UNSUPPORTED_PROTOCOL}), a definition document
 * missing from {@code definitions/} or not matching its digest ({@link
 * OfeCode#DEFINITION_NOT_FOUND}, {@link OfeCode#DEFINITION_DIGEST_MISMATCH}), a program that cannot
 * be found, including the interpreter of a {@code #!} line and, on Linux, the tools {@code setsid}
 * and {@code prlimit} the launcher needs ({@link OfeCode#COMMAND_NOT_FOUND}). Nothing is executed.
 * Whether the id is an absolute URI and whether checks collide is decided by the registry, as for
 * every check.
 */
public final class ExternalChecks {

  /** The declaration file of a check directory. */
  public static final String DECLARATION = "check.json";

  /** The folder of the definition documents in a check directory. */
  public static final String DEFINITIONS = "definitions";

  /** The largest definition document: 16 MiB (off-core's artifact limit). */
  static final int MAX_DEFINITION_BYTES = 16 << 20;

  /** The tools the launcher needs on Linux. */
  static final List<String> LINUX_TOOLS = List.of("setsid", "prlimit");

  private ExternalChecks() {}

  /**
   * Reads every declaration below the directory.
   *
   * @param directory the configured external-checks directory
   * @param settings the process limits the checks run with
   * @return the checks, sorted by directory name, or every problem
   */
  public static Checked<List<ExternalCheck>> load(Path directory, LaunchSettings settings) {
    return load(directory, settings, Commands.isLinux());
  }

  static Checked<List<ExternalCheck>> load(Path directory, LaunchSettings settings, boolean linux) {
    Path root = directory.toAbsolutePath().normalize();
    String where = "external-checks directory " + root;
    if (!Files.isDirectory(root)) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG, where, "the configured external-checks directory does not exist");
    }
    TreeMap<String, Path> candidates = new TreeMap<>();
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
      for (Path entry : entries) {
        if (Files.isDirectory(entry) && Files.isRegularFile(entry.resolve(DECLARATION))) {
          candidates.put(entry.getFileName().toString(), entry);
        }
      }
    } catch (IOException e) {
      return Checked.failed(
          OfeCode.INVALID_CONFIG, where, "the external-checks directory cannot be read");
    }
    List<Problem> problems = new ArrayList<>();
    List<ExternalCheck> checks = new ArrayList<>();
    for (Path checkDirectory : candidates.values()) {
      ExternalCheck check = read(checkDirectory.toAbsolutePath().normalize(), settings, problems);
      if (check != null) {
        checks.add(check);
      }
    }
    if (linux && !candidates.isEmpty()) {
      for (String tool : LINUX_TOOLS) {
        if (Commands.onPath(tool).isEmpty()) {
          problems.add(
              new Problem(
                  OfeCode.COMMAND_NOT_FOUND,
                  where,
                  tool
                      + " (util-linux) is not on "
                      + Commands.PATH
                      + "; the OFE needs it to apply the process controls of external checks"));
        }
      }
    }
    return problems.isEmpty() ? Checked.ok(List.copyOf(checks)) : Checked.failed(problems);
  }

  private static @Nullable ExternalCheck read(
      Path checkDirectory, LaunchSettings settings, List<Problem> problems) {
    String where = "external check " + checkDirectory;
    byte[] bytes;
    try {
      if (Files.size(checkDirectory.resolve(DECLARATION)) > Declarations.MAX_BYTES) {
        problems.add(
            new Problem(
                OfeCode.INVALID_DECLARATION,
                where,
                DECLARATION + " is larger than " + Declarations.MAX_BYTES + " bytes"));
        return null;
      }
      bytes = Files.readAllBytes(checkDirectory.resolve(DECLARATION));
    } catch (IOException e) {
      problems.add(
          new Problem(OfeCode.INVALID_DECLARATION, where, DECLARATION + " cannot be read"));
      return null;
    }
    Declarations.Result result = Declarations.read(bytes);
    if (result.unsupportedProtocol() != null) {
      problems.add(
          new Problem(
              OfeCode.UNSUPPORTED_PROTOCOL,
              where,
              "the declaration names protocol \""
                  + printable(result.unsupportedProtocol())
                  + "\"; this OFE speaks "
                  + CheckProtocol.ID
                  + " and "
                  + CheckProtocol.V2_ID));
    }
    if (!result.problems().isEmpty()) {
      String schema =
          CheckProtocol.byId(String.valueOf(result.protocol()))
              .map(CheckProtocol::id)
              .orElse(CheckProtocol.ID);
      problems.add(
          new Problem(
              OfeCode.INVALID_DECLARATION,
              where,
              DECLARATION
                  + " does not validate against "
                  + schema
                  + ": "
                  + String.join("; ", result.problems())));
      return null;
    }
    Declarations.Declaration declaration = result.declaration();
    if (declaration == null || result.unsupportedProtocol() != null) {
      return null;
    }
    boolean ok = true;
    Map<ArtifactRef, byte[]> definitions = definitions(checkDirectory, declaration, problems);
    if (definitions == null) {
      ok = false;
    }
    List<String> command = new ArrayList<>(declaration.command());
    String program = command.get(0);
    Optional<Path> resolved = Commands.resolve(checkDirectory, program);
    if (resolved.isEmpty()) {
      problems.add(
          new Problem(
              OfeCode.COMMAND_NOT_FOUND,
              where,
              "the program \""
                  + printable(program)
                  + "\" is neither an executable file relative to the check directory nor on "
                  + Commands.PATH));
      ok = false;
    } else {
      String missing = Commands.missingInterpreter(resolved.get());
      if (missing != null) {
        problems.add(
            new Problem(
                OfeCode.COMMAND_NOT_FOUND,
                where,
                "the interpreter of \"" + printable(program) + "\" is not found: " + missing));
        ok = false;
      }
      command.set(0, resolved.get().toString());
    }
    if (!ok || definitions == null) {
      return null;
    }
    return new ExternalCheck(
        checkDirectory,
        declaration.id().strip(),
        declaration.version().strip(),
        definitions,
        command,
        declaration.timeout(),
        settings,
        declaration.protocol(),
        declaration.artifactParameters());
  }

  /** The verified definition documents, or {@code null} after a problem. */
  private static @Nullable Map<ArtifactRef, byte[]> definitions(
      Path checkDirectory, Declarations.Declaration declaration, List<Problem> problems) {
    String where = "external check " + checkDirectory;
    Path folder = checkDirectory.resolve(DEFINITIONS);
    List<byte[]> documents = new ArrayList<>();
    if (Files.isDirectory(folder)) {
      try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
        List<Path> sorted = new ArrayList<>();
        files.forEach(sorted::add);
        sorted.sort(null);
        for (Path file : sorted) {
          if (Files.isRegularFile(file) && Files.size(file) <= MAX_DEFINITION_BYTES) {
            try (InputStream in = Files.newInputStream(file)) {
              documents.add(in.readNBytes(MAX_DEFINITION_BYTES));
            }
          }
        }
      } catch (IOException e) {
        problems.add(
            new Problem(OfeCode.DEFINITION_NOT_FOUND, where, DEFINITIONS + "/ cannot be read"));
        return null;
      }
    }
    Map<ArtifactRef, byte[]> found = new LinkedHashMap<>();
    boolean ok = true;
    for (ArtifactRef ref : declaration.definitions()) {
      byte[] match = null;
      boolean sameId = false;
      for (byte[] document : documents) {
        if (Digests.sha256(document).value().equals(ref.digest().value())) {
          match = document;
          break;
        }
        var parsed = AssertionDefinition.read(document);
        if (parsed.isValid() && parsed.value().id().equals(ref.id())) {
          sameId = true;
        }
      }
      if (match != null) {
        found.put(ref, match);
      } else if (sameId) {
        problems.add(
            new Problem(
                OfeCode.DEFINITION_DIGEST_MISMATCH,
                where,
                "definition "
                    + describe(ref)
                    + ": the document in "
                    + DEFINITIONS
                    + "/ with this id does not match the declared digest"));
        ok = false;
      } else {
        problems.add(
            new Problem(
                OfeCode.DEFINITION_NOT_FOUND,
                where,
                "definition " + describe(ref) + " is not in " + DEFINITIONS + "/"));
        ok = false;
      }
    }
    return ok ? found : null;
  }

  private static String describe(ArtifactRef ref) {
    return ref.id() + " (" + ref.digest().algorithm() + " " + ref.digest().value() + ")";
  }

  private static String printable(String value) {
    String cut = value.length() > 200 ? value.substring(0, 200) + "…" : value;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }
}
