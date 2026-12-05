package org.openfitnessframework.off.engine.e2e.appendixa;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.definition.DefinitionEntry;
import org.openfitnessframework.off.core.definition.DefinitionPlugin;
import org.openfitnessframework.off.core.definition.SupportedDefinitions;
import org.openfitnessframework.off.core.eval.EvaluationLimits;
import org.openfitnessframework.off.core.eval.Evaluator;
import org.openfitnessframework.off.core.jose.InMemoryKeyLookup;
import org.openfitnessframework.off.core.jose.P256PublicKey;
import org.openfitnessframework.off.core.jose.ReportVerifier;
import org.openfitnessframework.off.core.jose.VerifiedReport;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.core.model.FitnessDecision;
import org.openfitnessframework.off.core.resolve.InMemoryResolver;
import org.openfitnessframework.off.core.value.Timestamps;
import org.openfitnessframework.off.engine.checks.TestConfiguration;

/**
 * Verification and evaluation of an OFE report with off-core (PROJ-10 AC-5, AC-8 to AC-12): the
 * JWKS from {@code ofe keys export-jwks}, a trust policy that trusts exactly the test issuer's key
 * for both Appendix A definitions, an {@code EvaluationRequest} for the report's binding, and
 * off-core's {@link Evaluator} with the fixture definitions (the completeness definition with the
 * OFE's own definition plug-in).
 */
public final class AppendixAEvaluation {

  /** The test issuer (AC-4). */
  public static final String ISSUER = "https://issuer.test.example/ofe";

  /** The purpose of profile A.1. */
  public static final String PURPOSE = "https://purposes.example.org/3d-city-model";

  static final String POLICY_ID = "https://city.example/policies/off/ofe-test";
  static final String REQUEST_ID = "https://city.example/evaluations/appendix-a-ofe";
  static final org.openfitnessframework.off.core.model.Evaluator IDENTITY =
      new org.openfitnessframework.off.core.model.Evaluator(
          "https://city.example/off-evaluator", "off-core 0.1.0");

  private final String kid;
  private final P256PublicKey key;

  private AppendixAEvaluation(String kid, P256PublicKey key) {
    this.kid = kid;
    this.key = key;
  }

  /**
   * Reads the issuer's current key from a JWKS of {@code ofe keys export-jwks}.
   *
   * @param jwks the JWKS bytes
   * @return the evaluation setup for that key
   */
  public static AppendixAEvaluation fromJwks(byte[] jwks) {
    JsonObject set = (JsonObject) OffJson.parse(jwks).value();
    JsonArray keys = (JsonArray) Objects.requireNonNull(set.members().get("keys"));
    if (keys.elements().size() != 1) {
      throw new IllegalArgumentException("the JWKS must hold exactly the one test key");
    }
    Map<String, JsonValue> jwk = ((JsonObject) keys.elements().getFirst()).members();
    return new AppendixAEvaluation(
        text(jwk, "kid"), P256PublicKey.fromCoordinates(text(jwk, "x"), text(jwk, "y")));
  }

  private static String text(Map<String, JsonValue> members, String name) {
    return ((JsonString) Objects.requireNonNull(members.get(name), name)).value();
  }

  /**
   * The key id of the issuer key.
   *
   * @return the kid
   */
  public String kid() {
    return kid;
  }

  /**
   * Verifies the JWS with off-core's {@link ReportVerifier} against the JWKS key.
   *
   * @param jws the report
   * @return the verified report or the violations
   */
  public Validation<VerifiedReport> verify(byte[] jws) {
    return ReportVerifier.verify(jws, InMemoryKeyLookup.of(ISSUER, kid, key));
  }

  /**
   * A trust policy that trusts exactly the issuer key for both Appendix A definitions.
   *
   * @param allowedMethods the allowed methods
   * @return the policy bytes (JCS)
   */
  public byte[] trustPolicy(List<ArtifactRef> allowedMethods) {
    Map<String, JsonValue> jwk = new LinkedHashMap<>();
    jwk.put("kty", new JsonString("EC"));
    jwk.put("crv", new JsonString("P-256"));
    jwk.put("x", new JsonString(key.x()));
    jwk.put("y", new JsonString(key.y()));
    Map<String, JsonValue> trustedKey = new LinkedHashMap<>();
    trustedKey.put("id", new JsonString(kid));
    trustedKey.put("algorithm", new JsonString("ES256"));
    trustedKey.put("key", new JsonObject(jwk));
    Map<String, JsonValue> issuer = new LinkedHashMap<>();
    issuer.put("issuer", new JsonString(ISSUER));
    issuer.put("keys", new JsonArray(List.of(new JsonObject(trustedKey))));
    issuer.put(
        "allowedDefinitions",
        new JsonArray(
            List.of(
                TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY.toJson(),
                TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS.toJson())));
    Map<String, JsonValue> policy = new LinkedHashMap<>();
    policy.put("specVersion", new JsonString("0.3-draft"));
    policy.put("type", new JsonString("TrustPolicy"));
    policy.put("id", new JsonString(POLICY_ID));
    policy.put("version", new JsonString("1"));
    policy.put("trustedIssuers", new JsonArray(List.of(new JsonObject(issuer))));
    List<JsonValue> methods = new ArrayList<>();
    allowedMethods.forEach(m -> methods.add(m.toJson()));
    policy.put("allowedMethods", new JsonArray(methods));
    policy.put("maxAssessmentAgeSeconds", new JsonNumber("63072000"));
    return Jcs.write(new JsonObject(policy)).value();
  }

