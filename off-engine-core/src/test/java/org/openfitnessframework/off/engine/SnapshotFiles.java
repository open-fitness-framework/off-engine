package org.openfitnessframework.off.engine;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Helpers that create snapshot files and entries for tests. */
public final class SnapshotFiles {

  private SnapshotFiles() {}

  /**
   * Writes a UTF-8 text file, creating parent folders.
   *
   * @param file the file
   * @param text the content
   * @return the file
   * @throws IOException on failure
   */
  public static Path write(Path file, String text) throws IOException {
    Path parent = file.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    return Files.write(file, text.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Tells whether the platform is Windows.
   *
   * @return {@code true} on Windows
   */
  public static boolean windows() {
    return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
  }

  /**
   * Creates a Unix domain socket file (a special file).
   *
   * @param file where
   * @throws IOException on failure
   */
  public static void socket(Path file) throws IOException {
    try (ServerSocketChannel channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      channel.bind(UnixDomainSocketAddress.of(file));
    }
  }

  /**
   * Creates a file whose name is not valid UTF-8 (byte 0xFF) with the shell; Unix only.
   *
   * @param dir the folder
   * @return {@code true} if it worked
   * @throws Exception on failure
   */
  public static boolean nonUtf8File(Path dir) throws Exception {
    Process p =
        new ProcessBuilder(List.of("/bin/sh", "-c", "printf x > \"$(printf 'bad\\377name')\""))
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start();
    p.getInputStream().readAllBytes();
    return p.waitFor() == 0;
  }

  /**
   * Tells whether the process runs as root (permission tests are pointless then).
   *
   * @return {@code true} for root
   */
  public static boolean root() {
    return "root".equals(System.getProperty("user.name"));
  }
}
