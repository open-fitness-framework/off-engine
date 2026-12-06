package org.openfitnessframework.off.engine.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openfitnessframework.off.engine.events.OfeEvent;

/** PROJ-17 AC-10 (back-off), AC-13 (records) and the log form of URLs. */
class PublishSupportTest {

  private static final String A = "a".repeat(64);
  private static final String B = "b".repeat(64);

  @TempDir Path dir;
  private final RecordingListener events = new RecordingListener();

  @BeforeEach
  void listen() {
    OfeEvent.addListener(events);
  }

  @AfterEach
  void stop() {
    OfeEvent.removeListener(events);
  }

  @Test
  void backoffDoublesUpToTenMinutes() {
    assertThat(RetryPolicy.backoff(0)).isEqualTo(Duration.ofSeconds(1));
    assertThat(RetryPolicy.backoff(1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(RetryPolicy.backoff(2)).isEqualTo(Duration.ofSeconds(2));
    assertThat(RetryPolicy.backoff(5)).isEqualTo(Duration.ofSeconds(16));
    assertThat(RetryPolicy.backoff(11)).isEqualTo(Duration.ofMinutes(10));
    assertThat(RetryPolicy.backoff(1000)).isEqualTo(Duration.ofMinutes(10));
  }

  @Test
  void nextHonoursRetryAfterAndTheDeadline() {
    Instant now = Instant.parse("2026-01-01T00:00:00Z");
    Instant deadline = now.plusSeconds(60);
    assertThat(RetryPolicy.next(1, null, now, deadline)).isEqualTo(Duration.ofSeconds(1));
    assertThat(RetryPolicy.next(1, Duration.ofSeconds(30), now, deadline))
        .isEqualTo(Duration.ofSeconds(30));
    assertThat(RetryPolicy.next(3, Duration.ofSeconds(1), now, deadline))
        .isEqualTo(Duration.ofSeconds(4));
    assertThat(RetryPolicy.next(1, Duration.ofHours(1), now, deadline))
        .isEqualTo(Duration.ofSeconds(60));
    assertThat(RetryPolicy.next(1, null, deadline, deadline)).isNull();
    assertThat(RetryPolicy.next(1, null, deadline.plusSeconds(1), deadline)).isNull();
  }

  @Test
  void logUrlsDropQueryFragmentAndUserInfo() {
    assertThat(LogUrls.of("https://user:pw@ofc.example:8443/v1/x?token=1#f"))
        .isEqualTo("https://ofc.example:8443/v1/x");
    assertThat(LogUrls.of("https://ofc.example")).isEqualTo("https://ofc.example");
    assertThat(LogUrls.of("relative/path")).isEqualTo("(invalid URL)");
    assertThat(LogUrls.of("http://bad host/")).isEqualTo("(invalid URL)");
  }

  @Test
  void recordsAreWrittenListedInOrderAndDeleted() throws IOException {
    PublicationRecords records = new PublicationRecords(dir);
    assertThat(records.directory()).isEqualTo(dir.resolve("publications"));
    assertThat(records.list()).isEmpty();
    var later = new PublicationRecords.Entry(A, "job-a", Instant.parse("2026-01-02T00:00:00Z"));
    var earlier = new PublicationRecords.Entry(B, "job-b", Instant.parse("2026-01-01T00:00:00Z"));
    records.write(later);
    records.write(earlier);
    records.write(later);
    assertThat(records.list()).containsExactly(earlier, later);
    try (var files = Files.list(records.directory())) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder(A + ".json", B + ".json");
    }
    records.delete(A);
    records.delete(A);
    assertThat(records.list()).containsExactly(earlier);
    assertThatThrownBy(() -> records.delete("../x")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PublicationRecords.Entry("x", "job", Instant.EPOCH))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void invalidRecordFilesAreSkippedAndLogged() throws IOException {
    PublicationRecords records = new PublicationRecords(dir);
    records.write(new PublicationRecords.Entry(A, "job-a", Instant.EPOCH));
    Path folder = records.directory();
    String c = "c".repeat(64);
    String d = "d".repeat(64);
    String e = "e".repeat(64);
    Files.writeString(folder.resolve(B + ".json"), "{not json");
    Files.writeString(
        folder.resolve(c + ".json"),
        "{\"reportDigest\":\""
            + A
            + "\",\"jobId\":\"j\",\"succeededAt\":\"2026-01-01T00:00:00Z\"}");
    Files.writeString(
        folder.resolve(d + ".json"),
        "{\"reportDigest\":\"" + d + "\",\"jobId\":\"j\",\"succeededAt\":\"yesterday\"}");
    Files.writeString(folder.resolve(e + ".json"), " ".repeat(5000));
    Files.writeString(folder.resolve("other.json"), "{}");
    Files.createDirectory(folder.resolve("f".repeat(64) + ".json"));
    Files.writeString(folder.resolve("note.txt"), "ignored");
    assertThat(records.list())
        .extracting(PublicationRecords.Entry::reportDigest)
        .containsExactly(A);
    assertThat(events.count("publish.record_failed")).isEqualTo(6);
    assertThat(events.names()).containsOnly("publish.record_failed");
  }

  @Test
  void anUnreadableDirectoryIsLogged() throws IOException {
    Path data = dir.resolve("data");
    Files.createDirectories(data);
    Files.writeString(data.resolve("publications"), "a file, not a folder");
    PublicationRecords records = new PublicationRecords(data);
    assertThat(records.list()).isEmpty();
    assertThatThrownBy(() -> records.write(new PublicationRecords.Entry(A, "j", Instant.EPOCH)))
        .isInstanceOf(IOException.class);
  }
}