  /**
   * An {@code EvaluationRequest} for one report.
   *
   * @param subject the binding to evaluate
   * @param profile the profile
   * @param policy the trust policy
   * @param evaluatedAt the evaluation time
   * @param report the report's ArtifactRef (JWS bytes)
   * @return the request bytes (JCS)
   */
  public static byte[] request(
      AssetBinding subject,
      ArtifactRef profile,
      ArtifactRef policy,
      Instant evaluatedAt,
      ArtifactRef report) {
    Map<String, JsonValue> request = new LinkedHashMap<>();
    request.put("specVersion", new JsonString("0.3-draft"));
    request.put("type", new JsonString("EvaluationRequest"));
    request.put("id", new JsonString(REQUEST_ID));
    request.put("subject", subject.toJson());
    request.put("scope", new JsonObject(Map.of("kind", new JsonString("whole"))));
    request.put("purpose", new JsonString(PURPOSE));
    request.put("profile", profile.toJson());
    request.put("trustPolicy", policy.toJson());
    request.put("evaluatedAt", new JsonString(Timestamps.format(evaluatedAt)));
    request.put("reportResources", new JsonArray(List.of(report.toJson())));
    return Jcs.write(new JsonObject(request)).value();
  }

  /**
   * The same binding with another snapshot digest (AC-10).
   *
   * @param binding the binding
   * @return a binding of another snapshot
   */
  public static AssetBinding otherSnapshot(AssetBinding binding) {
    return new AssetBinding(
        binding.assetId(),
        binding.representationId(),
        binding.snapshotId(),
        binding.digestKind(),
        new Digest("sha-256", "0".repeat(64)));
  }

  /**
   * Evaluates one report for one profile with off-core's {@link Evaluator}.
   *
   * @param jws the report bytes as served
   * @param reportId the report's id (its retrieval id)
   * @param subject the binding of the request
   * @param profile the profile bytes
   * @param allowedMethods the methods the trust policy allows
   * @param evaluatedAt the evaluation time
   * @return the decision
   */
  public FitnessDecision evaluate(
      byte[] jws,
      String reportId,
      AssetBinding subject,
      byte[] profile,
      List<ArtifactRef> allowedMethods,
      Instant evaluatedAt) {
    byte[] policy = trustPolicy(allowedMethods);
    ArtifactRef policyRef = new ArtifactRef(POLICY_ID, Digests.sha256(policy));
    ArtifactRef profileRef = new ArtifactRef(AppendixAFixtures.PROFILE_ID, Digests.sha256(profile));
    ArtifactRef reportRef = new ArtifactRef(reportId, Digests.sha256(jws));
    byte[] request = request(subject, profileRef, policyRef, evaluatedAt, reportRef);
    ArtifactRef requestRef = new ArtifactRef(REQUEST_ID, Digests.sha256(request));
    InMemoryResolver resolver =
        InMemoryResolver.builder()
            .add(REQUEST_ID, request)
            .add(POLICY_ID, policy)
            .add(AppendixAFixtures.PROFILE_ID, profile)
            .add(reportId, jws)
            .build();
    Evaluator evaluator =
        Evaluator.create(
            resolver, List.of(policyRef), definitions(), EvaluationLimits.DEFAULTS, IDENTITY);
    return evaluator.evaluate(
        requestRef, "https://city.example/decisions/appendix-a-ofe", evaluatedAt.plusSeconds(1));
  }

  /**
   * The definitions the evaluator supports: both fixture definitions, the completeness definition
   * with the OFE check's own {@code DefinitionPlugin}.
   *
   * @return the supported definitions
   */
  static SupportedDefinitions definitions() {
    ArtifactRef schema = TestConfiguration.APPENDIX_A_SCHEMA_CONFORMITY;
    ArtifactRef completeness = TestConfiguration.APPENDIX_A_ATTRIBUTE_COMPLETENESS;
    DefinitionPlugin plugin =
        TestConfiguration.attributeCompleteness().definitionPlugin(completeness).orElseThrow();
    Validation<SupportedDefinitions> set =
        SupportedDefinitions.build(
            List.of(
                DefinitionEntry.genericOnly(
                    schema, TestConfiguration.resource("schema-conformity-1.0.json")),
                DefinitionEntry.withPlugin(
                    completeness,
                    TestConfiguration.resource("attribute-completeness-1.0.json"),
                    plugin)));
    if (!set.isValid()) {
      throw new IllegalStateException("fixture definitions invalid: " + set.violations());
    }
    return set.value();
  }
}
