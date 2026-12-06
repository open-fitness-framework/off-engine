package org.openfitnessframework.off.engine.download.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.concat;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.gzip;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.head;
import static org.openfitnessframework.off.engine.download.TestHttpsServer.response;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.binding.internal.ManifestEntry;
import org.openfitnessframework.off.engine.download.Allowlist;
import org.openfitnessframework.off.engine.download.DownloadSettings;
import org.openfitnessframework.off.engine.download.HostResolver;
import org.openfitnessframework.off.engine.download.TestHttpsServer;
import org.openfitnessframework.off.engine.download.TestTls;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.Downloaded;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.FileTask;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader.UrlRef;

/** Downloads of one order: AC-14, AC-15, AC-17, AC-20 (early stop), AC-22, EC-1, EC-3. */
class SnapshotDownloaderTest {

  @TempDir Path job;
  private TestHttpsServer server;

  @BeforeEach
  void start() throws IOException {
    server = new TestHttpsServer();
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
  }

  private static DownloadSettings settings(long maxFile, long maxOrder, int parallelism) {
    return new DownloadSettings(
        Allowlist.of(List.of("localhost")),
        List.of(TestTls.get().ca()),
        maxFile,
        maxOrder,
        Duration.ofSeconds(5),
        Duration.ofSeconds(10),
        Duration.ofMinutes(2),
        parallelism,
        HostResolver.SYSTEM);
  }

  private static SnapshotDownloader downloader(DownloadSettings settings) {
    return new SnapshotDownloader(
        settings,
        new HttpsFetcher(
            settings, HttpsFetcher.PLAIN, d -> {}, Duration.ofMillis(1), Clock.systemUTC()));
  }

  private SnapshotDownloader.Session session(DownloadSettings settings) throws IOException {
    return downloader(settings).open(job);
  }

