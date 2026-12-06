package org.openfitnessframework.off.engine.server;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;

/**
 * Where the issuer's JWKS and the evidence files are served (PROJ-13 AC-17, AC-18, EC-7): below
 * {@code publicBaseUrl}, a URL's path relative to it becomes the service's path. The JWKS is always
 * at {@value #WELL_KNOWN_JWKS}.
 *
 * @param issuerPath the path the JWKS is also served at, because the issuer lies under {@code
 *     publicBaseUrl}; {@code null} otherwise (the operator hosts the JWKS at the issuer URI)
 * @param evidencePrefix the path prefix of evidence files (ending with {@code /}), because {@code
 *     evidenceBaseUrl} lies under {@code publicBaseUrl}; {@code null} otherwise
 */
public record ServicePaths(@Nullable String issuerPath, @Nullable String evidencePrefix) {

  /** The JWKS path that is always served. */
  public static final String WELL_KNOWN_JWKS = "/.well-known/jwks.json";

  /** The paths of the API; the issuer and evidence paths must not collide with them. */
  public static final List<String> API_PATHS =
      List.of("/v1", "/livez", "/readyz", "/openapi.json", WELL_KNOWN_JWKS);

  /**
   * Works out the paths.
   *
   * @param publicBaseUrl the public base URL, or {@code null}
   * @param issuer the issuer URI
   * @param evidenceBaseUrl the evidence base URL, or {@code null} with evidence off
   * @return the paths, or {@link OfeCode#PATH_COLLISION} when the issuer's or the evidence path
   *     collides with an API path or with each other
   */
  public static Checked<ServicePaths> from(
      @Nullable URI publicBaseUrl, String issuer, @Nullable String evidenceBaseUrl) {
    if (publicBaseUrl == null) {
      return Checked.ok(new ServicePaths(null, null));
    }
    String issuerPath = below(publicBaseUrl, issuer);
    if (issuerPath != null) {
      if (issuerPath.endsWith("/") && issuerPath.length() > 1) {
        issuerPath = issuerPath.substring(0, issuerPath.length() - 1);
      }
      if (issuerPath.equals(WELL_KNOWN_JWKS)) {
        issuerPath = null;
      } else if (collides(issuerPath) || !servable(issuerPath)) {
        return Checked.failed(
            OfeCode.PATH_COLLISION,
            "configuration",
            "the issuer's path "
                + issuerPath
                + " below publicBaseUrl collides with a path of the API ("
                + String.join(", ", API_PATHS)
                + ") or cannot be served; choose another issuer URI");
      }
    }
    String evidencePrefix = evidenceBaseUrl == null ? null : below(publicBaseUrl, evidenceBaseUrl);
    if (evidencePrefix != null) {
      String trimmed = evidencePrefix.substring(0, evidencePrefix.length() - 1);
      boolean clash =
          evidencePrefix.equals("/")
              || collides(trimmed)
              || !servable(evidencePrefix)
              || (issuerPath != null
                  && (issuerPath.equals(trimmed) || issuerPath.startsWith(evidencePrefix)));
      if (clash) {
        return Checked.failed(
            OfeCode.PATH_COLLISION,
            "configuration",
            "the evidence path "
                + evidencePrefix
                + " below publicBaseUrl collides with a path of the API or the issuer's path;"
                + " choose another evidenceBaseUrl");
      }
    }
    return Checked.ok(new ServicePaths(issuerPath, evidencePrefix));
  }

  /** The path of {@code url} relative to {@code base} (with a leading /), or {@code null}. */
  private static @Nullable String below(URI base, String url) {
    URI u;
    try {
      u = new URI(url);
    } catch (URISyntaxException e) {
      return null;
    }
    if (!equalsIgnoreCase(base.getScheme(), u.getScheme())
        || !equalsIgnoreCase(base.getHost(), u.getHost())
        || port(base) != port(u)
        || u.getRawQuery() != null
        || u.getRawFragment() != null) {
      return null;
    }
    String basePath = base.getRawPath();
    String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
    if (path.equals(basePath.substring(0, basePath.length() - 1))) {
      return "/";
    }
    if (!path.startsWith(basePath)) {
      return null;
    }
    return "/" + path.substring(basePath.length());
  }

  private static boolean equalsIgnoreCase(@Nullable String a, @Nullable String b) {
    return a != null && b != null && a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
  }

  private static int port(URI uri) {
    if (uri.getPort() >= 0) {
      return uri.getPort();
    }
    return "http".equalsIgnoreCase(uri.getScheme()) ? 80 : 443;
  }

  private static boolean collides(String path) {
    for (String api : API_PATHS) {
      if (path.equals(api) || path.startsWith(api + "/")) {
        return true;
      }
    }
    return false;
  }

  private static boolean servable(String path) {
    return path.chars().noneMatch(c -> c == '{' || c == '}' || c == '<' || c == '>' || c == '*');
  }
}
