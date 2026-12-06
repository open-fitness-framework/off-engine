package org.openfitnessframework.off.engine.publish;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.openfitnessframework.off.core.canon.Digests;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reports for the publishing tests, made at test time: the Appendix A credential of the test data
 * with a fresh id and the given evidence files, wrapped in a compact JWS whose signature is random
 * bytes (nobody verifies it here; the OFC would). Evidence files are written as {@code
 * <sha256-hex>} with a {@code <sha256-hex>.json} sidecar, as the evidence store does.
 */
public final class TestReports {

  private static final SecureRandom RANDOM = new SecureRandom();

  private TestReports() {}

  /**
   * One evidence file.
   *
   * @param content the bytes
   * @param mediaType the media type (in the report and the sidecar)
   */
  @SuppressWarnings("ArrayRecordComponent") // test data, never mutated
  public record EvidenceFile(byte[] content, String mediaType) {
    /**
     * The SHA-256 hex of the content.
     *
     * @return the digest
     */
    public String sha256() {
      return Digests.sha256(content).value();
    }
  }

  /**
   * An evidence file with text content.
   *
   * @param text the content (UTF-8)
   * @param mediaType the media type
   * @return the file
   */
  public static EvidenceFile evidence(String text, String mediaType) {
    return new EvidenceFile(text.getBytes(StandardCharsets.UTF_8), mediaType);
  }

  /**
   * A compact JWS of a report listing the evidence files, their {@code href}s below {@code
   * evidenceBase}.
   *
   * @param evidenceBase the base of the evidence links, ending with {@code /}
   * @param files the evidence files
   * @return the JWS bytes
   */
  public static byte[] jws(String evidenceBase, List<EvidenceFile> files) {
    ObjectNode credential;
    try (InputStream in =
        TestReports.class.getResourceAsStream("/binding/appendix-a-report.credential.json")) {
      if (in == null) {
        throw new IllegalStateException("the Appendix A credential is missing");
      }
      credential = (ObjectNode) OfcContract.JSON.readTree(in);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    credential.put("id", "https://validator.example/reports/" + UUID.randomUUID());
    ObjectNode report = (ObjectNode) credential.path("credentialSubject").path("offReport");
    ArrayNode items = report.putArray("evidence");
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < files.size(); i++) {
      EvidenceFile file = files.get(i);
      String id = "e" + i;
      ids.add(id);
      ObjectNode item = items.addObject();
      item.put("id", id);
      ObjectNode resource = item.putObject("resource");
      resource.put("id", evidenceBase + file.sha256());
      ObjectNode digest = resource.putObject("digest");
      digest.put("algorithm", "sha-256");
      digest.put("value", file.sha256());
      item.put("href", evidenceBase + file.sha256());
      item.put("mediaType", file.mediaType());
      item.put("role", "log");
    }
    for (var assertion : report.path("assertions")) {
      ArrayNode refs = ((ObjectNode) assertion).putArray("evidence");
      ids.forEach(refs::add);
    }
    String header =
        "{\"alg\":\"ES256\",\"kid\":\"https://validator.example/issuer#test\",\"typ\":\"vc+jwt\"}";
    byte[] signature = new byte[64];
    RANDOM.nextBytes(signature);
    Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
    String jws =
        b64.encodeToString(header.getBytes(StandardCharsets.UTF_8))
            + "."
            + b64.encodeToString(OfcContract.JSON.writeValueAsBytes(credential))
            + "."
            + b64.encodeToString(signature);
    return jws.getBytes(StandardCharsets.US_ASCII);
  }

  /**
   * Writes evidence files with their sidecars into a directory.
   *
   * @param dir the directory (created)
   * @param files the files
   * @throws IOException if writing fails
   */
  public static void writeEvidence(Path dir, List<EvidenceFile> files) throws IOException {
    Files.createDirectories(dir);
    for (EvidenceFile file : files) {
      Files.write(dir.resolve(file.sha256()), file.content());
      Files.writeString(
          dir.resolve(file.sha256() + ".json"),
          "{\"mediaType\":\"" + file.mediaType() + "\",\"size\":" + file.content().length + "}");
    }
  }

  /**
   * Writes a token file with mode {@code 0600} (where POSIX permissions exist).
   *
   * @param file the file
   * @param token the token
   * @return the file
   * @throws IOException if writing fails
   */
  public static Path tokenFile(Path file, String token) throws IOException {
    Files.writeString(file, token + "\n");
    try {
      Files.setPosixFilePermissions(
          file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
    } catch (UnsupportedOperationException e) {
      // not a POSIX file system: no permission check either
    }
    return file;
  }
}
