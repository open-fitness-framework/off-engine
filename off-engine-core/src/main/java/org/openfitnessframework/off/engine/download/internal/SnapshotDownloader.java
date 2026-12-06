package org.openfitnessframework.off.engine.download.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.binding.internal.ManifestEntry;
import org.openfitnessframework.off.engine.binding.internal.PathRules;
import org.openfitnessframework.off.engine.binding.internal.Utf8Order;
import org.openfitnessframework.off.engine.download.DownloadSettings;
import org.openfitnessframework.off.engine.events.LogContext;
import org.openfitnessframework.off.engine.events.OfeEvent;

/**
 * Downloads the manifest and the files of one order into its job directory (PROJ-12): every URL is
 * checked before any connection, files download in parallel (at most the configured number at the
 * same time), each body is decoded, hashed and counted while it streams to disk, and the size
 * limits per file and per order, the free space of the job volume and the time limit of the order
 * apply. Failures come back as violations naming the path and the code; nothing is thrown for them.
 */
public final class SnapshotDownloader {

  /** The folder of the downloaded snapshot inside the job directory ({@code in/}, PROJ-14). */
  public static final String SNAPSHOT_FOLDER = "in";

  /** The file name of a downloaded manifest inside the job directory. */
  public static final String MANIFEST_FILE = "manifest.json";

  /** The file name of a {@code content} snapshot whose URL has no usable last path segment. */
  public static final String DEFAULT_CONTENT_NAME = "snapshot";

  /** The largest manifest that is downloaded (as PROJ-4 reads manifests): 1 GiB. */
  public static final long MAX_MANIFEST_BYTES = 1L << 30;

  private static final int BLOCK = 64 * 1024;

  /**
   * A URL of an order with where violations about it are reported.
   *
   * @param input the engine input ({@code snapshot} or {@code manifest})
   * @param location the snapshot path or {@code ""}
   * @param url the URL as given
   */
  public record UrlRef(String input, String location, String url) {}

  /**
   * One file to download.
   *
   * @param path the relative path in the snapshot
   * @param url the URL
   * @param expected the entry of the bound manifest the file must match, or {@code null}
   */
  public record FileTask(String path, String url, @Nullable ManifestEntry expected) {}

  /**
   * A downloaded file.
   *
   * @param path the relative path in the snapshot ({@code ""} for a {@code content} snapshot)
   * @param file the file in the job directory
   * @param size the number of decoded bytes
   * @param digest the SHA-256 of the decoded bytes
   */
  public record Downloaded(String path, Path file, long size, Digest digest) {}

  private final DownloadSettings settings;
  private final HttpsFetcher fetcher;

  /**
   * Creates the downloader.
   *
   * @param settings the download settings
   */
  public SnapshotDownloader(DownloadSettings settings) {
    this(settings, new HttpsFetcher(settings));
  }

  /**
   * Creates the downloader with a given client.
   *
   * @param settings the download settings
   * @param fetcher the HTTPS client
   */
  public SnapshotDownloader(DownloadSettings settings, HttpsFetcher fetcher) {
    this.settings = Objects.requireNonNull(settings, "settings");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
  }

  /**
   * Checks every URL (scheme, user info, port) without any network access.
   *
   * @param urls the URLs of the order
   * @return a {@code DOWNLOAD_BLOCKED} violation per URL that may not be fetched
   */
  public List<EngineViolation> preflight(List<UrlRef> urls) {
    List<EngineViolation> out = new ArrayList<>();
    for (UrlRef ref : urls) {
      try {
        fetcher.checkUrl(TargetUrl.parse(ref.url(), OfeCode.DOWNLOAD_BLOCKED));
      } catch (DownloadException e) {
        out.add(new EngineViolation(e.code().name(), ref.input(), ref.location(), e.getMessage()));
      }
    }
    return out;
  }

  /**
   * Starts the downloads of one order: the time limit starts now, the free space of the job volume
   * is read now.
   *
   * @param jobDirectory the existing job directory
   * @return the session
   * @throws IOException if the free space cannot be read
   */
  public Session open(Path jobDirectory) throws IOException {
    return new Session(jobDirectory, Files.getFileStore(jobDirectory).getUsableSpace());
  }

  /** The downloads of one order: one deadline, one byte budget. */
  public final class Session {
    private final Path jobDirectory;
    private final long usableSpace;
    private final Deadline deadline;
    private final AtomicLong decodedTotal = new AtomicLong();
    private final AtomicLong announcedTotal = new AtomicLong();

