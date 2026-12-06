package org.openfitnessframework.off.engine.publish;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.EvidenceItem;
import org.openfitnessframework.off.core.model.FitnessReportCredential;
import org.openfitnessframework.off.engine.Checked;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.evidence.EvidenceStore;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * What one publication sends (PROJ-17 AC-6): the report's exact JWS bytes and every distinct
 * evidence file the report lists, found in an evidence directory as {@code <sha256-hex>} with its
 * sidecar {@code <sha256-hex>.json} (PROJ-8).
 */
public final class ReportParts {

  /** Upper limit of a sidecar's size. */
  static final long MAX_SIDECAR_BYTES = 64 * 1024;

  private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");
  private static final ObjectMapper JSON = JsonMapper.builder().build();

  /**
   * One evidence file of the report.
   *
   * @param sha256 the pinned SHA-256 hex
   * @param href the {@code href} of the evidence item in the report
   * @param file the file {@code <dir>/<sha256-hex>}, or {@code null} without an evidence directory
   */
  public record Evidence(String sha256, String href, @Nullable Path file) {
    /** Checks the components. */
    public Evidence {
      Objects.requireNonNull(sha256, "sha256");
      Objects.requireNonNull(href, "href");
    }

    /**
     * The sidecar {@code <dir>/<sha256-hex>.json}.
     *
     * @return the sidecar, or {@code null} without an evidence directory
     */
    public @Nullable Path sidecar() {
      Path f = file;
      return f == null ? null : f.resolveSibling(f.getFileName() + EvidenceStore.SIDECAR_SUFFIX);
    }
  }

  private final byte[] jws;
  private final String digest;
  private final String reportId;
  private final List<Evidence> evidence;

  /**
   * Creates the parts.
   *
   * @param jws the compact JWS, exactly as it is sent
   * @param digest the SHA-256 hex of the JWS
   * @param reportId the credential {@code id}
   * @param evidence the distinct evidence files, in the report's order
   */
  public ReportParts(byte[] jws, String digest, String reportId, List<Evidence> evidence) {
    this.jws = jws.clone();
    this.digest = Objects.requireNonNull(digest, "digest");
    this.reportId = Objects.requireNonNull(reportId, "reportId");
    this.evidence = List.copyOf(evidence);
  }

  /**
   * The compact JWS, exactly as it is sent.
   *
   * @return a copy of the bytes
   */
  public byte[] jws() {
    return jws.clone();
  }

  /**
   * The SHA-256 hex of the JWS.
   *
   * @return the digest
   */
  public String digest() {
    return digest;
  }

  /**
   * The credential {@code id}.
   *
   * @return the report id
   */
  public String reportId() {
    return reportId;
  }

  /**
   * The distinct evidence files, in the report's order.
   *
   * @return the evidence files
   */
  public List<Evidence> evidence() {
    return evidence;
  }

  /**
   * Reads a report: a compact JWS (trailing whitespace is dropped, a JWS never contains any) whose
   * payload off-core reads as a fitness report credential. The signature is not verified (the OFC
   * does that).
   *
   * @param bytes the file content
   * @param evidenceDirectory the evidence directory, or {@code null}
   * @return the parts, or {@link OfeCode#INVALID_REPORT}
   */
  public static Checked<ReportParts> read(byte[] bytes, @Nullable Path evidenceDirectory) {
    int end = bytes.length;
    while (end > 0 && isWhitespace(bytes[end - 1])) {
      end--;
    }
    String text = new String(bytes, 0, end, StandardCharsets.US_ASCII);
    String[] segments = text.split("\\.", -1);
    if (segments.length != 3
        || !BASE64URL.matcher(segments[0]).matches()
        || !BASE64URL.matcher(segments[1]).matches()
        || !BASE64URL.matcher(segments[2]).matches()) {
      return Checked.failed(
          OfeCode.INVALID_REPORT,
          "report",
          "the report is not a compact JWS (three base64url parts separated by dots)");
    }
    byte[] payload;
    try {
      payload = Base64.getUrlDecoder().decode(segments[1]);
    } catch (IllegalArgumentException e) {
      return Checked.failed(
          OfeCode.INVALID_REPORT, "report", "the JWS payload is not valid base64url");
    }
    Validation<FitnessReportCredential> credential = FitnessReportCredential.read(payload);
    if (!credential.isValid()) {
      List<String> codes = new ArrayList<>();
      for (Violation v : credential.violations()) {
        codes.add(v.code() + (v.pointer().isEmpty() ? "" : " at " + v.pointer()));
      }
      return Checked.failed(
          OfeCode.INVALID_REPORT,
          "report",
          "the JWS payload is not a fitness report credential: " + String.join(", ", codes));
    }
    byte[] jws = text.getBytes(StandardCharsets.US_ASCII);
    Map<String, Evidence> distinct = new LinkedHashMap<>();
    for (EvidenceItem item : credential.value().offReport().evidence()) {
      String hex = item.resource().digest().value();
      distinct.putIfAbsent(
          hex,
          new Evidence(
              hex, item.href(), evidenceDirectory == null ? null : evidenceDirectory.resolve(hex)));
    }
    return Checked.ok(
        new ReportParts(
            jws,
            Digests.sha256(jws).value(),
            credential.value().id(),
            List.copyOf(distinct.values())));
  }

