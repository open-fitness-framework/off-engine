package org.openfitnessframework.off.engine.registry.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * Loads checks from the JARs of a plug-in directory through {@link ServiceLoader}.
 *
 * <p>Every {@code *.jar} file directly in the directory gets its own class loader whose parent is
 * the engine's class loader; only providers whose class comes from that JAR count. The JAR's
 * service file is also read directly, because {@link ServiceLoader} silently ignores a provider
 * listed twice. A JAR that cannot be read or whose providers fail to load is reported with {@link
 * OfeCode#PLUGIN_LOAD_FAILED}; a provider listed twice with {@link OfeCode#DUPLICATE_CHECK}.
 */
public final class PluginJars {

  /** The service file of the check SPI inside a JAR. */
  public static final String SERVICE_FILE = "META-INF/services/" + Check.class.getName();

  private PluginJars() {}

  /**
   * One check loaded from a plug-in JAR.
   *
   * @param check the check
   * @param jarFileName the file name of its JAR
   */
  public record Loaded(Check check, String jarFileName) {}

  /**
   * The result of loading a plug-in directory.
   *
   * @param checks the loaded checks, JARs ordered by file name, inside a JAR in service file order
   * @param problems all problems; when not empty, the engine must not start
   */
  public record Result(List<Loaded> checks, List<Problem> problems) {

    /** Copies the lists. */
    public Result {
      checks = List.copyOf(checks);
      problems = List.copyOf(problems);
    }
  }

  /**
   * Loads every check from the JARs of a directory.
   *
   * @param directory the plug-in directory
   * @param parent the class loader with the engine and the SPI
   * @return the checks and the problems
   */
  public static Result load(Path directory, ClassLoader parent) {
    String source = "plug-in directory " + directory;
    if (!Files.isDirectory(directory)) {
      return new Result(
          List.of(),
          List.of(
              new Problem(
                  OfeCode.PLUGIN_LOAD_FAILED,
                  source,
                  "the configured plug-in directory does not exist or is not a directory")));
    }
    TreeMap<String, Path> jars = new TreeMap<>();
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.jar")) {
      for (Path entry : entries) {
        if (Files.isRegularFile(entry)) {
          jars.put(String.valueOf(entry.getFileName()), entry);
        }
      }
    } catch (IOException e) {
      return new Result(
          List.of(),
          List.of(
              new Problem(
                  OfeCode.PLUGIN_LOAD_FAILED, source, "the plug-in directory cannot be listed")));
    }
    List<Loaded> checks = new ArrayList<>();
    List<Problem> problems = new ArrayList<>();
    jars.forEach((name, jar) -> loadJar(name, jar, parent, checks, problems));
    return new Result(checks, problems);
  }

  private static void loadJar(
      String name, Path jar, ClassLoader parent, List<Loaded> checks, List<Problem> problems) {
    String source = "plug-in " + name;
    List<String> listed;
    try {
      listed = listedProviders(jar);
    } catch (IOException | RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "the JAR cannot be read (" + e.getClass().getSimpleName() + ")"));
      return;
    }
    Set<String> seen = new HashSet<>();
    boolean duplicate = false;
    for (String provider : listed) {
      if (!seen.add(provider)) {
        duplicate = true;
        problems.add(
            new Problem(
                OfeCode.DUPLICATE_CHECK,
                source,
                "the check " + provider + " is listed more than once in " + SERVICE_FILE));
      }
    }
    if (duplicate) {
      return;
    }
    URLClassLoader loader;
    try {
      loader = new URLClassLoader("ofe-plugin-" + name, new URL[] {jar.toUri().toURL()}, parent);
    } catch (IOException | RuntimeException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "the JAR cannot be opened (" + e.getClass().getSimpleName() + ")"));
      return;
    }
    List<Loaded> fromJar = new ArrayList<>();
    try {
      for (ServiceLoader.Provider<Check> provider :
          ServiceLoader.load(Check.class, loader).stream().toList()) {
        if (!loader.equals(provider.type().getClassLoader())) {
          continue; // a provider of the engine's own class path, not of this JAR
        }
        fromJar.add(new Loaded(provider.get(), name));
      }
    } catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
      // ServiceConfigurationError, NoClassDefFoundError, exceptions of a provider's constructor
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "a check of the JAR cannot be loaded (" + e.getClass().getSimpleName() + ")"));
      close(loader);
      return;
    }
    if (fromJar.isEmpty()) {
      close(loader);
    }
    checks.addAll(fromJar);
  }

  /** The provider class names of the JAR's service file, in file order, comments removed. */
  static List<String> listedProviders(Path jar) throws IOException {
    List<String> providers = new ArrayList<>();
    try (JarFile file = new JarFile(jar.toFile())) {
      ZipEntry entry = file.getEntry(SERVICE_FILE);
      if (entry == null) {
        return providers;
      }
      try (BufferedReader reader =
          new BufferedReader(
              new InputStreamReader(file.getInputStream(entry), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          int comment = line.indexOf('#');
          String name = (comment >= 0 ? line.substring(0, comment) : line).strip();
          if (!name.isEmpty()) {
            providers.add(name);
          }
        }
      }
    }
    return providers;
  }

  private static void close(URLClassLoader loader) {
    try {
      loader.close();
    } catch (IOException e) {
      // nothing was loaded from it; the loader is dropped either way
    }
  }
}
