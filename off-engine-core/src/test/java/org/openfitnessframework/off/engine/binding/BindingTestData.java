package org.openfitnessframework.off.engine.binding;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.jose.ReportSigner;
import org.openfitnessframework.off.core.jose.SoftwareSigner;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.FitnessReport;
import org.openfitnessframework.off.core.model.FitnessReportCredential;

/**
 * Test documents built at test time from the unsigned OFF 0.3 Appendix A examples: reports (decoded
 * and signed with a freshly generated key), evaluation requests and decisions. No key, token or JWS
 * is committed.
 */
public final class BindingTestData {

  private static final String DIR = "/binding/";

  private BindingTestData() {}

  /**
   * Returns an asset binding with example ids.
   *
   * @param kind the digest kind
   * @param digest the digest
   * @return the binding
   */
  public static AssetBinding binding(DigestKind kind, Digest digest) {
    return new AssetBinding(
        "https://data.example.org/buildings",
        "https://data.example.org/buildings/geopackage",
        "https://data.example.org/buildings/snapshots/1",
        kind,
        digest);
  }

  /**
   * Returns the JCS bytes of a binding document.
   *
   * @param binding the binding
   * @return the bytes
   */
  public static byte[] bindingJson(AssetBinding binding) {
    return Jcs.write(binding).value();
  }

  /**
   * Returns the decoded report credential (JCS) with the given subject.
   *
   * @param subject the subject
   * @return the credential bytes
   */
  public static byte[] reportJson(AssetBinding subject) {
    return Jcs.write(credential(subject)).value();
  }

  /**
   * Returns the report with the given subject as compact JWS, signed with a new P-256 key.
   *
   * @param subject the subject
   * @return the JWS bytes
   */
  public static byte[] reportJws(AssetBinding subject) {
    return ReportSigner.sign(
        credential(subject), "https://validator.example/issuer#key-1", signer());
  }

  /**
   * Returns an evaluation request (JCS) with the given subject.
   *
   * @param subject the subject
   * @return the request bytes
   */
  public static byte[] requestJson(AssetBinding subject) {
    EvaluationRequest template =
        EvaluationRequest.read(resource("appendix-a-request.json")).value();
    EvaluationRequest request =
        EvaluationRequest.builder()
            .id(template.id())
            .subject(subject)
            .scope(template.scope())
            .purpose(template.purpose())
            .profile(template.profile())
            .trustPolicy(template.trustPolicy())
            .evaluatedAt(template.evaluatedAt())
            .reportResources(template.reportResources())
            .requiredExtensions(template.requiredExtensions())
            .build()
            .value();
    return Jcs.write(request).value();
  }

  /**
   * Returns a decision (JCS) that pins the given request bytes.
   *
   * @param request the request bytes the decision pins
   * @return the decision bytes
   */
  public static byte[] decisionJson(byte[] request) {
    FitnessDecision template = FitnessDecision.read(resource("appendix-a-decision.json")).value();
    FitnessDecision decision =
        FitnessDecision.builder()
            .id(template.id())
            .request(new ArtifactRef(template.request().id(), Digests.sha256(request)))
            .evaluator(template.evaluator())
            .decidedAt(template.decidedAt())
            .evaluationStatus(template.evaluationStatus())
            .result(template.result())
            .requirementResults(template.requirementResults())
            .errors(template.errors())
            .limitations(template.limitations())
            .build()
            .value();
    return Jcs.write(decision).value();
  }

  /**
   * Returns the id of the decisions built by {@link #decisionJson}.
   *
   * @return the decision id
   */
  public static String decisionId() {
    return FitnessDecision.read(resource("appendix-a-decision.json")).value().id();
  }

  private static FitnessReportCredential credential(AssetBinding subject) {
    FitnessReportCredential template =
        FitnessReportCredential.read(resource("appendix-a-report.credential.json")).value();
    FitnessReport r = template.offReport();
    FitnessReport report =
        FitnessReport.builder()
            .subject(subject)
            .scope(r.scope())
            .coverage(r.coverage())
            .issuedAt(r.issuedAt())
            .assessment(r.assessment())
            .assertions(r.assertions())
            .evidence(r.evidence())
            .requiredExtensions(r.requiredExtensions())
            .corrects(r.corrects())
            .build()
            .value();
    return FitnessReportCredential.builder()
        .id(template.id())
        .issuer(template.issuer())
        .validFrom(template.validFrom())
        .validUntil(template.validUntil())
        .offReport(report)
        .build()
        .value();
  }

  private static SoftwareSigner signer() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      return SoftwareSigner.fromPkcs8(generator.generateKeyPair().getPrivate().getEncoded());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Reads a test resource of this package.
   *
   * @param name the file name under {@code /binding/}
   * @return the bytes
   */
  public static byte[] resource(String name) {
    try (InputStream in = BindingTestData.class.getResourceAsStream(DIR + name)) {
      if (in == null) {
        throw new IllegalStateException("missing test resource " + name);
      }
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
