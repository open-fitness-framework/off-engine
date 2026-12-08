package org.openfitnessframework.off.engine.testchecks;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.Outcome;
import org.openfitnessframework.off.core.resolve.VerifiedResolution;
import org.openfitnessframework.off.engine.spi.CheckResult;

/**
 * PROJ-24 test fixtures: the test-only protocol v2 check (Python standard library, {@code
 * external-v2/artifact-reader/check.py}), its Java twin that reads the same artifacts through
 * {@code CheckContext.artifact}, and an artifact directory with an available, a missing, a
 * mismatching, an exactly-at-the-limit and an oversized artifact, all generated at test time.
 */
@SuppressWarnings("NullAway") // members of known shapes
public final class ArtifactReaderChecks {

  /** The definition of the v2 check: test kind, any parameters. */
  public static final TestDefinitions.Definition V2 =
      TestDefinitions.open("https://example.org/def/artifact-reader-v2");

  /** The definition of the Java twin. */
  public static final TestDefinitions.Definition JAVA =
      TestDefinitions.open("https://example.org/def/artifact-reader-java");

  /** The id of the v2 check. */
  public static final String V2_ID = "https://example.org/checks/artifact-reader-v2";

  /** The pointers the v2 check declares: plain members, one with {@code *}, one never present. */
  public static final List<String> POINTERS =
      List.of("/schema", "/codelists/*", "/missing", "/mismatch", "/exact", "/large", "/absent");

  private ArtifactReaderChecks() {}

  /**
   * An artifact directory and the parameters that name its artifacts.
   *
   * @param directory the content-addressed artifact directory
   * @param schema available
   * @param codelistA available, under {@code *}
   * @param codelistB available, under {@code *}
   * @param missing not in the directory
   * @param mismatch other bytes in the directory
   * @param exact exactly off-core's limit: available
   * @param large one byte above the limit: not available
   */
  public record Artifacts(
      Path directory,
      ArtifactRef schema,
      ArtifactRef codelistA,
      ArtifactRef codelistB,
      ArtifactRef missing,
      ArtifactRef mismatch,
      ArtifactRef exact,
      ArtifactRef large) {

    /**
     * The parameters: every reference at a declared pointer; the schema a second time under {@code
     * *} and a string that is not a reference under {@code *}.
     *
     * @return the parameters
     */
    public JsonObject parameters() {
      Map<String, JsonValue> members = new LinkedHashMap<>();
      members.put("schema", schema.toJson());
      members.put(
          "codelists",
          new JsonArray(
              List.of(
                  codelistB.toJson(),
                  codelistA.toJson(),
                  schema.toJson(),
                  new JsonString("not-a-reference"))));
      members.put("missing", missing.toJson());
      members.put("mismatch", mismatch.toJson());
      members.put("exact", exact.toJson());
      members.put("large", large.toJson());
      return new JsonObject(members);
    }

    /**
     * The references that are available.
     *
     * @return schema, both codelists and the one exactly at the limit
     */
    public List<ArtifactRef> available() {
      return List.of(schema, codelistA, codelistB, exact);
    }
  }

  /**
   * Writes a content-addressed artifact directory ({@code sha-256/<hex>}).
   *
   * @param root a new directory
   * @return the artifacts
   * @throws IOException if writing fails
   */
  public static Artifacts artifacts(Path root) throws IOException {
    Path folder = Files.createDirectories(root.resolve("sha-256"));
    byte[] schema = "{\"type\":\"object\"}".getBytes(StandardCharsets.UTF_8);
    byte[] codelistA = "code;label\nA;alpha\n".getBytes(StandardCharsets.UTF_8);
    byte[] codelistB = "code;label\nB;beta\n".getBytes(StandardCharsets.UTF_8);
    byte[] exact = new byte[VerifiedResolution.DEFAULT_MAX_BYTES];
    byte[] large = new byte[VerifiedResolution.DEFAULT_MAX_BYTES + 1];
    exact[0] = 'e';
    large[0] = 'l';
    for (byte[] bytes : List.of(schema, codelistA, codelistB, exact, large)) {
      Files.write(folder.resolve(Digests.sha256(bytes).value()), bytes);
    }
    ArtifactRef mismatch =
        new ArtifactRef(
            "https://artifacts.example.org/mismatch",
            Digests.sha256("the pinned bytes".getBytes(StandardCharsets.UTF_8)));
    Files.writeString(folder.resolve(mismatch.digest().value()), "other bytes");
    return new Artifacts(
        root,
        new ArtifactRef("https://artifacts.example.org/schema", Digests.sha256(schema)),
        new ArtifactRef("https://artifacts.example.org/codelist-a", Digests.sha256(codelistA)),
        new ArtifactRef("https://artifacts.example.org/codelist-b", Digests.sha256(codelistB)),
        new ArtifactRef(
            "https://artifacts.example.org/missing",
            Digests.sha256("never stored".getBytes(StandardCharsets.UTF_8))),
        mismatch,
        new ArtifactRef("https://artifacts.example.org/exact", Digests.sha256(exact)),
        new ArtifactRef("https://artifacts.example.org/large", Digests.sha256(large)));
  }

