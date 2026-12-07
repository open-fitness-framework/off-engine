package org.openfitnessframework.off.engine.testchecks;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;
import org.openfitnessframework.off.engine.spi.Check;

/**
 * Builds plug-in JARs at test time: the check source is generated and compiled here, so its class
 * is never on the test class path and comes only from the JAR.
 */
public final class TestJars {

  private TestJars() {}

  /** One check in a generated plug-in JAR; it passes and writes the evidence file check.log. */
  public record PluginCheck(String className, String checkId, TestDefinitions.Definition d) {}

  /**
   * Builds a plug-in JAR.
   *
   * @param directory where to write the JAR
   * @param jarName the JAR file name
   * @param serviceLines the lines of the service file (class names, possibly twice or missing)
   * @param checks the checks to compile into the JAR
   * @return the JAR
   */
  public static Path pluginJar(
      Path directory, String jarName, List<String> serviceLines, PluginCheck... checks)
      throws IOException {
    return pluginJar(directory, jarName, serviceLines, manifestOf(checks), checks);
  }

  /**
   * The plug-in manifest that matches the checks exactly (no {@code DefinitionPlugin}s), or {@code
   * null} when there are no checks (a manifest needs at least one).
   *
   * @param checks the checks
   * @return the manifest bytes, or {@code null}
   */
  public static byte @Nullable [] manifestOf(PluginCheck... checks) {
    if (checks.length == 0) {
      return null;
    }
    List<TestManifests.Entry> entries = new ArrayList<>();
    for (PluginCheck check : checks) {
      entries.add(
          new TestManifests.Entry(
              check.checkId(),
              "2.0.0",
              List.of(new TestManifests.Def(check.d().ref(), resource(check), false))));
    }
    return TestManifests.manifest(entries);
  }

