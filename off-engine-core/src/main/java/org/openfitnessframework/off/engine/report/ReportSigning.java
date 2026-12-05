package org.openfitnessframework.off.engine.report;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.Signer;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.produce.IssuedReport;
import org.openfitnessframework.off.core.produce.ReportIssuer;
import org.openfitnessframework.off.engine.keys.SigningKey;

/**
 * The one signing path of the OFE: builds the {@code FitnessReportCredential} around a report body
 * (OFF 0.3 §6.1), signs it as compact ES256 JWS with the protected header {@code
 * {"alg":"ES256","typ":"vc+jwt","cty":"vc","kid":…}} (§8.1) through off-core's {@link
 * ReportIssuer}, and verifies the result with the public key before anyone sees it. {@code ofe
 * assess} (PROJ-7) and {@code ofe conformance sign} (PROJ-10) both sign through this class.
 *
 * <p>Stateless and thread-safe.
 */
public final class ReportSigning {

  private ReportSigning() {}

  /**
   * Builds and signs a credential without verifying it (used to measure the signing input).
   *
   * @param body the report body
   * @param reportId the report id, an HTTPS URI without fragment; also its retrieval id
   * @param issuer the issuer, an HTTPS URI
   * @param validFrom the start of validity
   * @param validUntil the end of validity, or {@code null} for none
   * @param signer the signer
   * @param kid the key id for the protected header, an HTTPS URI
   * @return the issued report, or the violations of building the credential
   * @throws IllegalArgumentException if {@code reportId} or {@code kid} is not acceptable to
   *     off-core
   */
  public static Validation<IssuedReport> issue(
      FitnessReport body,
      String reportId,
      String issuer,
      Instant validFrom,
      @Nullable Instant validUntil,
      Signer signer,
      String kid) {
    return ReportIssuer.issue(body, reportId, issuer, validFrom, validUntil, signer, kid, reportId);
  }

  /**
   * Builds, signs and self-verifies a credential with a loaded signing key.
   *
   * @param body the report body
   * @param reportId the report id, an HTTPS URI without fragment; also its retrieval id
   * @param issuer the issuer, an HTTPS URI
   * @param validFrom the start of validity
   * @param validUntil the end of validity, or {@code null} for none
   * @param key the signing key; its {@code kid} goes into the protected header
   * @return the issued report, or the violations of building the credential
   * @throws IllegalArgumentException if {@code reportId} or the key's {@code kid} is not acceptable
   *     to off-core
   * @throws IllegalStateException if the signed report does not verify with the key's public key
   */
  public static Validation<IssuedReport> sign(
      FitnessReport body,
      String reportId,
      String issuer,
      Instant validFrom,
      @Nullable Instant validUntil,
      SigningKey key) {
    Objects.requireNonNull(key, "key");
    Validation<IssuedReport> issued =
        issue(body, reportId, issuer, validFrom, validUntil, key.signer(), key.kid());
    if (!issued.isValid()) {
      return issued;
    }
    IssuedReport report = issued.value();
    Validation<VerifiedReport> verified =
        ReportVerifier.verify(
            report.jws(), InMemoryKeyLookup.of(issuer, key.kid(), key.publicKey()));
    if (!verified.isValid() || !verified.value().credential().equals(report.credential())) {
      throw new IllegalStateException(
          "the signed report does not verify with the public key of the signing key");
    }
    return issued;
  }
}
