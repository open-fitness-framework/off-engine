package org.openfitnessframework.off.engine.checks.input.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import org.openfitnessframework.off.engine.checks.CheckLimitation;

/**
 * Opens a snapshot as a dataset (PROJ-9 AC-4 to AC-9). The format is detected from the content,
 * never from the file name: a SQLite file with a GeoPackage {@code application_id} is a GeoPackage;
 * any other file that is valid UTF-8 is read as CSV; anything else is unsupported.
 */
public final class Datasets {

  /** The 16-byte header of every SQLite database file. */
  private static final byte[] SQLITE_HEADER =
      "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

  /** Offset of the 4-byte big-endian {@code application_id} in the SQLite header. */
  private static final int APPLICATION_ID_OFFSET = 68;

  /** {@code GPKG} (GeoPackage 1.2 and later), {@code GP10} (1.0) and {@code GP11} (1.1). */
  private static final int[] GEOPACKAGE_IDS = {0x47504B47, 0x47503130, 0x47503131};

  /** The detected format. */
  public enum Format {
    /** A SQLite file with a GeoPackage {@code application_id}. */
    GEOPACKAGE,
    /** Valid UTF-8 text, read as CSV. */
    CSV,
    /** Neither. */
    UNSUPPORTED
  }

  private Datasets() {}

  /**
   * Opens the snapshot.
   *
   * @param snapshot the snapshot root: a single file, or a directory ({@code manifest} snapshot)
   * @return the reader, or the limitation that stops the check
   */
  public static Opened open(Path snapshot) {
    if (Files.isDirectory(snapshot, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(snapshot)) {
      return new Opened.Refused(CheckLimitation.UNSUPPORTED_SNAPSHOT);
    }
    Format format;
    try {
      format = detect(snapshot);
    } catch (IOException e) {
      return new Opened.Refused(CheckLimitation.UNREADABLE_DATASET);
    }
    try {
      return switch (format) {
        case GEOPACKAGE -> GeoPackageDataset.open(snapshot);
        case CSV -> new Opened.Ready(CsvDataset.open(snapshot));
        case UNSUPPORTED -> new Opened.Refused(CheckLimitation.UNSUPPORTED_FORMAT);
      };
    } catch (UnreadableDatasetException e) {
      return new Opened.Refused(CheckLimitation.UNREADABLE_DATASET);
    }
  }

  /**
   * Detects the format from the content.
   *
   * @param file a regular file
   * @return the format
   * @throws IOException if the file cannot be read
   */
  public static Format detect(Path file) throws IOException {
    byte[] header = new byte[APPLICATION_ID_OFFSET + 4];
    int read;
    try (InputStream in = Files.newInputStream(file)) {
      read = in.readNBytes(header, 0, header.length);
    }
    if (read == header.length
        && Arrays.equals(header, 0, SQLITE_HEADER.length, SQLITE_HEADER, 0, SQLITE_HEADER.length)) {
      int id =
          ((header[APPLICATION_ID_OFFSET] & 0xFF) << 24)
              | ((header[APPLICATION_ID_OFFSET + 1] & 0xFF) << 16)
              | ((header[APPLICATION_ID_OFFSET + 2] & 0xFF) << 8)
              | (header[APPLICATION_ID_OFFSET + 3] & 0xFF);
      for (int candidate : GEOPACKAGE_IDS) {
        if (id == candidate) {
          return Format.GEOPACKAGE;
        }
      }
    }
    return isUtf8(file) ? Format.CSV : Format.UNSUPPORTED;
  }

  private static boolean isUtf8(Path file) throws IOException {
    CharsetDecoder decoder =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    ByteBuffer in = ByteBuffer.allocate(64 * 1024);
    CharBuffer out = CharBuffer.allocate(64 * 1024);
    try (InputStream stream = Files.newInputStream(file)) {
      boolean end = false;
      while (!end) {
        int n = stream.read(in.array(), in.position(), in.remaining());
        if (n < 0) {
          end = true;
        } else {
          in.position(in.position() + n);
        }
        in.flip();
        CoderResult result = decoder.decode(in, out, end);
        if (result.isError()) {
          return false;
        }
        out.clear();
        in.compact();
      }
      CoderResult flushed = decoder.flush(out);
      return !flushed.isError() && in.position() == 0;
    }
  }
}