  private static ManifestEntry entry(String path, byte[] bytes) {
    return new ManifestEntry(path, bytes.length, Digests.sha256(bytes));
  }

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream().map(v -> v.code() + "@" + v.location()).toList();
  }

  @Test
  void downloadsFilesInParallelUpToTheLimit() throws Exception {
    List<FileTask> tasks = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      byte[] body = ("file " + i).getBytes(UTF_8);
      server.route(
          "/f" + i,
          (r, out) -> {
            Thread.sleep(150);
            out.write(response(200, Map.of(), body));
          });
      tasks.add(
          new FileTask(
              "dir/f" + i + ".txt", server.url("/f" + i), entry("dir/f" + i + ".txt", body)));
    }
    EngineValidation<List<Downloaded>> result = session(settings(1000, 10_000, 3)).files(tasks);
    assertThat(result.isValid()).as(result.violations().toString()).isTrue();
    assertThat(result.value())
        .extracting(Downloaded::path)
        .containsExactly(tasks.stream().map(FileTask::path).toArray(String[]::new));
    assertThat(Files.readString(job.resolve("in/dir/f5.txt"))).isEqualTo("file 5");
    assertThat(server.maxActive()).isBetween(2, 3);
  }

  @Test
  void theSameUrlForTwoPathsIsDownloadedForEach() throws Exception {
    byte[] body = "same".getBytes(UTF_8);
    server.ok("/same", body);
    EngineValidation<List<Downloaded>> result =
        session(settings(1000, 10_000, 4))
            .files(
                List.of(
                    new FileTask("a.txt", server.url("/same"), entry("a.txt", body)),
                    new FileTask("b.txt", server.url("/same"), entry("b.txt", body))));
    assertThat(result.isValid()).isTrue();
    assertThat(server.count("/same")).isEqualTo(2);
  }

  @Test
  void expectedSizesAboveTheLimitsRejectBeforeDownloading() throws Exception {
    server.ok("/x", new byte[10]);
    ManifestEntry big = new ManifestEntry("big.bin", 2_000, Digests.sha256(new byte[0]));
    EngineValidation<List<Downloaded>> perFile =
        session(settings(1_000, 10_000, 4))
            .files(List.of(new FileTask("big.bin", server.url("/x"), big)));
    assertThat(codes(perFile)).containsExactly("DOWNLOAD_TOO_LARGE@big.bin");

    ManifestEntry half = new ManifestEntry("a", 600, Digests.sha256(new byte[0]));
    ManifestEntry other = new ManifestEntry("b", 600, Digests.sha256(new byte[0]));
    EngineValidation<List<Downloaded>> perOrder =
        session(settings(1_000, 1_000, 4))
            .files(
                List.of(
                    new FileTask("a", server.url("/x"), half),
                    new FileTask("b", server.url("/x"), other)));
    assertThat(codes(perOrder)).containsExactly("DOWNLOAD_TOO_LARGE@");
    assertThat(perOrder.violations().get(0).message()).contains("limit of 1000 bytes per order");
    assertThat(server.requests()).isEmpty();
  }

  @Test
  void expectedSizesAboveTheFreeSpaceRejectBeforeDownloading() throws Exception {
    server.ok("/x", new byte[10]);
    long huge = 1L << 52; // 4 PiB, more than any test volume
    ManifestEntry entry = new ManifestEntry("huge.bin", huge, Digests.sha256(new byte[0]));
    EngineValidation<List<Downloaded>> result =
        session(settings(Long.MAX_VALUE, Long.MAX_VALUE, 4))
            .files(List.of(new FileTask("huge.bin", server.url("/x"), entry)));
    assertThat(codes(result)).containsExactly("DOWNLOAD_TOO_LARGE@");
    assertThat(result.violations().get(0).message()).contains("free space of the job volume");
    assertThat(server.requests()).isEmpty();
  }

  @Test
  void announcedSizesAboveTheLimitsStopBeforeTheBody() throws Exception {
    server.route(
        "/announced",
        (r, out) -> {
          out.write(head(200, Map.of("Content-Length", "5000")));
          out.write(new byte[100]);
        });
    EngineValidation<Downloaded> result =
        session(settings(1_000, 10_000, 4)).content(server.url("/announced"));
    assertThat(codes(result)).containsExactly("DOWNLOAD_TOO_LARGE@");
    assertThat(result.violations().get(0).message()).contains("announced size of 5000 bytes");

    server.route(
        "/six",
        (r, out) -> {
          out.write(head(200, Map.of("Content-Length", "600")));
          out.write(new byte[600]);
        });
    EngineValidation<List<Downloaded>> order =
        session(settings(1_000, 1_000, 1))
            .files(
                List.of(
                    new FileTask("a", server.url("/six"), null),
                    new FileTask("b", server.url("/six"), null)));
    assertThat(codes(order)).containsExactly("DOWNLOAD_TOO_LARGE@b");
    assertThat(order.violations().get(0).message()).contains("announced sizes exceed the limit");
  }

  @Test
  void limitsApplyWhileStreamingWithoutContentLength() throws Exception {
    server.route(
        "/stream",
        (r, out) -> {
          out.write(head(200, Map.of()));
          out.write(new byte[3_000]);
        });
    EngineValidation<Downloaded> perFile =
        session(settings(1_000, 10_000, 4)).content(server.url("/stream"));
    assertThat(codes(perFile)).containsExactly("DOWNLOAD_TOO_LARGE@");
    assertThat(perFile.violations().get(0).message()).contains("limit of 1000 bytes per file");

    // decoded bytes count: a small gzip body that inflates beyond the limit
    byte[] bomb = gzip(new byte[50_000]);
    server.route(
        "/bomb", (r, out) -> out.write(response(200, Map.of("Content-Encoding", "gzip"), bomb)));
    assertThat(codes(session(settings(10_000, 100_000, 4)).content(server.url("/bomb"))))
        .containsExactly("DOWNLOAD_TOO_LARGE@");

    server.route(
        "/part",
        (r, out) -> {
          out.write(head(200, Map.of()));
          out.write(new byte[700]);
        });
    EngineValidation<List<Downloaded>> perOrder =
        session(settings(1_000, 1_000, 1))
            .files(
                List.of(
                    new FileTask("a", server.url("/part"), null),
                    new FileTask("b", server.url("/part"), null)));
    assertThat(codes(perOrder)).containsExactly("DOWNLOAD_TOO_LARGE@b");
    assertThat(perOrder.violations().get(0).message()).contains("bytes per order");
  }

  @Test
  void aFileLargerThanItsManifestEntryStopsEarly() throws Exception {
    server.route(
        "/long",
        (r, out) -> {
          out.write(head(200, Map.of()));
          out.write(new byte[500]);
        });
    server.route("/announced", (r, out) -> out.write(response(200, Map.of(), new byte[500])));
    byte[] expected = new byte[100];
    server.route("/short", (r, out) -> out.write(concat(head(200, Map.of()), new byte[50])));
    server.ok("/other", "other".getBytes(UTF_8));
    EngineValidation<List<Downloaded>> result =
        session(settings(10_000, 100_000, 4))
            .files(
                List.of(
                    new FileTask("long.bin", server.url("/long"), entry("long.bin", expected)),
                    new FileTask("ann.bin", server.url("/announced"), entry("ann.bin", expected)),
                    new FileTask("short.bin", server.url("/short"), entry("short.bin", expected)),
                    new FileTask(
                        "changed.txt",
                        server.url("/other"),
                        new ManifestEntry(
                            "changed.txt", 5, new Digest(Digest.SHA_256, "0".repeat(64)))),
                    new FileTask(
                        "ok.txt", server.url("/other"), entry("ok.txt", "other".getBytes(UTF_8)))));
    assertThat(codes(result))
        .containsExactly(
            "BINDING_MISMATCH@ann.bin",
            "BINDING_MISMATCH@changed.txt",
            "BINDING_MISMATCH@long.bin",
            "BINDING_MISMATCH@short.bin");
    assertThat(result.violations())
        .extracting(EngineViolation::message)
        .anySatisfy(m -> assertThat(m).contains("larger than the size in the bound manifest"))
        .anySatisfy(m -> assertThat(m).contains("announced size differs"))
        .anySatisfy(m -> assertThat(m).contains("size differs"))
        .anySatisfy(m -> assertThat(m).contains("SHA-256 differs"));
  }

  @Test
  void everyFailedPathIsNamedWithItsCode() throws Exception {
    server.ok("/ok", "ok".getBytes(UTF_8));
    EngineValidation<List<Downloaded>> result =
        session(settings(1_000, 10_000, 2))
            .files(
                List.of(
                    new FileTask("b/missing.csv", server.url("/missing?key=s3cr3t"), null),
                    new FileTask("a/ok.csv", server.url("/ok"), null),
                    new FileTask("c/gone.csv", server.url("/gone"), null)));
    assertThat(codes(result))
        .containsExactly("DOWNLOAD_FAILED@b/missing.csv", "DOWNLOAD_FAILED@c/gone.csv");
    assertThat(result.violations())
        .allSatisfy(v -> assertThat(v.input()).isEqualTo("snapshot"))
        .allSatisfy(
            v -> assertThat(v.message()).doesNotContain("s3cr3t").doesNotContain("not found"));
    assertThat(result.violations().get(0).message())
        .isEqualTo("https://localhost/missing: HTTP status 404");
  }

  @Test
  void downloadsAManifestAndAContentSnapshot() throws Exception {
    byte[] manifest = "{\"files\":[]}".getBytes(UTF_8);
    server.ok("/m.json", manifest);
    server.route(
        "/data/b.csv", (r, out) -> out.write(concat(head(200, Map.of()), "x,y".getBytes(UTF_8))));
    SnapshotDownloader.Session session = session(settings(1_000, 10_000, 4));
    assertThat(session.manifest(server.url("/m.json")).value()).isEqualTo(manifest);
    EngineValidation<Downloaded> content = session.content(server.url("/data/b.csv?v=1"));
    assertThat(content.value().file()).isEqualTo(job.resolve("in/b.csv"));
    assertThat(content.value().size()).isEqualTo(3);
    assertThat(content.value().digest()).isEqualTo(Digests.sha256("x,y".getBytes(UTF_8)));
    EngineValidation<byte[]> missing = session.manifest(server.url("/nope.json"));
    assertThat(missing.violations())
        .singleElement()
        .satisfies(v -> {
          assertThat(v.input()).isEqualTo("manifest");
          assertThat(v.code()).isEqualTo("DOWNLOAD_FAILED");
        });
  }

  @Test
  void preflightChecksEveryUrlWithoutConnecting() {
    SnapshotDownloader downloader = downloader(settings(1_000, 10_000, 4));
    List<EngineViolation> blocked =
        downloader.preflight(
            List.of(
                new UrlRef("manifest", "", "http://example.org/m.json"),
                new UrlRef("snapshot", "a.csv", "https://example.org/a.csv"),
                new UrlRef("snapshot", "b.csv", "https://example.org:8443/b.csv"),
                new UrlRef("snapshot", "c.csv", "https://u@example.org/c.csv")));
    assertThat(blocked)
        .extracting(v -> v.code() + " " + v.input() + " " + v.location())
        .containsExactly(
            "DOWNLOAD_BLOCKED manifest ",
            "DOWNLOAD_BLOCKED snapshot b.csv",
            "DOWNLOAD_BLOCKED snapshot c.csv");
    assertThat(server.connections()).isZero();
    assertThat(new SnapshotDownloader(DownloadSettings.defaults()).preflight(List.of())).isEmpty();
  }

  @Test
  void unwritableTargetsAreFailures() throws Exception {
    server.ok("/ok", "ok".getBytes(UTF_8));
    Files.writeString(
        job.resolve(SnapshotDownloader.SNAPSHOT_FOLDER), "a file where the folder should be");
    SnapshotDownloader.Session session = session(settings(1_000, 10_000, 4));
    assertThat(codes(session.content(server.url("/ok")))).containsExactly("DOWNLOAD_FAILED@");
    assertThat(codes(session.files(List.of(new FileTask("a", server.url("/ok"), null)))))
        .containsExactly("DOWNLOAD_FAILED@");
  }
}