    private Session(Path jobDirectory, long usableSpace) {
      this.jobDirectory = jobDirectory;
      this.usableSpace = usableSpace;
      this.deadline = Deadline.after(settings.totalTimeout());
    }

    /**
     * Downloads a manifest (at most 1 GiB and the file limit) and returns its bytes.
     *
     * @param url the URL
     * @return the bytes, or the violation (input {@code manifest})
     */
    public EngineValidation<byte[]> manifest(String url) {
      Path file = jobDirectory.resolve(MANIFEST_FILE);
      long limit = Math.min(settings.maxFileBytes(), MAX_MANIFEST_BYTES);
      try {
        download("manifest", url, file, null, limit);
        return EngineValidation.valid(Files.readAllBytes(file));
      } catch (DownloadException e) {
        return EngineValidation.invalid(violation(EngineViolation.MANIFEST, "", e));
      } catch (IOException e) {
        return EngineValidation.invalid(
            new EngineViolation(
                OfeCode.DOWNLOAD_FAILED.name(),
                EngineViolation.MANIFEST,
                "",
                "the downloaded manifest cannot be read (" + e.getClass().getSimpleName() + ")"));
      }
    }

    /**
     * Downloads a {@code content} snapshot into the snapshot folder, named after the last segment
     * of the URL path.
     *
     * @param url the URL
     * @return the downloaded file, or the violation (input {@code snapshot}, location {@code ""})
     */
    public EngineValidation<Downloaded> content(String url) {
      String name = DEFAULT_CONTENT_NAME;
      try {
        name = contentName(TargetUrl.parse(url, OfeCode.DOWNLOAD_BLOCKED));
        Path folder = Files.createDirectories(jobDirectory.resolve(SNAPSHOT_FOLDER));
        return EngineValidation.valid(
            download("", url, folder.resolve(name), null, settings.maxFileBytes()));
      } catch (DownloadException e) {
        return EngineValidation.invalid(violation(EngineViolation.SNAPSHOT, "", e));
      } catch (IOException e) {
        return EngineValidation.invalid(writeFailure("", e));
      }
    }

    /**
     * Downloads the files of a {@code manifest} snapshot, in parallel, into the snapshot folder.
     * With expected entries, sizes above the limits or the free space reject the order before
     * anything is downloaded, a file stops as soon as it exceeds its expected size, and a file with
     * another size or digest is a {@code BINDING_MISMATCH}. Every file is tried, so that the
     * violations name every affected path.
     *
     * @param tasks the files
     * @return the downloaded files in task order, or every violation sorted by path
     */
    public EngineValidation<List<Downloaded>> files(List<FileTask> tasks) {
      List<EngineViolation> early = checkExpectedSizes(tasks);
      if (!early.isEmpty()) {
        return EngineValidation.invalid(early);
      }
      Path folder;
      try {
        folder = Files.createDirectories(jobDirectory.resolve(SNAPSHOT_FOLDER));
      } catch (IOException e) {
        return EngineValidation.invalid(writeFailure("", e));
      }
      List<Future<EngineValidation<Downloaded>>> futures = new ArrayList<>();
      ExecutorService pool =
          Executors.newFixedThreadPool(
              settings.parallelism(), Thread.ofVirtual().name("ofe-download-", 0).factory());
      try {
        for (FileTask task : tasks) {
          futures.add(pool.submit(LogContext.wrap(() -> file(folder, task))));
        }
        List<Downloaded> done = new ArrayList<>();
        List<EngineViolation> violations = new ArrayList<>();
        for (Future<EngineValidation<Downloaded>> future : futures) {
          EngineValidation<Downloaded> result = future.get();
          if (result.isValid()) {
            done.add(result.value());
          } else {
            violations.addAll(result.violations());
          }
        }
        if (!violations.isEmpty()) {
          violations.sort(Comparator.comparing(EngineViolation::location, Utf8Order.INSTANCE));
          return EngineValidation.invalid(violations);
        }
        return EngineValidation.valid(done);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return EngineValidation.invalid(
            new EngineViolation(
                OfeCode.DOWNLOAD_FAILED.name(),
                EngineViolation.SNAPSHOT,
                "",
                "the downloads were cancelled"));
      } catch (ExecutionException e) {
        throw new IllegalStateException("a download task failed unexpectedly", e.getCause());
      } finally {
        pool.shutdownNow();
        awaitQuietly(pool);
      }
    }