  /**
   * Writes the v2 check directory below the external-checks directory.
   *
   * @param externalChecks the external-checks directory
   * @return the check directory
   * @throws IOException if writing fails
   */
  public static Path v2Check(Path externalChecks) throws IOException {
    Path directory = Files.createDirectories(externalChecks.resolve("artifact-reader-v2"));
    StringBuilder pointers = new StringBuilder();
    for (String pointer : POINTERS) {
      pointers.append(pointers.isEmpty() ? "" : ",").append('"').append(pointer).append('"');
    }
    Files.writeString(
        directory.resolve("check.json"),
        "{\"id\":\""
            + V2_ID
            + "\",\"version\":\"1.0.0\",\"protocol\":\"https://open-fitness-framework.org/ofe/"
            + "check-protocol/v2\",\"definitions\":[{\"id\":\""
            + V2.ref().id()
            + "\",\"digest\":{\"algorithm\":\"sha-256\",\"value\":\""
            + V2.ref().digest().value()
            + "\"}}],\"command\":[\"./check.py\"],\"artifactParameters\":["
            + pointers
            + "]}",
        StandardCharsets.UTF_8);
    Path definitions = Files.createDirectories(directory.resolve("definitions"));
    Files.write(definitions.resolve("definition.json"), V2.bytes());
    Path program = directory.resolve("check.py");
    try (InputStream in =
        ArtifactReaderChecks.class.getResourceAsStream("/external-v2/artifact-reader/check.py")) {
      if (in == null) {
        throw new IOException("the test check program is missing");
      }
      Files.write(program, in.readAllBytes());
    }
    Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwxr-xr-x"));
    return directory;
  }

  /**
   * The {@code artifacts} the checks report in {@code details}: id, digest, available and, for an
   * available one, the SHA-256 the check computed, sorted by id and digest.
   *
   * @param details the record's details
   * @return one map per artifact
   */
  public static List<Map<String, Object>> reported(JsonObject details) {
    List<Map<String, Object>> list = new ArrayList<>();
    JsonValue artifacts = details.members().get("artifacts");
    if (!(artifacts instanceof JsonArray array)) {
      return list;
    }
    for (JsonValue element : array.elements()) {
      JsonObject item = (JsonObject) element;
      Map<String, Object> map = new TreeMap<>();
      map.put("id", ((JsonString) item.members().get("id")).value());
      map.put("digest", ((JsonString) item.members().get("digest")).value());
      map.put("available", ((JsonBoolean) item.members().get("available")).value());
      if (item.members().get("sha256") instanceof JsonString sha) {
        map.put("sha256", sha.value());
      }
      list.add(map);
    }
    list.sort(
        Comparator.comparing((Map<String, Object> m) -> (String) m.get("id"))
            .thenComparing(m -> (String) m.get("digest")));
    return list;
  }

  /**
   * The Java twin (PROJ-24 AC-13): reads every {@code ArtifactRef} it finds in the parameters (a
   * member, or an element of an array member) through {@code CheckContext.artifact} and reports
   * them like the v2 check. Public with a no-argument constructor, so that a check worker can
   * create it from its class name.
   */
  public static final class JavaReader extends TestCheck {
    /** Creates the check. */
    public JavaReader() {
      super(
          "https://example.org/checks/artifact-reader-java",
          "1",
          context -> {
            TreeMap<String, ArtifactRef> refs = new TreeMap<>();
            for (JsonValue value : context.parameters().members().values()) {
              List<JsonValue> candidates =
                  value instanceof JsonArray array ? array.elements() : List.of(value);
              for (JsonValue candidate : candidates) {
                ref(candidate).ifPresent(r -> refs.put(r.id() + " " + r.digest().value(), r));
              }
            }
            List<JsonValue> artifacts = new ArrayList<>();
            for (ArtifactRef ref : refs.values()) {
              Map<String, JsonValue> item = new LinkedHashMap<>();
              item.put("id", new JsonString(ref.id()));
              item.put("digest", new JsonString(ref.digest().value()));
              Optional<byte[]> bytes = context.artifact(ref);
              item.put("available", bytes.isPresent() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
              bytes.ifPresent(b -> item.put("sha256", new JsonString(Digests.sha256(b).value())));
              artifacts.add(new JsonObject(item));
            }
            return CheckResult.test(Outcome.PASSED)
                .withDetails(new JsonObject(Map.of("artifacts", new JsonArray(artifacts))));
          },
          JAVA);
    }

    private static Optional<ArtifactRef> ref(JsonValue value) {
      if (!(value instanceof JsonObject)) {
        return Optional.empty();
      }
      var read = ArtifactRef.read(value);
      return read.isValid() ? Optional.of(read.value()) : Optional.empty();
    }
  }
}
