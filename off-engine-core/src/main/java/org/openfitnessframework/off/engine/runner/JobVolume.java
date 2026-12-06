package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.download.internal.SnapshotDownloader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The permissions of job directories on the job volume (PROJ-14 AC-9, AC-10, AC-12).
 *
 * <p>A job directory {@code <job volume>/<jobId>} is closed ({@code 0700}) until its job is handed
 * to the runner. Then {@link #openToRunner} makes the snapshot in {@code in/} read-only (files
 * {@code 0444}, directories {@code 0555}), the output directories {@code out/<recordId>/} writable
 * for the group, and the job directory traversable for the group ({@code 0750}). The OFE's user and
 * the runner's user share that group; no capability is needed. After its job, {@link #delete}
 * removes the directory completely.
 *
 * <p>On a file system without POSIX permissions the permission steps do nothing.
 */
public final class JobVolume {

  private static final Logger LOG = LoggerFactory.getLogger(JobVolume.class);

  /** The folder of the snapshot in a job directory. */
  public static final String IN = SnapshotDownloader.SNAPSHOT_FOLDER;

  /** The folder of the output directories in a job directory. */
  public static final String OUT = "out";

  static final Set<PosixFilePermission> CLOSED = PosixFilePermissions.fromString("rwx------");
  static final Set<PosixFilePermission> OPEN = PosixFilePermissions.fromString("rwxr-x---");
  static final Set<PosixFilePermission> READ_ONLY_FILE =
      PosixFilePermissions.fromString("r--r--r--");
  static final Set<PosixFilePermission> READ_ONLY_DIR =
      PosixFilePermissions.fromString("r-xr-xr-x");
  static final Set<PosixFilePermission> OUTPUT_DIR = PosixFilePermissions.fromString("rwxrwx---");
  static final Set<PosixFilePermission> PRIVATE_FILE = PosixFilePermissions.fromString("rw-------");

  private JobVolume() {}

  /**
   * Creates a job directory that only its owner can enter ({@code 0700}).
   *
   * @param jobDirectory the directory to create (its parent exists)
   * @throws IOException if it cannot be created
   */
  public static void createClosed(Path jobDirectory) throws IOException {
    Files.createDirectories(jobDirectory);
    permissions(jobDirectory, CLOSED);
  }

  /**
   * Opens a job directory to the runner's user (through the shared group) just before its {@code
   * run} is sent: {@code in/} read-only for everyone, each directory in {@code out/} writable for
   * the group, every other file in the job directory private.
   *
   * @param jobDirectory the job directory
   * @throws UncheckedIOException if a permission cannot be set
   */
  public static void openToRunner(Path jobDirectory) {
    try {
      Path in = jobDirectory.resolve(IN);
      if (Files.isDirectory(in, LinkOption.NOFOLLOW_LINKS)) {
        Files.walkFileTree(
            in,
            new SimpleFileVisitor<>() {
              @Override
              public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                  throws IOException {
                if (attrs.isRegularFile()) {
                  permissions(file, READ_ONLY_FILE);
                }
                return FileVisitResult.CONTINUE;
              }

              @Override
              public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException e)
                  throws IOException {
                if (e != null) {
                  throw e;
                }
                permissions(dir, READ_ONLY_DIR);
                return FileVisitResult.CONTINUE;
              }
            });
      } else if (Files.isRegularFile(in, LinkOption.NOFOLLOW_LINKS)) {
        permissions(in, READ_ONLY_FILE);
      }
      try (DirectoryStream<Path> entries = Files.newDirectoryStream(jobDirectory)) {
        for (Path entry : entries) {
          String name = String.valueOf(entry.getFileName());
          if (name.equals(IN) || name.equals(OUT)) {
            continue;
          }
          permissions(
              entry, Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) ? CLOSED : PRIVATE_FILE);
        }
      }
      Path out = jobDirectory.resolve(OUT);
      if (Files.isDirectory(out, LinkOption.NOFOLLOW_LINKS)) {
        try (DirectoryStream<Path> outputs = Files.newDirectoryStream(out)) {
          for (Path output : outputs) {
            if (Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS)) {
              permissions(output, OUTPUT_DIR);
            }
          }
        }
        permissions(out, OPEN);
      }
      permissions(jobDirectory, OPEN);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot open the job directory to the runner", e);
    }
  }

  /**
   * Gives the group read and write access to everything a check wrote below its output directory
   * (the runner calls this after each statement), so that the OFE's user can read and delete it.
   * Entries the runner's user does not own are left alone; symbolic links are not followed.
   *
   * @param outputDirectory the statement's output directory
   */
  public static void shareWithGroup(Path outputDirectory) {
    if (!Files.isDirectory(outputDirectory, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try {
      Files.walkFileTree(
          outputDirectory,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              if (!dir.equals(outputDirectory)) {
                add(
                    dir,
                    EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_WRITE,
                        PosixFilePermission.GROUP_EXECUTE));
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
              if (attrs.isRegularFile()) {
                add(
                    file,
                    EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_WRITE));
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      LOG.warn("runner.share_failed: ({})", e.getClass().getSimpleName());
    }
  }

  /**
   * Deletes a directory tree completely; directories the caller owns are made writable first (the
   * read-only snapshot). What cannot be deleted is logged and left.
   *
   * @param directory the directory
   * @return {@code true} if nothing is left
   */
  public static boolean delete(Path directory) {
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
      return true;
    }
    try {
      Files.walkFileTree(
          directory,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              tryPermissions(dir, CLOSED);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                throws IOException {
              Files.deleteIfExists(file);
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException e)
                throws IOException {
              Files.deleteIfExists(dir);
              return FileVisitResult.CONTINUE;
            }
          });
      return true;
    } catch (IOException e) {
      LOG.warn("job.cleanup_failed: ({})", e.getClass().getSimpleName());
      return false;
    }
  }

  /**
   * Deletes what earlier runs left on the job volume (EC-4): every entry except the socket
   * directory {@code run/}.
   *
   * @param jobVolume the job volume
   * @return the number of entries deleted
   */
  public static int deleteLeftovers(Path jobVolume) {
    int deleted = 0;
    if (!Files.isDirectory(jobVolume)) {
      return 0;
    }
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(jobVolume)) {
      for (Path entry : entries) {
        if (String.valueOf(entry.getFileName()).equals(RunnerProtocol.SOCKET_DIRECTORY)) {
          continue;
        }
        if (delete(entry)) {
          deleted++;
        }
      }
    } catch (IOException e) {
      LOG.warn("job.cleanup_failed: ({})", e.getClass().getSimpleName());
    }
    return deleted;
  }

  static void permissions(Path path, Set<PosixFilePermission> permissions) throws IOException {
    try {
      Files.setPosixFilePermissions(path, permissions);
    } catch (UnsupportedOperationException e) {
      // no POSIX permissions on this file system
    }
  }

  private static void tryPermissions(Path path, Set<PosixFilePermission> permissions) {
    try {
      permissions(path, permissions);
    } catch (IOException e) {
      // not ours; deleting its entries may still work
    }
  }

  private static void add(Path path, Set<PosixFilePermission> added) {
    try {
      Set<PosixFilePermission> current = EnumSet.noneOf(PosixFilePermission.class);
      current.addAll(Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS));
      if (current.addAll(added)) {
        Files.setPosixFilePermissions(path, current);
      }
    } catch (IOException | UnsupportedOperationException e) {
      // not ours or no POSIX permissions
    }
  }
}
