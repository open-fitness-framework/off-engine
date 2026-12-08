package org.openfitnessframework.off.engine.registry.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * Lists the JARs of a plug-in directory and loads their checks through {@link ServiceLoader} (only
 * with {@code LOAD_CLASSES}, PROJ-19).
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
   * Lists the {@code *.jar} files directly in a plug-in directory, ordered by file name.
   *
   * @param directory the plug-in directory
   * @param problems receives a problem if the directory is missing or cannot be listed
   * @return the JARs by file name
   */
  public static SortedMap<String, Path> list(Path directory, List<Problem> problems) {
    String source = "plug-in directory " + directory;
    TreeMap<String, Path> jars = new TreeMap<>();
    if (!Files.isDirectory(directory)) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "the configured plug-in directory does not exist or is not a directory"));
      return jars;
    }
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.jar")) {
      for (Path entry : entries) {
        if (Files.isRegularFile(entry)) {
          jars.put(String.valueOf(entry.getFileName()), entry);
        }
      }
    } catch (IOException e) {
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED, source, "the plug-in directory cannot be listed"));
      jars.clear();
    }
    return jars;
  }

  /**
   * Loads the checks of one JAR through {@link ServiceLoader}: the JAR gets its own class loader
   * whose parent is the engine's class loader; only providers whose class comes from that JAR
   * count. This runs plug-in code (static initialisers and constructors).
   *
   * @param name the JAR's file name
   * @param jar the JAR
   * @param parent the class loader with the engine and the SPI
   * @param problems receives every problem
   * @return the checks in service file order, or {@code null} after a problem
   */
  public static @Nullable List<Check> loadClasses(
      String name, Path jar, ClassLoader parent, List<Problem> problems) {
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
      return null;
    }
    if (!noDuplicates(source, listed, problems)) {
      return null;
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
      return null;
    }
    List<Check> fromJar = loadWith(name, loader, problems);
    if (fromJar == null || fromJar.isEmpty()) {
      close(loader);
    }
    return fromJar;
  }

  /**
   * Loads the checks of one JAR whose classes come from a given class loader (a check worker loads
   * them from the JAR bytes in memory, PROJ-20): the same checks and problems as {@link
   * #loadClasses(String, Path, ClassLoader, List)}. This runs plug-in code.
   *
   * @param name the JAR's file name
   * @param listed the provider class names of the JAR's service file, in file order
   * @param loader the class loader of the JAR
   * @param problems receives every problem
   * @return the checks in service file order, or {@code null} after a problem
   */
  public static @Nullable List<Check> loadClasses(
      String name, List<String> listed, ClassLoader loader, List<Problem> problems) {
    if (!noDuplicates("plug-in " + name, listed, problems)) {
      return null;
    }
    return loadWith(name, loader, problems);
  }

  private static boolean noDuplicates(String source, List<String> listed, List<Problem> problems) {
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
    return !duplicate;
  }

  private static @Nullable List<Check> loadWith(
      String name, ClassLoader loader, List<Problem> problems) {
    String source = "plug-in " + name;
    List<Check> fromJar = new ArrayList<>();
    try {
      for (ServiceLoader.Provider<Check> provider :
          ServiceLoader.load(Check.class, loader).stream().toList()) {
        if (!loader.equals(provider.type().getClassLoader())) {
          continue; // a provider of the engine's own class path, not of this JAR
        }
        fromJar.add(provider.get());
      }
    } catch (ServiceConfigurationError | LinkageError | RuntimeException e) {
      // ServiceConfigurationError, NoClassDefFoundError, exceptions of a provider's constructor
      problems.add(
          new Problem(
              OfeCode.PLUGIN_LOAD_FAILED,
              source,
              "a check of the JAR cannot be loaded (" + e.getClass().getSimpleName() + ")"));
      return null;
    }
    return fromJar;
  }

  /** The provider class names of the JAR's service file, in file order, comments removed. */
  static List<String> listedProviders(Path jar) throws IOException {
    try (JarFile file = new JarFile(jar.toFile())) {
      ZipEntry entry = file.getEntry(SERVICE_FILE);
      if (entry == null) {
        return new ArrayList<>();
      }
      return listedProviders(file.getInputStream(entry));
    }
  }

  /**
   * The provider class names of a service file, in file order, comments removed.
   *
   * @param serviceFile the service file's content (closed afterwards)
   * @return the class names
   * @throws IOException if it cannot be read
   */
  public static List<String> listedProviders(InputStream serviceFile) throws IOException {
    List<String> providers = new ArrayList<>();
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(serviceFile, StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        int comment = line.indexOf('#');
        String name = (comment >= 0 ? line.substring(0, comment) : line).strip();
        if (!name.isEmpty()) {
          providers.add(name);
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
