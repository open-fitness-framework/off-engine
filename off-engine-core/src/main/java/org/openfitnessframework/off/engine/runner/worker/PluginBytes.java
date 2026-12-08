package org.openfitnessframework.off.engine.runner.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.registry.CheckRegistry;
import org.openfitnessframework.off.engine.registry.PluginJar;

/**
 * The bytes of every plug-in JAR as the check runner registered them (PROJ-20 AC-4): read once at
 * startup from the file the registry was built from (the JAR or its allowlist copy) and checked
 * against the registered SHA-256. Workers get exactly these bytes, so a JAR replaced on disk after
 * startup changes nothing until the runner restarts.
 */
public final class PluginBytes {

  /** One JAR: its file name, registered SHA-256 (lowercase hex) and bytes. */
  private static final class Jar {
    private final String fileName;
    private final String sha256;
    private final byte[] bytes;

    Jar(String fileName, String sha256, byte[] bytes) {
      this.fileName = fileName;
      this.sha256 = sha256;
      this.bytes = bytes;
    }

    String fileName() {
      return fileName;
    }

    String sha256() {
      return sha256;
    }

    byte[] bytes() {
      return bytes;
    }
  }

  private final Map<String, Jar> jars;

  private PluginBytes(Map<String, Jar> jars) {
    this.jars = Map.copyOf(jars);
  }

  /**
   * No plug-in JARs.
   *
   * @return the empty set
   */
  public static PluginBytes none() {
    return new PluginBytes(Map.of());
  }

  /**
   * Reads every registered JAR once.
   *
   * @param registry the registry (loaded from manifests only)
   * @return the bytes, or {@link OfeCode#PLUGIN_LOAD_FAILED} for a JAR that cannot be read or whose
   *     bytes no longer match its registered SHA-256
   */
  public static Checked<PluginBytes> capture(CheckRegistry registry) {
    Map<String, Jar> jars = new LinkedHashMap<>();
    List<Problem> problems = new ArrayList<>();
    for (PluginJar jar : registry.pluginJars()) {
      String source = "plug-in " + jar.fileName();
      Optional<Path> file = registry.pluginJarFile(jar.fileName());
      if (file.isEmpty()) {
        problems.add(new Problem(OfeCode.PLUGIN_LOAD_FAILED, source, "the JAR file is unknown"));
        continue;
      }
      byte[] bytes;
      try {
        bytes = Files.readAllBytes(file.get());
      } catch (IOException e) {
        problems.add(new Problem(OfeCode.PLUGIN_LOAD_FAILED, source, "the JAR cannot be read"));
        continue;
      }
      String sha256 = sha256(bytes);
      if (!sha256.equals(jar.sha256().value())) {
        problems.add(
            new Problem(
                OfeCode.PLUGIN_LOAD_FAILED,
                source,
                "the JAR changed while the runner started; start the runner again"));
        continue;
      }
      jars.put(jar.fileName(), new Jar(jar.fileName(), sha256, bytes));
    }
    return problems.isEmpty() ? Checked.ok(new PluginBytes(jars)) : Checked.failed(problems);
  }

  /**
   * The registered JARs' file names.
   *
   * @return the file names
   */
  public List<String> fileNames() {
    return List.copyOf(jars.keySet());
  }

  /**
   * Writes a JAR into a worker's private directory and describes it for the worker's startup.
   *
   * @param fileName the JAR's file name
   * @param home the worker's private directory
   * @return {@code fileName}, {@code path} and {@code sha256}
   * @throws IOException if the JAR is unknown or cannot be written
   */
  JsonObject writeJar(String fileName, Path home) throws IOException {
    Jar jar = jars.get(fileName);
    if (jar == null) {
      throw new IOException("no registered JAR " + fileName);
    }
    Path file = home.resolve("plugin.jar");
    Files.write(file, jar.bytes(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("fileName", new JsonString(jar.fileName()));
    m.put("path", new JsonString(file.toAbsolutePath().toString()));
    m.put("sha256", new JsonString(jar.sha256()));
    return new JsonObject(m);
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is missing from the JDK", e);
    }
  }
}
