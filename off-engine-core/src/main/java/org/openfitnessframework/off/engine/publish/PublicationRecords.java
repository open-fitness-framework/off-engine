package org.openfitnessframework.off.engine.publish;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.events.OfeEvent;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The pending publications of {@code serve} (PROJ-17 AC-13): one file {@code <data
 * directory>/publications/<sha256-hex>.json} per report issued while publishing is configured,
 * written atomically before the job is shown as succeeded and deleted when the publication ends
 * (published or failed). A record holds only the report's digest, the job id and when the job
 * succeeded; never a token, a URL or report content.
 */
public final class PublicationRecords {

  /** The folder of the records inside the data directory. */
  public static final String FOLDER = "publications";

  static final long MAX_RECORD_BYTES = 4096;

  private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");
  private static final ObjectMapper JSON = JsonMapper.builder().build();

  /**
   * One pending publication.
   *
   * @param reportDigest the SHA-256 hex of the report ({@code reports/<hex>.jws})
   * @param jobId the job that issued the report
   * @param succeededAt when the job succeeded; the retry period counts from here
   */
  public record Entry(String reportDigest, String jobId, Instant succeededAt) {
    /** Checks the components. */
    public Entry {
      Objects.requireNonNull(reportDigest, "reportDigest");
      Objects.requireNonNull(jobId, "jobId");
      Objects.requireNonNull(succeededAt, "succeededAt");
      if (!HEX.matcher(reportDigest).matches()) {
        throw new IllegalArgumentException("reportDigest must be a SHA-256 hex digest");
      }
    }
  }

  private final Path directory;

  /**
   * Creates the store; the folder is created with the first record.
   *
   * @param dataDirectory the data directory
   */
  public PublicationRecords(Path dataDirectory) {
    this.directory = Objects.requireNonNull(dataDirectory, "dataDirectory").resolve(FOLDER);
  }

  /**
   * The folder of the records.
   *
   * @return {@code <data directory>/publications}
   */
  public Path directory() {
    return directory;
  }

  /**
   * Writes a record atomically.
   *
   * @param entry the record
   * @throws IOException if it cannot be written
   */
  public void write(Entry entry) throws IOException {
    Files.createDirectories(directory);
    Map<String, Object> members = new LinkedHashMap<>();
    members.put("reportDigest", entry.reportDigest());
    members.put("jobId", entry.jobId());
    members.put("succeededAt", entry.succeededAt().toString());
    byte[] bytes = JSON.writeValueAsBytes(members);
    Path temp = Files.createTempFile(directory, ".record-", ".tmp");
    try {
      Files.write(temp, bytes);
      Files.move(
          temp,
          file(entry.reportDigest()),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /**
   * Deletes a record; a missing record is fine.
   *
   * @param reportDigest the SHA-256 hex of the report
   * @throws IOException if it cannot be deleted
   */
  public void delete(String reportDigest) throws IOException {
    Files.deleteIfExists(file(reportDigest));
  }

  /**
   * Reads every record, oldest success first. A file that is not a valid record is left alone and
   * logged ({@code publish.record_failed}).
   *
   * @return the records
   */
  public List<Entry> list() {
    List<Entry> entries = new ArrayList<>();
    if (!Files.isDirectory(directory)) {
      return entries;
    }
    try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.json")) {
      for (Path file : files) {
        Entry entry = read(file);
        if (entry != null) {
          entries.add(entry);
        }
      }
    } catch (IOException e) {
      OfeEvent.PUBLISH_RECORD_FAILED.line().with("reportDigest", "*").exception(e).log();
    }
    entries.sort(Comparator.comparing(Entry::succeededAt).thenComparing(Entry::reportDigest));
    return entries;
  }

  private @Nullable Entry read(Path file) {
    String name = file.getFileName().toString();
    String hex = name.substring(0, name.length() - ".json".length());
    try {
      if (!HEX.matcher(hex).matches()
          || !Files.isRegularFile(file)
          || Files.size(file) > MAX_RECORD_BYTES) {
        throw new IOException("not a publication record");
      }
      JsonNode node = JSON.readTree(Files.readAllBytes(file));
      String digest = node.path("reportDigest").asString("");
      String jobId = node.path("jobId").asString("");
      Instant at = Instant.parse(node.path("succeededAt").asString(""));
      if (!digest.equals(hex) || jobId.isBlank()) {
        throw new IOException("not a publication record");
      }
      return new Entry(digest, jobId, at);
    } catch (IOException | JacksonException | DateTimeParseException e) {
      OfeEvent.PUBLISH_RECORD_FAILED
          .line()
          .with("reportDigest", HEX.matcher(hex).matches() ? hex : "*")
          .exception(e)
          .log();
      return null;
    }
  }

  private Path file(String reportDigest) {
    if (!HEX.matcher(reportDigest).matches()) {
      throw new IllegalArgumentException("not a SHA-256 hex digest");
    }
    return directory.resolve(reportDigest + ".json");
  }
}
