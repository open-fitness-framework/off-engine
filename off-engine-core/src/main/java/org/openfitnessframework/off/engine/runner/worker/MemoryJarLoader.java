package org.openfitnessframework.off.engine.runner.worker;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.jspecify.annotations.Nullable;

/**
 * A class loader over the bytes of one plug-in JAR held in memory (PROJ-20 AC-4): classes and
 * resources come only from the bytes the worker verified against the registered SHA-256, never from
 * a file another process could change afterwards. The parent is the engine's class loader, so the
 * SPI and off-core are shared, as with a plug-in loaded from its file.
 */
final class MemoryJarLoader extends ClassLoader {

  /** The largest uncompressed entry: 64 MiB. */
  static final int MAX_ENTRY_BYTES = 64 << 20;

  /** The largest sum of all uncompressed entries: 512 MiB. */
  static final long MAX_TOTAL_BYTES = 512L << 20;

  static {
    registerAsParallelCapable();
  }

  private final Map<String, byte[]> entries;
  private final ProtectionDomain domain;
  private final URLStreamHandler handler = new Handler();
  private final String jarName;

  private MemoryJarLoader(
      String jarName, Map<String, byte[]> entries, ClassLoader parent, @Nullable URL location) {
    super("ofe-plugin-" + jarName, parent);
    this.jarName = jarName;
    this.entries = entries;
    this.domain =
        new ProtectionDomain(new CodeSource(location, (Certificate[]) null), null, this, null);
  }

  /**
   * Reads the entries of a JAR from its bytes.
   *
   * @param jarName the JAR's file name
   * @param bytes the JAR's bytes
   * @param parent the engine's class loader
   * @return the loader
   * @throws IOException if the bytes are not a readable JAR or an entry is too large
   */
  static MemoryJarLoader of(String jarName, byte[] bytes, ClassLoader parent) throws IOException {
    Map<String, byte[]> entries = new HashMap<>();
    long total = 0;
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if (entry.isDirectory()) {
          continue;
        }
        byte[] content = zip.readNBytes(MAX_ENTRY_BYTES + 1);
        if (content.length > MAX_ENTRY_BYTES) {
          throw new IOException("an entry of the JAR is too large");
        }
        total += content.length;
        if (total > MAX_TOTAL_BYTES) {
          throw new IOException("the JAR is too large");
        }
        entries.putIfAbsent(entry.getName(), content);
      }
    }
    return new MemoryJarLoader(jarName, Map.copyOf(entries), parent, codeSource(jarName));
  }

  /**
   * A resource of the JAR.
   *
   * @param name the entry name
   * @return its bytes, or {@code null} if the JAR has no such entry
   */
  byte @Nullable [] entry(String name) {
    return entries.get(name);
  }

  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    byte[] bytes = entries.get(name.replace('.', '/') + ".class");
    if (bytes == null) {
      throw new ClassNotFoundException(name);
    }
    int dot = name.lastIndexOf('.');
    if (dot > 0) {
      String pkg = name.substring(0, dot);
      if (getDefinedPackage(pkg) == null) {
        try {
          definePackage(pkg, null, null, null, null, null, null, null);
        } catch (IllegalArgumentException e) {
          // defined concurrently by another thread
        }
      }
    }
    return defineClass(name, bytes, 0, bytes.length, domain);
  }

  @Override
  protected @Nullable URL findResource(String name) {
    if (!entries.containsKey(name)) {
      return null;
    }
    try {
      return location(jarName, name, handler);
    } catch (IOException e) {
      return null;
    }
  }

  @Override
  protected Enumeration<URL> findResources(String name) {
    URL url = findResource(name);
    return Collections.enumeration(url == null ? List.of() : List.of(url));
  }

  /** A {@code file:} URL naming the JAR, for stack traces and the code source only. */
  private static @Nullable URL codeSource(String jarName) {
    try {
      return new URI("file", null, "/ofe-plugin/" + jarName, null).toURL();
    } catch (URISyntaxException | IOException | IllegalArgumentException e) {
      return null;
    }
  }

  private static URL location(String jarName, String entry, URLStreamHandler handler)
      throws IOException {
    try {
      URI uri = new URI("ofe-plugin", jarName, "/" + entry, null);
      return URL.of(uri, handler);
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw new IOException("no URL for the entry", e);
    }
  }

  /** Opens the entries of this JAR, and only those. */
  private final class Handler extends URLStreamHandler {
    @Override
    protected URLConnection openConnection(URL url) throws IOException {
      String path = url.getPath();
      String name = path.startsWith("/") ? path.substring(1) : path;
      byte[] bytes = entries.get(name);
      if (bytes == null) {
        throw new IOException("no such entry");
      }
      return new URLConnection(url) {
        @Override
        public void connect() {
          connected = true;
        }

        @Override
        public InputStream getInputStream() {
          return new ByteArrayInputStream(bytes);
        }

        @Override
        public long getContentLengthLong() {
          return bytes.length;
        }
      };
    }
  }
}
