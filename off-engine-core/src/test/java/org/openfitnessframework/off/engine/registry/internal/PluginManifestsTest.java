package org.openfitnessframework.off.engine.registry.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.registry.PluginManifestFormat;

/** PROJ-19 AC-2, AC-3, EC-1, EC-2, EC-10: the manifest is read as data, strictly and bounded. */
class PluginManifestsTest {

  @TempDir Path dir;

  static final String HEX = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

  static String manifest(String path, String plugin) {
    return "{\"format\":\""
        + PluginManifestFormat.ID
        + "\",\"checks\":[{\"id\":\"https://example.org/checks/a\",\"version\":\"1.0.0\","
        + "\"definitions\":[{\"definition\":{\"id\":\"https://defs.example.org/a\","
        + "\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + HEX
        + "\"}},\"path\":\""
        + path
        + "\",\"definitionPlugin\":"
        + plugin
        + "}]}]}";
  }

  private Path zip(String name, Map<String, byte[]> entries) throws IOException {
    Path file = dir.resolve(name);
    try (OutputStream out = Files.newOutputStream(file);
        ZipOutputStream zip = new ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> e : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(e.getKey()));
        zip.write(e.getValue());
        zip.closeEntry();
      }
    }
    return file;
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static List<String> problems(String json) {
    List<String> problems = new ArrayList<>();
    PluginManifests.parse(utf8(json), problems);
    return problems;
  }

  @Test
  void readsAValidManifest() throws IOException {
    Path jar = zip("a.jar", Map.of(PluginManifestFormat.ENTRY, utf8(manifest("d/a.json", "true"))));
    PluginManifests.Read read = PluginManifests.read(jar, "a.jar");
    assertThat(read.problems()).isEmpty();
    assertThat(read.sha256()).isEqualTo(PluginManifests.sha256(jar));
    assertThat(read.entries()).hasSize(1);
    PluginManifests.Entry entry = read.entries().get(0);
    assertThat(entry.id()).isEqualTo("https://example.org/checks/a");
    assertThat(entry.version()).isEqualTo("1.0.0");
    assertThat(entry.definitions().get(0).path()).isEqualTo("d/a.json");
    assertThat(entry.definitions().get(0).definitionPlugin()).isTrue();
  }

  @Test
  void aJarWithoutManifestIsInvalid() throws IOException {
    Path jar = zip("none.jar", Map.of("META-INF/MANIFEST.MF", utf8("Manifest-Version: 1.0\n")));
    PluginManifests.Read read = PluginManifests.read(jar, "none.jar");
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID);
          assertThat(p.source()).isEqualTo("plug-in none.jar");
          assertThat(p.message()).contains(PluginManifestFormat.ENTRY);
        });
  }

  @Test
  void aFileThatIsNoZipIsInvalid() throws IOException {
    Path jar = dir.resolve("broken.jar");
    Files.writeString(jar, "this is not a zip file");
    PluginManifests.Read read = PluginManifests.read(jar, "broken.jar");
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID);
          assertThat(p.message()).contains("not a readable JAR");
        });
  }

  @Test
  void aMissingFileIsInvalid() {
    PluginManifests.Read read = PluginManifests.read(dir.resolve("gone.jar"), "gone.jar");
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID);
          assertThat(read.sha256()).isNull();
        });
  }

  @Test
  void anOversizedManifestIsInvalidAndReadingStopsAtTheLimit() throws IOException {
    // highly compressible: a small zip whose entry inflates beyond the limit (EC-1)
    byte[] big = new byte[PluginManifestFormat.MAX_BYTES + 10];
    java.util.Arrays.fill(big, (byte) ' ');
    Path jar = zip("big.jar", Map.of(PluginManifestFormat.ENTRY, big));
    assertThat(Files.size(jar)).isLessThan(64 * 1024);
    PluginManifests.Read read = PluginManifests.read(jar, "big.jar");
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID);
          assertThat(p.message()).contains("larger than");
        });
  }

  @Test
  void onlyTheTopLevelEntryCounts() throws IOException {
    // EC-10: a multi-release variant or a nested JAR never counts
    Path inner = zip("inner.jar", Map.of(PluginManifestFormat.ENTRY, utf8(manifest("a", "false"))));
    Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put("META-INF/versions/21/" + PluginManifestFormat.ENTRY, utf8(manifest("a", "false")));
    entries.put("lib/inner.jar", Files.readAllBytes(inner));
    Path jar = zip("outer.jar", entries);
    assertThat(PluginManifests.read(jar, "outer.jar").problems())
        .singleElement()
        .satisfies(p -> assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID));
  }

  @Test
  void aDirectoryEntryIsNoManifest() throws IOException {
    Path jar = zip("dir.jar", Map.of(PluginManifestFormat.ENTRY + "/", new byte[0]));
    assertThat(PluginManifests.read(jar, "dir.jar").problems()).hasSize(1);
  }

  @Test
  void aManifestPathNamingADirectoryEntryIsInvalid() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put(PluginManifestFormat.ENTRY, utf8(manifest("canary", "false")));
    entries.put("canary/", new byte[0]);
    Path jar = zip("dirpath.jar", entries);
    PluginManifests.Read read = PluginManifests.read(jar, "dirpath.jar");
    assertThat(read.entries()).isEmpty();
    assertThat(read.problems())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.code()).isEqualTo(OfeCode.PLUGIN_MANIFEST_INVALID);
          assertThat(p.source()).isEqualTo("plug-in dirpath.jar");
          assertThat(p.message()).contains("/checks/0/definitions/0/path").contains("directory");
        });
  }

  @Test
  void aManifestPathNamingAFileNextToADirectoryOfTheSameNameIsValid() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put(PluginManifestFormat.ENTRY, utf8(manifest("canary", "false")));
    entries.put("canary", utf8("{}"));
    entries.put("canary/", new byte[0]);
    Path jar = zip("both.jar", entries);
    assertThat(PluginManifests.read(jar, "both.jar").problems()).isEmpty();
  }

  @Test
  void definitionsAreOpenedByExactEntryOnly() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    entries.put("d/a.json", utf8("{}"));
    entries.put("dir/", new byte[0]);
    Path jar = zip("open.jar", entries);
    try (InputStream in = java.util.Objects.requireNonNull(PluginManifests.open(jar, "d/a.json"))) {
      assertThat(in.readAllBytes()).isEqualTo(utf8("{}"));
    }
    assertThat(PluginManifests.open(jar, "dir")).isNull();
    assertThat(PluginManifests.open(jar, "dir/")).isNull();
    assertThat(PluginManifests.open(jar, "d/b.json")).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "a/b", ".hidden", "a..b", "ä/ö"})
  void validPaths(String path) {
    assertThat(PluginManifests.isValidPath(path)).isTrue();
    assertThat(problems(manifest(path, "false"))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "/a", "a/", "a//b", ".", "..", "a/./b", "a/../b", "./a", "a\\\\b"})
  void invalidPaths(String path) {
    // EC-2
    assertThat(problems(manifest(path, "false"))).isNotEmpty();
  }

  @Test
  void strictMembersAndTypes() {
    String ok = manifest("a", "false");
    assertThat(problems(ok)).isEmpty();
    assertThat(problems(ok.replace("\"checks\"", "\"extra\":1,\"checks\""))).isNotEmpty();
    assertThat(problems(ok.replace(PluginManifestFormat.ID, "https://x.example/v2"))).isNotEmpty();
    assertThat(problems(ok.replace("\"definitionPlugin\":false", "\"definitionPlugin\":\"no\"")))
        .isNotEmpty();
    assertThat(problems(ok.replace("\"definitionPlugin\":false", "\"plugin\":false"))).isNotEmpty();
    assertThat(problems(ok.replace("\"version\":\"1.0.0\"", "\"version\":\"  \""))).isNotEmpty();
    assertThat(problems(ok.replace("https://example.org/checks/a", "relative"))).isNotEmpty();
    assertThat(problems(ok.replace("sha-256", "sha-1"))).isNotEmpty();
    assertThat(problems(ok.replace(HEX, "ABC"))).isNotEmpty();
    assertThat(problems("{\"format\":\"" + PluginManifestFormat.ID + "\",\"checks\":[]}"))
        .isNotEmpty();
    assertThat(problems("[]")).isNotEmpty();
    assertThat(problems("{not json")).isNotEmpty();
    assertThat(problems("{\"format\":\"" + PluginManifestFormat.ID + "\"}")).isNotEmpty();
  }

  @Test
  void aDefinitionListedTwiceInOneCheckIsInvalid() {
    String def =
        "{\"definition\":{\"id\":\"https://defs.example.org/a\",\"digest\":{\"algorithm\":"
            + "\"sha-256\",\"value\":\""
            + HEX
            + "\"}},\"path\":\"a\",\"definitionPlugin\":false}";
    String json =
        "{\"format\":\""
            + PluginManifestFormat.ID
            + "\",\"checks\":[{\"id\":\"https://example.org/checks/a\",\"version\":\"1\","
            + "\"definitions\":["
            + def
            + ","
            + def
            + "]}]}";
    assertThat(problems(json)).anySatisfy(p -> assertThat(p).contains("listed twice"));
  }
}
