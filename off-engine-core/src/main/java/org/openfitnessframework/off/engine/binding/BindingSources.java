package org.openfitnessframework.off.engine.binding;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.EvaluationRequest;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.model.FitnessReportCredential;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;

/**
 * Reads the asset binding to verify against from a binding document, a fitness report or an
 * evaluation request (optionally pinned by a decision). All documents are read with off-core's
 * strict readers; their violation codes and JSON Pointers are passed on unchanged.
 *
 * <p>No signature is verified: a report's {@code subject} is taken as it is, and the result says so
 * ({@link BindingSource#signatureVerified()} is {@code false}). The verified chain for consumers is
 * an evaluation request pinned by a decision.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.4, §6.1,
 *     §9, §11</a>
 */
public final class BindingSources {

  private BindingSources() {}

  /**
   * Reads an asset binding document.
   *
   * @param bytes the document (JSON)
   * @return the source or the violations (input {@code binding})
   */
  public static EngineValidation<BindingSource> fromBinding(byte[] bytes) {
    Objects.requireNonNull(bytes, "bytes");
    Validation<JsonValue> tree = OffJson.parse(bytes);
    Validation<AssetBinding> binding =
        tree.isValid() ? AssetBinding.read(tree.value()) : Validation.invalid(tree.violations());
    return EngineValidation.of(binding, EngineViolation.BINDING)
        .map(b -> new BindingSource(b, BindingSource.Kind.BINDING, false, null));
  }

  /**
   * Reads a fitness report and takes its {@code offReport.subject}. The report is either a compact
   * JWS (its signature is <em>not</em> verified) or its decoded JSON payload, the credential.
   *
   * <p>Violation codes: {@code MALFORMED_JWS} for a JWS that is not three non-empty base64url
   * parts, and the codes of off-core's {@link FitnessReportCredential} reader.
   *
   * @param bytes the compact JWS or the credential JSON; trailing whitespace of a JWS is ignored
   * @return the source or the violations (input {@code report})
   */
  public static EngineValidation<BindingSource> fromReport(byte[] bytes) {
    Objects.requireNonNull(bytes, "bytes");
    byte[] payload;
    if (startsLikeJson(bytes)) {
      payload = bytes;
    } else {
      EngineValidation<byte[]> decoded = jwsPayload(bytes);
      if (!decoded.isValid()) {
        return EngineValidation.invalid(decoded.violations());
      }
      payload = decoded.value();
    }
    return EngineValidation.of(FitnessReportCredential.read(payload), EngineViolation.REPORT)
        .map(c ->
            new BindingSource(c.offReport().subject(), BindingSource.Kind.REPORT, false, null));
  }

  /**
   * Reads an evaluation request and takes its {@code subject}. With a decision, the SHA-256 of
   * exactly the request bytes must equal the decision's {@code request.digest}.
   *
   * @param request the evaluation request (JSON)
   * @param decision the fitness decision (JSON), or {@code null}
   * @return the source or the violations (inputs {@code request}, {@code decision}); {@code
   *     REQUEST_NOT_PINNED} if the request is not the one the decision pinned
   */
  public static EngineValidation<BindingSource> fromRequest(
      byte[] request, byte @Nullable [] decision) {
    Objects.requireNonNull(request, "request");
    EngineValidation<EvaluationRequest> req =
        EngineValidation.of(EvaluationRequest.read(request), EngineViolation.REQUEST);
    EngineValidation<FitnessDecision> dec =
        decision == null
            ? null
            : EngineValidation.of(FitnessDecision.read(decision), EngineViolation.DECISION);
    List<EngineViolation> violations = new ArrayList<>(req.violations());
    if (dec != null) {
      violations.addAll(dec.violations());
    }
    if (!violations.isEmpty()) {
      return EngineValidation.invalid(violations);
    }
    AssetBinding subject = req.value().subject();
    if (dec == null) {
      return EngineValidation.valid(
          new BindingSource(subject, BindingSource.Kind.REQUEST, false, null));
    }
    FitnessDecision d = dec.value();
    String actual = Digests.sha256(request).value();
    if (!actual.equals(d.request().digest().value())) {
      return EngineValidation.invalid(
          EngineViolation.of(
              BindingCode.REQUEST_NOT_PINNED,
              EngineViolation.REQUEST,
              "",
              "the SHA-256 of the request ("
                  + actual
                  + ") differs from request.digest of the decision ("
                  + d.request().digest().value()
                  + ")"));
    }
    return EngineValidation.valid(
        new BindingSource(subject, BindingSource.Kind.REQUEST, false, d.id()));
  }

  private static boolean startsLikeJson(byte[] bytes) {
    for (byte b : bytes) {
      if (b == ' ' || b == '\t' || b == '\r' || b == '\n') {
        continue;
      }
      return b == '{';
    }
    return false;
  }

  /** Extracts the payload of a compact JWS without verifying anything but its form. */
  private static EngineValidation<byte[]> jwsPayload(byte[] bytes) {
    int end = bytes.length;
    while (end > 0 && (bytes[end - 1] == '\n' || bytes[end - 1] == '\r' || bytes[end - 1] == ' ')) {
      end--;
    }
    String jws = new String(bytes, 0, end, StandardCharsets.ISO_8859_1);
    String[] parts = jws.split("\\.", -1);
    if (parts.length != 3) {
      return malformed("a JWS must have exactly three parts separated by '.'");
    }
    for (String part : parts) {
      if (part.isEmpty()) {
        return malformed("a part of the JWS is empty");
      }
      if (!part.chars().allMatch(BindingSources::base64Url)) {
        return malformed("a part of the JWS is not base64url without padding");
      }
    }
    try {
      return EngineValidation.valid(Base64.getUrlDecoder().decode(parts[1]));
    } catch (IllegalArgumentException e) {
      return malformed("the payload part is not canonical base64url without padding");
    }
  }

  private static boolean base64Url(int c) {
    return (c >= 'A' && c <= 'Z')
        || (c >= 'a' && c <= 'z')
        || (c >= '0' && c <= '9')
        || c == '-'
        || c == '_';
  }

  private static EngineValidation<byte[]> malformed(String message) {
    return EngineValidation.invalid(
        new EngineViolation(
            ViolationCode.MALFORMED_JWS.name(), EngineViolation.REPORT, "", message));
  }
}
