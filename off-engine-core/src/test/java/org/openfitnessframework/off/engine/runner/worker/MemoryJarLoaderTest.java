package org.openfitnessframework.off.engine.runner.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;
import org.openfitnessframework.off.engine.testchecks.TestJars;

/** PROJ-20 AC-4: a plug-in's classes and resources come from the verified bytes in memory. */
class MemoryJarLoaderTest {

  @TempDir Path temp;

  @Test
  void classesAndResourcesComeFromTheBytes() throws Exception {
    Path jar =
        TestJars.pluginJar(
            temp,
            "m.jar",
            List.of("org.example.m.MCheck"),
            new TestJars.PluginCheck(
                "org.example.m.MCheck",
                "https://example.org/checks/m",
                TestDefinitions.test("https://example.org/m")));
    byte[] bytes = Files.readAllBytes(jar);
    Files.delete(jar); // nothing is read from disk any more
    MemoryJarLoader loader =
        MemoryJarLoader.of("m.jar", bytes, MemoryJarLoaderTest.class.getClassLoader());

    Class<?> type = loader.loadClass("org.example.m.MCheck");
    assertThat(type.getClassLoader()).isSameAs(loader);
    assertThat(type.getPackage().getName()).isEqualTo("org.example.m");
    assertThat(type.getProtectionDomain().getCodeSource().getLocation().toString())
        .endsWith("m.jar");
    assertThatThrownBy(() -> loader.loadClass("org.example.m.Missing"))
        .isInstanceOf(ClassNotFoundException.class);

    String service = "META-INF/services/org.openfitnessframework.off.engine.spi.Check";
    assertThat(loader.entry(service)).isNotNull();
    URL url = loader.getResource(service);
    assertThat(url).isNotNull();
    try (InputStream in = url.openStream()) {
      assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
          .contains("org.example.m.MCheck");
    }
    assertThat(url.openConnection().getContentLengthLong()).isPositive();
    assertThat(Collections.list(loader.findResources(service))).hasSize(1);
    assertThat(loader.findResource("missing.txt")).isNull();
    assertThat(Collections.list(loader.findResources("missing.txt"))).isEmpty();
  }

  @Test
  void bytesThatAreNotAJarHaveNoEntries() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (JarOutputStream jar = new JarOutputStream(out)) {
      jar.putNextEntry(new JarEntry("dir/"));
      jar.closeEntry();
      jar.putNextEntry(new JarEntry("dir/a.txt"));
      jar.write("a".getBytes(StandardCharsets.UTF_8));
      jar.closeEntry();
    }
    MemoryJarLoader loader =
        MemoryJarLoader.of("d.jar", out.toByteArray(), ClassLoader.getSystemClassLoader());
    assertThat(loader.entry("dir/")).isNull();
    assertThat(loader.entry("dir/a.txt")).isNotNull();
    assertThat(
            MemoryJarLoader.of(
                    "x.jar",
                    "no jar".getBytes(StandardCharsets.UTF_8),
                    ClassLoader.getSystemClassLoader())
                .entry("a"))
        .isNull();
  }
}
