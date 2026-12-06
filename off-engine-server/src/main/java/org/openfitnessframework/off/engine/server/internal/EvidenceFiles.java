package org.openfitnessframework.off.engine.server.internal;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Serves the evidence files of the store (PROJ-13 AC-18, PROJ-8): {@code <evidence
 * directory>/<sha256 hex>} with the media type of its sidecar, {@code ETag} = the digest and an
 * immutable cache header. Each file is hashed before it is sent; a file that no longer matches its
 * name is never served ({@code 500 EVIDENCE_STORE_CORRUPT}).
 */
public final class EvidenceFiles {

  /** The cache header of evidence files: content-addressed, so they never change. */
  public static final String IMMUTABLE = "public, max-age=31536000, immutable";

  private static final Logger LOG = LoggerFactory.getLogger(EvidenceFiles.class);
  private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");

  private final Path directory;

  /**
   * Creates the endpoint.
   *
   * @param directory the evidence directory ({@code <data directory>/evidence})
   */
  public EvidenceFiles(Path directory) {
    this.directory = Objects.requireNonNull(directory, "directory");
  }

  /**
   * Serves one file.
   *
   * @param ctx the context
   * @param sha256 the requested digest
   * @throws ApiException {@code 404 NOT_FOUND} for an unknown digest, {@code 500
   *     EVIDENCE_STORE_CORRUPT} for a file that does not match its digest
   */
  public void serve(Context ctx, String sha256) {
    if (!HEX.matcher(sha256).matches()) {
      throw new ApiException(ServiceCode.NOT_FOUND, "no such evidence file");
    }
    Path file = directory.resolve(sha256);
    Path sidecar = directory.resolve(sha256 + EvidenceStore.SIDECAR_SUFFIX);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS)) {
      throw new ApiException(ServiceCode.NOT_FOUND, "no such evidence file");
    }
    try {
      String mediaType = mediaType(Files.readAllBytes(sidecar));
      if (!sha256(file).equals(sha256)) {
        LOG.error("evidence.corrupt: stored file sha-256 {} does not match its digest", sha256);
        throw new ApiException(
            ServiceCode.EVIDENCE_STORE_CORRUPT, "the stored evidence file is damaged");
      }
      ctx.status(HttpStatus.OK)
          .header("ETag", "\"" + sha256 + "\"")
          .header("Cache-Control", IMMUTABLE)
          .contentType(mediaType)
          .result(Files.newInputStream(file));
    } catch (IOException e) {
      throw new UncheckedIOException("evidence file cannot be read", e);
    }
  }

  private static String mediaType(byte[] sidecar) throws IOException {
    Validation<JsonValue> json = OffJson.parse(sidecar);
    if (json.isValid()
        && json.value() instanceof JsonObject object
        && object.get("mediaType").orElse(null) instanceof JsonString type
        && !type.value().isBlank()
        && type.value().chars().noneMatch(c -> c < 0x20 || c > 0x7e)) {
      return type.value();
    }
    throw new IOException("invalid evidence sidecar");
  }

  private static String sha256(Path file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    try (InputStream in = Files.newInputStream(file)) {
      byte[] buffer = new byte[64 * 1024];
      int n;
      while ((n = in.read(buffer)) >= 0) {
        digest.update(buffer, 0, n);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }
}
