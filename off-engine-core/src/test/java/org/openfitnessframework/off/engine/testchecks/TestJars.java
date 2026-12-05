package org.openfitnessframework.off.engine.testchecks;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.ArtifactRef;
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
      put(
          jar,
          "META-INF/services/" + Check.class.getName(),
          (String.join("\n", serviceLines) + "\n").getBytes(StandardCharsets.UTF_8));
    }
    return directory.resolve(jarName);
  }

  private static String resource(PluginCheck check) {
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