    private EngineValidation<Downloaded> file(Path folder, FileTask task) {
      try {
        Path target = folder.resolve(task.path());
        Path parent = target.getParent();
        if (parent != null) {
          Files.createDirectories(parent);
        }
        return EngineValidation.valid(
            download(task.path(), task.url(), target, task.expected(), settings.maxFileBytes()));
      } catch (DownloadException e) {
        return EngineValidation.invalid(violation(EngineViolation.SNAPSHOT, task.path(), e));
      } catch (IOException e) {
        return EngineValidation.invalid(writeFailure(task.path(), e));
      }
    }

    private List<EngineViolation> checkExpectedSizes(List<FileTask> tasks) {
      List<EngineViolation> out = new ArrayList<>();
      long sum = 0;
      boolean any = false;
      for (FileTask task : tasks) {
        ManifestEntry expected = task.expected();
        if (expected == null) {
          continue;
        }
        any = true;
        sum = saturatedAdd(sum, expected.size());
        if (expected.size() > settings.maxFileBytes()) {
          out.add(
              tooLarge(
                  task.path(),
                  "the expected size of "
                      + expected.size()
                      + " bytes exceeds the limit of "
                      + settings.maxFileBytes()
                      + " bytes per file"));
        }
      }
      if (!any) {
        return out;
      }
      long total = saturatedAdd(sum, decodedTotal.get());
      if (total > settings.maxOrderBytes()) {
        out.add(
            tooLarge(
                "",
                "the expected sizes add up to more than the limit of "
                    + settings.maxOrderBytes()
                    + " bytes per order"));
      } else if (total > usableSpace) {
        out.add(tooLarge("", "the expected sizes exceed the free space of the job volume"));
      }
      return out;
    }

    /** Downloads one URL to a file; the state of a failed try is undone before the next. */
    private Downloaded download(
        String path, String url, Path target, @Nullable ManifestEntry expected, long limit)
        throws DownloadException {
      long[] counted = {0};
      long[] reserved = {0};
      MessageDigest[] digest = {sha256()};
      String described = describe(url);
      long started = System.nanoTime();
      OfeEvent.DOWNLOAD_STARTED.line().with("file", label(path)).with("url", described).log();
      try {
        fetcher.fetch(
            url,
            deadline,
            (body, announced) -> {
              decodedTotal.addAndGet(-counted[0]);
              announcedTotal.addAndGet(-reserved[0]);
              counted[0] = 0;
              reserved[0] = 0;
              digest[0] = sha256();
              if (announced >= 0) {
                checkAnnounced(described, announced, expected, limit);
                reserved[0] = announced;
                long total = announcedTotal.addAndGet(announced);
                if (total > settings.maxOrderBytes()) {
                  throw DownloadException.of(
                      OfeCode.DOWNLOAD_TOO_LARGE,
                      described + ": the announced sizes exceed the limit per order");
                }
                if (total > usableSpace) {
                  throw DownloadException.of(
                      OfeCode.DOWNLOAD_TOO_LARGE,
                      described + ": the announced sizes exceed the free space of the job volume");
                }
              }
              stream(body, target, described, expected, limit, counted, digest[0]);
            });
        long size = counted[0];
        Digest actual = new Digest(Digest.SHA_256, HexFormat.of().formatHex(digest[0].digest()));
        if (expected != null) {
          if (size != expected.size()) {
            throw mismatch(described, "the size differs from the bound manifest");
          }
          if (!actual.equals(expected.digest())) {
            throw mismatch(described, "the SHA-256 differs from the bound manifest");
          }
        }
        OfeEvent.DOWNLOAD_FINISHED
            .line()
            .with("file", label(path))
            .with("bytes", size)
            .with("durationMs", millisSince(started))
            .log();
        return new Downloaded(path, target, size, actual);
      } catch (DownloadException e) {
        OfeEvent.DOWNLOAD_FAILED
            .line()
            .with("file", label(path))
            .with("code", e.code().name())
            .with("bytes", counted[0])
            .with("durationMs", millisSince(started))
            .log();
        throw e;
      }
    }

    private void checkAnnounced(
        String described, long announced, @Nullable ManifestEntry expected, long limit)
        throws DownloadException {
      if (announced > limit) {
        throw DownloadException.of(
            OfeCode.DOWNLOAD_TOO_LARGE,
            described
                + ": the announced size of "
                + announced
                + " bytes exceeds the limit of "
                + limit
                + " bytes per file");
      }
      if (expected != null && announced != expected.size()) {
        throw mismatch(described, "the announced size differs from the bound manifest");
      }
    }

