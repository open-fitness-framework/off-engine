package org.openfitnessframework.off.engine.publish;

import java.net.URI;
import java.net.URISyntaxException;

/** URLs as they may be logged: scheme, host, port and path only (PROJ-15, PROJ-17 AC-19). */
public final class LogUrls {

  private LogUrls() {}

  /**
   * The loggable form of a URL.
   *
   * @param url the URL
   * @return {@code scheme://host[:port]path}, or {@code (invalid URL)}
   */
  public static String of(String url) {
    try {
      URI uri = new URI(url);
      if (uri.getScheme() == null || uri.getRawAuthority() == null) {
        return "(invalid URL)";
      }
      String host = uri.getHost() == null ? "" : uri.getHost();
      String port = uri.getPort() < 0 ? "" : ":" + uri.getPort();
      String path = uri.getRawPath() == null ? "" : uri.getRawPath();
      return uri.getScheme() + "://" + host + port + path;
    } catch (URISyntaxException e) {
      return "(invalid URL)";
    }
  }
}
