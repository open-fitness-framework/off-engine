package org.openfitnessframework.off.engine.download.internal;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.OfeCode;

/**
 * A download URL taken apart: scheme, host (a lower-case name or a normalised IP address), port,
 * whether it carries user info, and the request target. {@link #describe()} shows only scheme, host
 * and path, as errors and logs must.
 *
 * @param scheme the scheme in lower case
 * @param host the lower-case host name, or the IP address as text (IPv6 in brackets)
 * @param address the address for an IP host, or {@code null} for a host name
 * @param port the port (443 if the URL names none)
 * @param userInfo whether the URL has user info
 * @param rawPath the raw path, at least {@code /}
 * @param rawQuery the raw query, or {@code null}
 * @param uri the parsed URI
 */
public record TargetUrl(
    String scheme,
    String host,
    @Nullable InetAddress address,
    int port,
    boolean userInfo,
    String rawPath,
    @Nullable String rawQuery,
    URI uri) {

  /** The default and only port reachable without an allowlist entry. */
  public static final int HTTPS_PORT = 443;

  private static final int MAX_PATH_DISPLAY = 200;

  /**
   * Parses a URL.
   *
   * @param text the URL
   * @param invalidCode the code for a URL that cannot be parsed
   * @return the URL
   * @throws DownloadException if it is not an absolute URL with a host and a valid port
   */
  public static TargetUrl parse(String text, OfeCode invalidCode) throws DownloadException {
    URI uri;
    try {
      uri = new URI(text);
    } catch (URISyntaxException e) {
      throw DownloadException.of(invalidCode, "the URL is not a valid URI");
    }
    return of(uri, invalidCode);
  }

  /**
   * Takes a parsed URI apart.
   *
   * @param uri the URI
   * @param invalidCode the code for a URI without host or with an invalid host or port
   * @return the URL
   * @throws DownloadException if it is not an absolute URL with a host and a valid port
   */
  public static TargetUrl of(URI uri, OfeCode invalidCode) throws DownloadException {
    String scheme = uri.getScheme();
    String authority = uri.getRawAuthority();
    if (scheme == null || authority == null || uri.isOpaque()) {
      throw DownloadException.of(invalidCode, "the URL has no scheme or no host");
    }
    String lowerScheme = scheme.toLowerCase(Locale.ROOT);
    boolean userInfo = false;
    int at = authority.lastIndexOf('@');
    if (at >= 0) {
      userInfo = true;
      authority = authority.substring(at + 1);
    }
    String hostText = authority;
    int port = -1;
    if (authority.startsWith("[")) {
      int close = authority.indexOf(']');
      if (close < 0) {
        throw DownloadException.of(invalidCode, "the URL has an invalid host");
      }
      hostText = authority.substring(0, close + 1);
      String rest = authority.substring(close + 1);
      if (!rest.isEmpty()) {
        port = rest.startsWith(":") ? port(rest.substring(1), invalidCode) : -2;
      }
    } else {
      int colon = authority.lastIndexOf(':');
      if (colon >= 0) {
        hostText = authority.substring(0, colon);
        port = port(authority.substring(colon + 1), invalidCode);
      }
    }
    if (port == -2) {
      throw DownloadException.of(invalidCode, "the URL has an invalid port");
    }
    InetAddress address = IpAddresses.urlHost(hostText);
    String host;
    if (address != null) {
      host = IpAddresses.display(address);
    } else {
      String name = hostText.startsWith("[") ? null : IpAddresses.hostName(hostText);
      if (name == null) {
        throw DownloadException.of(invalidCode, "the URL has an invalid host");
      }
      host = name;
    }
    String rawPath = uri.getRawPath();
    if (rawPath == null || rawPath.isEmpty()) {
      rawPath = "/";
    }
    return new TargetUrl(
        lowerScheme,
        host,
        address,
        port < 0 ? HTTPS_PORT : port,
        userInfo,
        rawPath,
        uri.getRawQuery(),
        uri);
  }

  private static int port(String text, OfeCode invalidCode) throws DownloadException {
    if (text.isEmpty()) {
      return -1; // "host:" means the default port
    }
    if (text.length() > 5 || !text.chars().allMatch(c -> c >= '0' && c <= '9')) {
      throw DownloadException.of(invalidCode, "the URL has an invalid port");
    }
    int port = Integer.parseInt(text);
    if (port < 1 || port > 65535) {
      throw DownloadException.of(invalidCode, "the URL has an invalid port");
    }
    return port;
  }

  /**
   * Resolves a redirect location against this URL.
   *
   * @param location the {@code Location} header
   * @return the target
   * @throws DownloadException {@code DOWNLOAD_FAILED} if the location is not a valid URI
   */
  public TargetUrl resolve(String location) throws DownloadException {
    URI target;
    try {
      target = uri.resolve(new URI(location.strip()));
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw DownloadException.of(
          OfeCode.DOWNLOAD_FAILED, describe() + ": the redirect location is not a valid URI");
    }
    return of(target, OfeCode.DOWNLOAD_FAILED);
  }

  /**
   * The request target: raw path and query.
   *
   * @return e.g. {@code /data/file.csv?v=2}
   */
  public String requestTarget() {
    return rawQuery == null ? rawPath : rawPath + "?" + rawQuery;
  }

  /**
   * The {@code Host} header value.
   *
   * @return the host, with the port if it is not 443
   */
  public String hostHeader() {
    return port == HTTPS_PORT ? host : host + ":" + port;
  }

  /**
   * The URL for errors and logs: scheme, host and path only (no port, user info, query or
   * fragment), the path cut to 200 characters.
   *
   * @return e.g. {@code https://data.example.org/files/a.csv}
   */
  public String describe() {
    String path = rawPath.replaceAll("\\p{Cntrl}", "?");
    if (path.length() > MAX_PATH_DISPLAY) {
      path = path.substring(0, MAX_PATH_DISPLAY) + "…";
    }
    return scheme + "://" + host + path;
  }

  /**
   * The last segment of the path, percent-decoding left out, if it is a usable file name.
   *
   * @return the segment, or {@code null}
   */
  public @Nullable String lastSegment() {
    String path = uri.getPath();
    if (path == null) {
      return null;
    }
    int slash = path.lastIndexOf('/');
    String segment = path.substring(slash + 1);
    return segment.isEmpty() ? null : segment;
  }
}
