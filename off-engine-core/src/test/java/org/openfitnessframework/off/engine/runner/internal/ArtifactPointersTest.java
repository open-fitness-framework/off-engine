package org.openfitnessframework.off.engine.runner.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Digest;
import org.openfitnessframework.off.engine.testchecks.TestDefinitions;

/** PROJ-24 AC-2, AC-4, AC-7, EC-1 to EC-3: artifact pointers and what they match. */
class ArtifactPointersTest {

  private static ArtifactRef ref(String id, char hex) {
    return new ArtifactRef(id, new Digest("sha-256", String.valueOf(hex).repeat(64)));
  }

  private static String json(ArtifactRef ref) {
    return "{\"id\":\""
        + ref.id()
        + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
        + ref.digest().value()
        + "\"}}";
  }

  private static final ArtifactRef A = ref("https://a.example/a", 'a');
  private static final ArtifactRef B = ref("https://a.example/b", 'b');
  private static final ArtifactRef C = ref("https://a.example/a", 'c');

  @ParameterizedTest
  @ValueSource(strings = {"", "/", "/a", "/a/b", "/a~0b", "/a~1b", "/*", "/a/*/b", "//", "/0"})
  void validPointers(String pointer) {
    assertThat(ArtifactPointers.isValid(pointer)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "a/b", "/a~", "/a~2", "/~x", "#/a"})
  void invalidPointers(String pointer) {
    assertThat(ArtifactPointers.isValid(pointer)).isFalse();
    assertThatThrownBy(() -> ArtifactPointers.of(List.of(pointer)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void membersIndicesStarsAndEscapes() {
    JsonObject parameters =
        TestDefinitions.json(
            "{\"schema\":"
                + json(A)
                + ",\"lists\":["
                + json(B)
                + ","
                + json(C)
                + ",\"text\",{\"id\":\"no\"}],\"a/b\":{\"~x\":"
                + json(B)
                + "},\"nested\":[{\"ref\":"
                + json(A)
                + "},{\"ref\":\"x\"},{\"other\":1}]}");
    assertThat(ArtifactPointers.of(List.of("/schema")).match(parameters)).containsExactly(A);
    assertThat(ArtifactPointers.of(List.of("/lists/*")).match(parameters)).containsExactly(B, C);
    assertThat(ArtifactPointers.of(List.of("/lists/1")).match(parameters)).containsExactly(C);
    assertThat(ArtifactPointers.of(List.of("/a~1b/~0x")).match(parameters)).containsExactly(B);
    assertThat(ArtifactPointers.of(List.of("/nested/*/ref")).match(parameters)).containsExactly(A);
    // out of range, leading zeros, "-", absent members (EC-1)
    assertThat(
            ArtifactPointers.of(List.of("/lists/9", "/lists/01", "/lists/-", "/absent"))
                .match(parameters))
        .isEmpty();
    // EC-3: * on an object or a string matches nothing; * never names a member
    assertThat(ArtifactPointers.of(List.of("/schema/*", "/schema/id/*")).match(parameters))
        .isEmpty();
    // EC-2: values that are no ArtifactRef are not matched
    assertThat(
            ArtifactPointers.of(List.of("/lists/2", "/lists/3", "/nested/1/ref")).match(parameters))
        .isEmpty();
    assertThat(ArtifactPointers.of(List.of("")).match(parameters)).isEmpty();
    assertThat(ArtifactPointers.none().isEmpty()).isTrue();
  }

  @Test
  void onlyTheStrictShapeIsAnArtifactRef() {
    for (String text :
        List.of(
            "{\"id\":\"https://a.example/a\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + "A".repeat(64)
                + "\"}}",
            "{\"id\":\"relative\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + "a".repeat(64)
                + "\"}}",
            "{\"id\":\"https://a.example/a\",\"digest\":{\"algorithm\":\"sha-512\",\"value\":\""
                + "a".repeat(64)
                + "\"}}",
            "{\"id\":\"https://a.example/a\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
                + "a".repeat(64)
                + "\"},\"extra\":1}")) {
      assertThat(ArtifactPointers.artifactRef(TestDefinitions.json(text))).as(text).isEmpty();
    }
    assertThat(ArtifactPointers.artifactRef(TestDefinitions.json(json(A)))).contains(A);
  }

  @Test
  void matchedReferencesAreDistinctAndSortedByIdThenDigest() {
    JsonObject parameters =
        TestDefinitions.json(
            "{\"x\":["
                + json(C)
                + ","
                + json(B)
                + ","
                + json(A)
                + ","
                + json(C)
                + "],\"y\":"
                + json(A)
                + "}");
    assertThat(ArtifactCopies.matched(ArtifactPointers.of(List.of("/x/*", "/y")), parameters))
        .containsExactly(A, C, B);
  }
}
