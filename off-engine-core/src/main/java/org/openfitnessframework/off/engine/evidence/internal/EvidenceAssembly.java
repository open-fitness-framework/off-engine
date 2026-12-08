package org.openfitnessframework.off.engine.evidence.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.AssertionRecord;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.EvidenceRole;
import org.openfitnessframework.off.core.produce.EvidenceItems;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.evidence.EvidenceSettings;
import org.openfitnessframework.off.engine.evidence.SizeLimits;
import org.openfitnessframework.off.engine.execution.AcceptedEvidence;

/**
 * Turns accepted evidence files into evidence items and applies the size limits (PROJ-8).
 *
 * <p>{@link #limitCodes} decides, record by record in order, whether a record's output fits: {@code
 * details} above the details limit gives {@link OfeCode#DETAILS_TOO_LARGE}; with evidence on, a
 * file above the file limit, or new distinct files that would take the report's running total above
 * the per-report limit, give {@link OfeCode#EVIDENCE_TOO_LARGE}; a sealed file (PROJ-20) whose
 * bytes no longer match its seal gives {@code DIGEST_MISMATCH}. {@link #number} numbers the items
 * of the remaining files {@code e1}, {@code e2}, … in order of first use, one per distinct
 * combination of bytes, media type, role and description.
 */
public final class EvidenceAssembly {

  private final EvidenceSettings settings;
  private final Set<String> counted = new HashSet<>();
  private long total;

  /**
   * Creates an assembly for one report.
   *
   * @param settings the evidence settings
   */
  public EvidenceAssembly(EvidenceSettings settings) {
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  /**
   * The files of one record, or the limit codes that replace it.
   *
   * @param files the files that fit, empty with evidence off or when {@code codes} is not empty
   * @param codes the exceeded limits ({@code DETAILS_TOO_LARGE}, {@code EVIDENCE_TOO_LARGE})
   */
  public record Checked(List<UsedFile> files, List<String> codes) {

    /** Copies the lists. */
    public Checked {
      files = List.copyOf(files);
      codes = List.copyOf(codes);
    }
  }

  /**
   * Checks the output of one record against the limits and reads its files. Call it for the records
   * in record order: the per-report total counts distinct files of the records that fit.
   *
   * @param record the record as the check returned it
   * @param accepted its accepted evidence files
   * @return its files (empty with evidence off), or the codes if it exceeds a limit (then no file)
   * @throws UncheckedIOException if a file cannot be read
   */
  public Checked limitCodes(AssertionRecord record, List<AcceptedEvidence> accepted) {
    SizeLimits limits = settings.limits();
    JsonObject details = record.details();
    if (details != null && detailsBytes(details) > limits.detailsBytes()) {
      return new Checked(List.of(), List.of(OfeCode.DETAILS_TOO_LARGE.name()));
    }
    String base = settings.baseUrl();
    if (base == null) {
      return new Checked(List.of(), List.of());
    }
    List<UsedFile> files = new ArrayList<>();
    for (AcceptedEvidence file : accepted) {
      byte[] bytes = read(file.file(), limits.evidenceFileBytes());
      if (bytes == null) {
        return new Checked(List.of(), List.of(OfeCode.EVIDENCE_TOO_LARGE.name()));
      }
      String sealed = file.sealedSha256();
      if (sealed != null && !Digests.sha256(bytes).value().equals(sealed)) {
        // changed after the check runner sealed it (PROJ-20 AC-20)
        return new Checked(List.of(), List.of(ViolationCode.DIGEST_MISMATCH.name()));
      }
      files.add(new UsedFile(item(base, bytes, file), bytes.length, file.file()));
    }
    Map<String, Long> fresh = new LinkedHashMap<>();
    for (UsedFile file : files) {
      if (!counted.contains(file.hex())) {
        fresh.putIfAbsent(file.hex(), file.size());
      }
    }
    long added = fresh.values().stream().mapToLong(Long::longValue).sum();
    if (total + added > limits.evidenceBytesPerReport()) {
      return new Checked(List.of(), List.of(OfeCode.EVIDENCE_TOO_LARGE.name()));
    }
    total += added;
    counted.addAll(fresh.keySet());
    return new Checked(files, List.of());
  }

  private static EvidenceItem item(String base, byte[] bytes, AcceptedEvidence file) {
    String url = base + Digests.sha256(bytes).value();
    String description = file.description();
    Validation<EvidenceItem> item =
        description == null
            ? EvidenceItems.item("e1", url, bytes, url, file.mediaType(), file.role())
            : EvidenceItems.item("e1", url, bytes, url, file.mediaType(), file.role(), description);
    if (!item.isValid()) {
      // media type and description passed off-core's checks when the result was accepted
      throw new IllegalStateException(
          "evidence item is invalid: "
              + item.violations().stream().map(v -> v.code().name()).toList());
    }
    return item.value();
  }

  /**
   * The size of {@code details} as JCS bytes.
   *
   * @param details the details
   * @return the number of bytes
   */
  static long detailsBytes(JsonObject details) {
    Validation<byte[]> jcs = Jcs.write(details);
    return jcs.isValid() ? jcs.value().length : Long.MAX_VALUE;
  }

  /**
   * Reads a file of at most {@code limit} bytes.
   *
   * @param file the file
   * @param limit the largest size
   * @return the bytes, or {@code null} if the file is larger
   * @throws UncheckedIOException if the file cannot be read
   */
  public static byte @Nullable [] read(Path file, long limit) {
    try {
      if (Files.size(file) > limit) {
        return null;
      }
      int max = (int) Math.min(limit, Integer.MAX_VALUE - 9L);
      byte[] bytes;
      try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        bytes = in.readNBytes(max + 1);
      }
      return bytes.length > limit ? null : bytes;
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read an evidence file", e);
    }
  }

  /**
   * The numbered items of a report and each record's references.
   *
   * @param items the items {@code e1}, {@code e2}, …
   * @param references per record, the ids of its own items
   */
  public record Numbered(List<EvidenceItem> items, List<List<String>> references) {

    /** Copies the lists. */
    public Numbered {
      items = List.copyOf(items);
      references = references.stream().map(List::copyOf).toList();
    }
  }

  /** What makes two files the same evidence item. */
  private record Key(
      String hex, String mediaType, EvidenceRole role, @Nullable String description) {}

  /**
   * Numbers the evidence items {@code e1}, {@code e2}, … in order of first use.
   *
   * @param files the files of each record, in record order
   * @return the items and, per record, the ids of its own items (each once)
   */
  public static Numbered number(List<List<UsedFile>> files) {
    Map<Key, String> ids = new LinkedHashMap<>();
    List<EvidenceItem> items = new ArrayList<>();
    List<List<String>> references = new ArrayList<>();
    for (List<UsedFile> recordFiles : files) {
      List<String> refs = new ArrayList<>();
      for (UsedFile file : recordFiles) {
        EvidenceItem item = file.item();
        Key key = new Key(file.hex(), item.mediaType(), item.role(), item.description());
        String id = ids.get(key);
        if (id == null) {
          id = "e" + (items.size() + 1);
          ids.put(key, id);
          items.add(
              new EvidenceItem(
                  id,
                  item.resource(),
                  item.href(),
                  item.mediaType(),
                  item.role(),
                  item.description()));
        }
        if (!refs.contains(id)) {
          refs.add(id);
        }
      }
      references.add(refs);
    }
    return new Numbered(items, references);
  }
}