    private void stream(
        InputStream body,
        Path target,
        String described,
        @Nullable ManifestEntry expected,
        long limit,
        long[] counted,
        MessageDigest digest)
        throws IOException, DownloadException {
      OutputStream out;
      try {
        out =
            Files.newOutputStream(
                target,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
      } catch (IOException e) {
        throw DownloadException.of(
            OfeCode.DOWNLOAD_FAILED,
            Objects.requireNonNullElse(writeError(described, e).getMessage(), described));
      }
      try (out) {
        byte[] buffer = new byte[BLOCK];
        for (int n = body.read(buffer); n >= 0; n = body.read(buffer)) {
          counted[0] += n;
          long total = decodedTotal.addAndGet(n);
          if (counted[0] > limit) {
            throw DownloadException.of(
                OfeCode.DOWNLOAD_TOO_LARGE,
                described + ": the data exceeds the limit of " + limit + " bytes per file");
          }
          if (total > settings.maxOrderBytes()) {
            throw DownloadException.of(
                OfeCode.DOWNLOAD_TOO_LARGE,
                described
                    + ": the downloads exceed the limit of "
                    + settings.maxOrderBytes()
                    + " bytes per order");
          }
          if (expected != null && counted[0] > expected.size()) {
            throw mismatch(described, "the data is larger than the size in the bound manifest");
          }
          digest.update(buffer, 0, n);
          try {
            out.write(buffer, 0, n);
          } catch (IOException e) {
            throw writeError(described, e);
          }
        }
      } catch (IOException e) {
        if (e instanceof WriteError) {
          throw DownloadException.of(
              OfeCode.DOWNLOAD_FAILED, Objects.requireNonNullElse(e.getMessage(), described));
        }
        throw e;
      }
    }

    private EngineViolation tooLarge(String path, String message) {
      return new EngineViolation(
          OfeCode.DOWNLOAD_TOO_LARGE.name(), EngineViolation.SNAPSHOT, path, message);
    }
  }

  /** A failure to write a downloaded file (not a network failure, never retried). */
  private static final class WriteError extends IOException {
    private static final long serialVersionUID = 1L;

    WriteError(String message) {
      super(message);
    }
  }

  private static WriteError writeError(String described, IOException e) {
    return new WriteError(
        described
            + ": the data cannot be written to the job directory ("
            + e.getClass().getSimpleName()
            + ")");
  }

  private static DownloadException mismatch(String described, String reason) {
    return DownloadException.of(OfeCode.BINDING_MISMATCH, described + ": " + reason);
  }

  private static EngineViolation violation(String input, String location, DownloadException e) {
    return new EngineViolation(e.code().name(), input, location, e.getMessage());
  }

  private static EngineViolation writeFailure(String path, IOException e) {
    return new EngineViolation(
        OfeCode.DOWNLOAD_FAILED.name(),
        EngineViolation.SNAPSHOT,
        path,
        "the data cannot be written to the job directory (" + e.getClass().getSimpleName() + ")");
  }

  /**
   * The file name of a {@code content} snapshot: the last segment of the URL path if it is a valid
   * file name, otherwise {@value #DEFAULT_CONTENT_NAME}.
   *
   * @param url the URL
   * @return the name
   */
  static String contentName(TargetUrl url) {
    String segment = url.lastSegment();
    if (segment == null
        || segment.length() > 255
        || PathRules.problem(segment) != null
        || segment.indexOf('\\') >= 0
        || segment.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
      return DEFAULT_CONTENT_NAME;
    }
    return segment;
  }

  private static String describe(String url) {
    try {
      return TargetUrl.parse(url, OfeCode.DOWNLOAD_BLOCKED).describe();
    } catch (DownloadException e) {
      return "the URL";
    }
  }

  private static long millisSince(long nanos) {
    return Math.max(0, System.nanoTime() - nanos) / 1_000_000;
  }

  private static String label(String path) {
    return path.isEmpty() ? "snapshot" : path;
  }

  private static long saturatedAdd(long a, long b) {
    long sum = a + b;
    return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private static void awaitQuietly(ExecutorService pool) {
    try {
      if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
        OfeEvent.DOWNLOAD_POOL_NOT_STOPPED.log();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