  /**
   * Builds a plug-in JAR with the given plug-in manifest.
   *
   * @param directory where to write the JAR
   * @param jarName the JAR file name
   * @param serviceLines the lines of the service file (class names, possibly twice or missing)
   * @param manifest the bytes of {@code META-INF/ofe/plugin-manifest.json}, or {@code null} for a
   *     JAR without a manifest
   * @param checks the checks to compile into the JAR
   * @return the JAR
   */
  public static Path pluginJar(
      Path directory,
      String jarName,
      List<String> serviceLines,
      byte @Nullable [] manifest,
      PluginCheck... checks)
      throws IOException {
    Path work = Files.createTempDirectory(directory.getParent(), "jar-src");
    Path src = work.resolve("src");
    Path classes = work.resolve("classes");
    Files.createDirectories(classes);
    List<String> sources = new ArrayList<>();
    for (PluginCheck check : checks) {
      int dot = check.className().lastIndexOf('.');
      String pkg = check.className().substring(0, dot);
      String simple = check.className().substring(dot + 1);
      Path file = src.resolve(pkg.replace('.', '/')).resolve(simple + ".java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, source(pkg, simple, check));
      sources.add(file.toString());
    }
    if (!sources.isEmpty()) {
      compile(sources, classes);
    }
    try (OutputStream out = Files.newOutputStream(directory.resolve(jarName));
        JarOutputStream jar = new JarOutputStream(out)) {
      try (Stream<Path> files = Files.walk(classes)) {
        for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
          put(
              jar,
              classes.relativize(file).toString().replace('\\', '/'),
              Files.readAllBytes(file));
        }
      }
      for (PluginCheck check : checks) {
        put(jar, resource(check), check.d().bytes());
      }
      if (manifest != null) {
        put(jar, PluginManifestFormat.ENTRY, manifest);
      }
      put(
          jar,
          "META-INF/services/" + Check.class.getName(),
          (String.join("\n", serviceLines) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    return directory.resolve(jarName);
  }

  /**
   * Builds a JAR from Java sources compiled now, resources, a service file and an optional plug-in
   * manifest.
   *
   * @param directory where to write the JAR
   * @param jarName the JAR file name
   * @param sources the sources by fully qualified class name
   * @param resources further entries by name
   * @param serviceLines the lines of the check service file
   * @param manifest the plug-in manifest, or {@code null} for none
   * @return the JAR
   */
  public static Path jar(
      Path directory,
      String jarName,
      Map<String, String> sources,
      Map<String, byte[]> resources,
      List<String> serviceLines,
      byte @Nullable [] manifest)
      throws IOException {
    Files.createDirectories(directory);
    Path work = Files.createTempDirectory(directory.toAbsolutePath().getParent(), "jar-src");
    Path src = work.resolve("src");
    Path classes = work.resolve("classes");
    Files.createDirectories(classes);
    List<String> files = new ArrayList<>();
    for (Map.Entry<String, String> source : sources.entrySet()) {
      Path file = src.resolve(source.getKey().replace('.', '/') + ".java");
      Files.createDirectories(file.getParent());
      Files.writeString(file, source.getValue());
      files.add(file.toString());
    }
    if (!files.isEmpty()) {
      compile(files, classes);
    }
    Path jarFile = directory.resolve(jarName);
    try (OutputStream out = Files.newOutputStream(jarFile);
        JarOutputStream jar = new JarOutputStream(out)) {
      try (Stream<Path> walk = Files.walk(classes)) {
        for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
          put(
              jar,
              classes.relativize(file).toString().replace('\\', '/'),
              Files.readAllBytes(file));
        }
      }
      for (Map.Entry<String, byte[]> resource : new java.util.TreeMap<>(resources).entrySet()) {
        put(jar, resource.getKey(), resource.getValue());
      }
      if (manifest != null) {
        put(jar, PluginManifestFormat.ENTRY, manifest);
      }
      put(
          jar,
          "META-INF/services/" + Check.class.getName(),
          (String.join("\n", serviceLines) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    return jarFile;
  }

  /**
   * The source of a passing test check whose every method first calls {@code mark("<method>")}.
   *
   * @param className the fully qualified class name
   * @param checkId the check id
   * @param version the version
   * @param ref the definition it implements
   * @param resource the entry of its definition document (what {@code openDefinition} opens)
   * @param pluginBody the body of its {@code DefinitionPlugin}'s {@code checkRecord} (parameters
   *     {@code record}, {@code definition}, {@code context}; returns a {@code List<Violation>}), or
   *     {@code null} for none
   * @param markBody the body of {@code static void mark(String what)}
   * @return the source
   */
  public static String checkSource(
      String className,
      String checkId,
      String version,
      ArtifactRef ref,
      String resource,
      @Nullable String pluginBody,
      String markBody) {
    int dot = className.lastIndexOf('.');
    String pkg = className.substring(0, dot);
    String simple = className.substring(dot + 1);
    String refCode =
        "new ArtifactRef(\""
            + ref.id()
            + "\", new Digest(\"sha-256\", \""
            + ref.digest().value()
            + "\"))";
    StringBuilder b = new StringBuilder();
    b.append("package ").append(pkg).append(";\n");
    b.append("import java.util.*;\n");
    b.append("import org.openfitnessframework.off.core.*;\n");
    b.append("import org.openfitnessframework.off.core.definition.*;\n");
    b.append("import org.openfitnessframework.off.core.model.*;\n");
    b.append("import org.openfitnessframework.off.engine.spi.*;\n");
    b.append("public class ").append(simple).append(" implements Check {\n");
    b.append("  static final ArtifactRef REF = ").append(refCode).append(";\n");
    b.append("  static { mark(\"static\"); }\n");
    b.append("  public ").append(simple).append("() { mark(\"constructor\"); }\n");
    b.append("  static void mark(String what) {\n").append(markBody).append("\n  }\n");
    b.append("  public String id() { mark(\"id\"); return \"").append(checkId).append("\"; }\n");
    b.append("  public String version() { mark(\"version\"); return \"")
        .append(version)
        .append("\"; }\n");
    b.append("  public Set<ArtifactRef> definitions() { mark(\"definitions\");")
        .append(" return Set.of(REF); }\n");
    b.append("  public java.io.InputStream openDefinition(ArtifactRef r) {\n")
        .append("    mark(\"openDefinition\");\n")
        .append("    return getClass().getClassLoader().getResourceAsStream(\"")
        .append(resource)
        .append("\");\n  }\n");
    b.append("  public Optional<DefinitionPlugin> definitionPlugin(ArtifactRef r) {\n")
        .append("    mark(\"definitionPlugin\");\n");
    if (pluginBody == null) {
      b.append("    return Optional.empty();\n");
    } else {
      b.append("    return Optional.of(new DefinitionPlugin() {\n")
          .append("      public ArtifactRef definition() { return REF; }\n")
          .append("      public List<Violation> checkRecord(AssertionRecord record,")
          .append(" AssertionDefinition definition, ReportContext context) {\n")
          .append("        mark(\"checkRecord\");\n")
          .append(pluginBody)
          .append("\n      }\n    });\n");
    }
    b.append("  }\n");
    b.append("  public CheckResult execute(CheckContext c) {\n")
        .append("    mark(\"execute\");\n")
        .append("    return CheckResult.test(Outcome.PASSED);\n  }\n");
    b.append("}\n");
    return b.toString();
  }

  /**
   * The entry of a check's definition document inside its JAR.
   *
   * @param check the check
   * @return the entry name
   */
  public static String resource(PluginCheck check) {
    return "definitions/" + check.className().replace('.', '-') + ".json";
  }

  private static void put(JarOutputStream jar, String name, byte[] bytes) throws IOException {
    jar.putNextEntry(new JarEntry(name));
    jar.write(bytes);
    jar.closeEntry();
  }

  private static String source(String pkg, String simple, PluginCheck check) {
    ArtifactRef ref = check.d().ref();
    return "package "
        + pkg
        + ";\n"
        + "import org.openfitnessframework.off.core.model.*;\n"
        + "import org.openfitnessframework.off.engine.spi.*;\n"
        + "public class "
        + simple
        + " implements Check {\n"
        + "  public String id() { return \""
        + check.checkId()
        + "\"; }\n"
        + "  public String version() { return \"2.0.0\"; }\n"
        + "  public java.util.Set<ArtifactRef> definitions() {\n"
        + "    return java.util.Set.of(new ArtifactRef(\""
        + ref.id()
        + "\", new Digest(\"sha-256\", \""
        + ref.digest().value()
        + "\")));\n"
        + "  }\n"
        + "  public java.io.InputStream openDefinition(ArtifactRef r) {\n"
        + "    return getClass().getClassLoader().getResourceAsStream(\""
        + resource(check)
        + "\");\n"
        + "  }\n"
        + "  public CheckResult execute(CheckContext c) throws java.io.IOException {\n"
        + "    java.nio.file.Files.writeString(c.outputDirectory().resolve(\"check.log\"),"
        + " \"checked\");\n"
        + "    return CheckResult.test(Outcome.PASSED).withEvidence(java.util.List.of(\n"
        + "        new EvidenceFile(\"check.log\", \"text/plain\", EvidenceRole.LOG, \"log\")));\n"
        + "  }\n"
        + "}\n";
  }

  private static void compile(List<String> sources, Path classes) {
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    List<String> args = new ArrayList<>();
    args.add("-proc:none");
    args.add("-classpath");
    args.add(
        String.join(
            java.io.File.pathSeparator,
            location(Check.class),
            location(ArtifactRef.class),
            location(Nullable.class)));
    args.add("-d");
    args.add(classes.toString());
    args.addAll(sources);
    int status = compiler.run(null, null, null, args.toArray(String[]::new));
    if (status != 0) {
      throw new IllegalStateException("compiling the test plug-in failed");
    }
  }

  private static String location(Class<?> type) {
    try {
      return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }
}
