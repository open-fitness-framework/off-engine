package org.openfitnessframework.off.engine.binding;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.DigestKind;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;

class BindingSourcesTest {

  private static final AssetBinding SUBJECT =
      BindingTestData.binding(
          DigestKind.MANIFEST, Digests.sha256("m".getBytes(StandardCharsets.UTF_8)));

  private static List<String> codes(EngineValidation<?> result) {
    return result.violations().stream().map(EngineViolation::code).toList();
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void bindingDocument() {
    BindingSource source = BindingSources.fromBinding(BindingTestData.bindingJson(SUBJECT)).value();
    assertThat(source.binding()).isEqualTo(SUBJECT);
    assertThat(source.kind()).isEqualTo(BindingSource.Kind.BINDING);
    assertThat(source.kind().jsonName()).isEqualTo("binding");
    assertThat(source.signatureVerified()).isFalse();
    assertThat(source.decisionId()).isNull();
  }

  @Test
  void malformedBindingDocumentHasOffCoreCodesAndPointers() {
    EngineValidation<BindingSource> result =
        BindingSources.fromBinding(
            utf8(
                "{\"assetId\":\"x\",\"representationId\":\"https://a\",\"snapshotId\":\"https://b\","
                    + "\"digestKind\":\"content\",\"digest\":{\"algorithm\":\"md5\",\"value\":\"0\"}}"));
    assertThat(result.violations())
        .extracting(EngineViolation::code, EngineViolation::location, EngineViolation::input)
        .contains(org.assertj.core.groups.Tuple.tuple("INVALID_URI", "/assetId", "binding"));
    assertThat(codes(result)).contains("INVALID_DIGEST");
    assertThat(codes(BindingSources.fromBinding(utf8("{")))).containsExactly("JSON_SYNTAX");
    assertThat(codes(BindingSources.fromBinding(utf8("{}")))).contains("MISSING_MEMBER");
  }

  @Test
  void reportAsDecodedJson() {
    BindingSource source = BindingSources.fromReport(BindingTestData.reportJson(SUBJECT)).value();
    assertThat(source.binding()).isEqualTo(SUBJECT);
    assertThat(source.kind()).isEqualTo(BindingSource.Kind.REPORT);
    assertThat(source.signatureVerified()).isFalse();
  }

  @Test
  void reportAsJwsWithTrailingNewline() {
    byte[] jws = BindingTestData.reportJws(SUBJECT);
    assertThat(BindingSources.fromReport(jws).value().binding()).isEqualTo(SUBJECT);
    byte[] withNewline = Arrays.copyOf(jws, jws.length + 2);
    withNewline[jws.length] = '\r';
    withNewline[jws.length + 1] = '\n';
    assertThat(BindingSources.fromReport(withNewline).value().binding()).isEqualTo(SUBJECT);
  }

  @Test
  void signatureIsNotVerified() {
    byte[] jws = BindingTestData.reportJws(SUBJECT);
    String text = new String(jws, StandardCharsets.US_ASCII);
    String tampered = text.substring(0, text.lastIndexOf('.') + 1) + "AAAA";
    BindingSource source = BindingSources.fromReport(utf8(tampered)).value();
    assertThat(source.binding()).isEqualTo(SUBJECT);
    assertThat(source.signatureVerified()).isFalse();
  }

  @Test
  void malformedJws() {
    for (String bad :
        List.of("abc", "a.b", "a.b.c.d", ".b.c", "a..c", "a.b.", "a.b$.c", "a.b=.c")) {
      assertThat(codes(BindingSources.fromReport(utf8(bad))))
          .as(bad)
          .containsExactly("MALFORMED_JWS");
    }
    // a single base64url character cannot be decoded
    assertThat(codes(BindingSources.fromReport(utf8("a.b.c")))).containsExactly("MALFORMED_JWS");
    assertThat(codes(BindingSources.fromReport(new byte[0]))).containsExactly("MALFORMED_JWS");
    assertThat(codes(BindingSources.fromReport(utf8("  \n")))).containsExactly("MALFORMED_JWS");
  }

  @Test
  void jwsWithInvalidPayloadHasOffCoreCodes() {
    String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(utf8("{\"id\":1}"));
    EngineValidation<BindingSource> result =
        BindingSources.fromReport(utf8("eyJhbGciOiJFUzI1NiJ9." + payload + ".AAAA"));
    assertThat(result.isValid()).isFalse();
    assertThat(result.violations()).allMatch(v -> v.input().equals("report"));
    assertThat(codes(result)).contains("WRONG_JSON_TYPE");
  }

  @Test
  void malformedDecodedReport() {
    EngineValidation<BindingSource> result = BindingSources.fromReport(utf8(" {\"id\":\"x\"}"));
    assertThat(codes(result)).contains("MISSING_MEMBER");
    assertThat(result.violations()).allMatch(v -> v.input().equals("report"));
  }

  @Test
  void reportWithExtensionIsLeftToOffCore() {
    String json =
        new String(BindingTestData.reportJson(SUBJECT), StandardCharsets.UTF_8)
            .replace(
                "\"offReport\":{",
                "\"offReport\":{\"requiredExtensions\":[\"https://ext.example/x\"],");
    EngineValidation<BindingSource> result = BindingSources.fromReport(utf8(json));
    assertThat(result.isValid()).isFalse();
    assertThat(codes(result)).contains("UNSUPPORTED_EXTENSION");
  }

  @Test
  void requestSubject() {
    BindingSource source =
        BindingSources.fromRequest(BindingTestData.requestJson(SUBJECT), null).value();
    assertThat(source.binding()).isEqualTo(SUBJECT);
    assertThat(source.kind()).isEqualTo(BindingSource.Kind.REQUEST);
    assertThat(source.decisionId()).isNull();
  }

  @Test
  void requestPinnedByDecision() {
    byte[] request = BindingTestData.requestJson(SUBJECT);
    BindingSource source =
        BindingSources.fromRequest(request, BindingTestData.decisionJson(request)).value();
    assertThat(source.binding()).isEqualTo(SUBJECT);
    assertThat(source.decisionId()).isEqualTo(BindingTestData.decisionId());
  }

  @Test
  void requestNotPinnedByDecision() {
    byte[] request = BindingTestData.requestJson(SUBJECT);
    byte[] decision = BindingTestData.decisionJson(utf8("another request"));
    EngineValidation<BindingSource> result = BindingSources.fromRequest(request, decision);
    assertThat(codes(result)).containsExactly("REQUEST_NOT_PINNED");
    // a pretty-printed copy of the same request is not the pinned bytes
    byte[] copy =
        (new String(request, StandardCharsets.UTF_8) + "\n").getBytes(StandardCharsets.UTF_8);
    assertThat(codes(BindingSources.fromRequest(copy, BindingTestData.decisionJson(request))))
        .containsExactly("REQUEST_NOT_PINNED");
  }

  @Test
  void malformedRequestAndDecisionAreBothReported() {
    EngineValidation<BindingSource> result = BindingSources.fromRequest(utf8("{}"), utf8("[]"));
    assertThat(result.violations())
        .extracting(EngineViolation::input)
        .contains("request", "decision");
    assertThat(codes(BindingSources.fromRequest(utf8("{}"), null))).contains("MISSING_MEMBER");
  }
}