  /**
   * Checks before anything is sent (AC-15) that every evidence file is present with the pinned
   * digest and has a sidecar with a {@code mediaType}.
   *
   * @return one problem per gap ({@link OfeCode#EVIDENCE_MISSING}, {@link
   *     OfeCode#EVIDENCE_DIGEST_MISMATCH}, {@link OfeCode#EVIDENCE_SIDECAR_INVALID}), empty when
   *     complete
   */
  public List<Problem> gaps() {
    List<Problem> problems = new ArrayList<>();
    for (Evidence e : evidence) {
      String source = "evidence sha-256 " + e.sha256();
      Path file = e.file();
      if (file == null) {
        problems.add(
            new Problem(
                OfeCode.EVIDENCE_MISSING,
                source,
                "the report lists this evidence file; give the directory with --evidence-dir"));
        continue;
      }
      byte[] bytes;
      try {
        bytes = read(file);
      } catch (IOException e1) {
        problems.add(
            new Problem(
                OfeCode.EVIDENCE_MISSING,
                source,
                "the evidence file " + file + " does not exist or cannot be read"));
        continue;
      }
      if (!Digests.sha256(bytes).value().equals(e.sha256())) {
        problems.add(
            new Problem(
                OfeCode.EVIDENCE_DIGEST_MISMATCH,
                source,
                "the evidence file " + file + " does not match the digest the report pins"));
        continue;
      }
      if (mediaType(e) == null) {
        problems.add(
            new Problem(
                OfeCode.EVIDENCE_SIDECAR_INVALID,
                source,
                "the sidecar " + e.sidecar() + " is missing or has no mediaType"));
      }
    }
    return problems;
  }

  /**
   * Reads an evidence file (or a report) with a sanity check that it is a regular file.
   *
   * @param file the file
   * @return the bytes
   * @throws IOException if it is missing or cannot be read ({@link NoSuchFileException} when it is
   *     not a regular file)
   */
  static byte[] read(Path file) throws IOException {
    if (!Files.isRegularFile(file)) {
      throw new NoSuchFileException(file.toString());
    }
    return Files.readAllBytes(file);
  }

  /**
   * The {@code mediaType} of an evidence file's sidecar.
   *
   * @param evidence the evidence file
   * @return the media type, or {@code null} when the sidecar is missing, unreadable or has none
   */
  static @Nullable String mediaType(Evidence evidence) {
    Path sidecar = evidence.sidecar();
    if (sidecar == null) {
      return null;
    }
    try {
      if (!Files.isRegularFile(sidecar) || Files.size(sidecar) > MAX_SIDECAR_BYTES) {
        return null;
      }
      JsonNode node = JSON.readTree(Files.readAllBytes(sidecar));
      JsonNode type = node == null ? null : node.get("mediaType");
      return type != null && type.isString() && !type.asString().isBlank() ? type.asString() : null;
    } catch (IOException | JacksonException e) {
      return null;
    }
  }

  private static boolean isWhitespace(byte b) {
    return b == ' ' || b == '\n' || b == '\r' || b == '\t';
  }
}
