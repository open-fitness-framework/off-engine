package org.openfitnessframework.off.engine.checks.schema.internal;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.PatternSyntaxException;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonBoolean;
import org.openfitnessframework.off.core.json.JsonLimits;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.engine.checks.CheckLimitation;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns the bytes of a pinned schema into a {@link CompiledSchema} (PROJ-9 AC-19).
 *
 * <p>Rules, in this order:
 *
 * <ol>
 *   <li>the bytes must be strict JSON (off-core's parser: UTF-8, no duplicate members, off-core's
 *       size and depth limits) whose root is an object or a boolean; YAML or anything else is
 *       {@code SCHEMA_INVALID};
 *   <li>a root {@code $schema} string other than {@value #DIALECT} (with or without a trailing
 *       {@code #}) is {@code SCHEMA_UNSUPPORTED};
 *   <li>the document must validate against the JSON Schema 2020-12 meta-schema, otherwise {@code
 *       SCHEMA_INVALID};
 *   <li>a root {@code $vocabulary} that requires ({@code true}) a vocabulary other than the 2020-12
 *       core, applicator, unevaluated, validation, meta-data, format-annotation and content
 *       vocabularies is {@code SCHEMA_UNSUPPORTED};
 *   <li>the validator (networknt, 2020-12 dialect, {@code format} annotation-only, unknown keywords
 *       ignored as annotations) must compile it without loading any other document: a reference to
 *       another document, also the meta-schema or a {@code file:} or {@code classpath:} IRI, is
 *       {@code SCHEMA_REF_UNRESOLVED}; a regular expression it cannot compile (it uses Java regular
 *       expressions) is {@code SCHEMA_UNSUPPORTED}; any other compile error, such as a local
 *       reference that does not resolve, is {@code SCHEMA_INVALID}.
 * </ol>
 */
public final class SchemaCompiler {

  /** The only dialect accepted in {@code $schema}. */
  public static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

  private static final Set<String> VOCABULARIES =
      Set.of(
          "https://json-schema.org/draft/2020-12/vocab/core",
          "https://json-schema.org/draft/2020-12/vocab/applicator",
          "https://json-schema.org/draft/2020-12/vocab/unevaluated",
          "https://json-schema.org/draft/2020-12/vocab/validation",
          "https://json-schema.org/draft/2020-12/vocab/meta-data",
          "https://json-schema.org/draft/2020-12/vocab/format-annotation",
          "https://json-schema.org/draft/2020-12/vocab/content");

  private static final Set<String> CONVERTIBLE = Set.of("integer", "number", "boolean");

  private static final JsonMapper MAPPER =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final SchemaRegistryConfig CONFIG =
      SchemaRegistryConfig.builder()
          .locale(Locale.ENGLISH)
          .pathType(PathType.JSON_POINTER)
          .formatAssertionsEnabled(false)
          .build();

  /** The meta-schema, from networknt's bundled copy; never fetched. */
  private static final Schema META_SCHEMA =
      SchemaRegistry.withDefaultDialect(
              SpecificationVersion.DRAFT_2020_12,
              builder ->
                  builder
                      .schemaRegistryConfig(CONFIG)
                      .schemaLoader(loader -> loader.fetchRemoteResources(false)))
          .getSchema(SchemaLocation.of(DIALECT));

  private SchemaCompiler() {}

  /** The result of compiling. */
  public sealed interface Result {}

  /**
   * The schema is usable.
   *
   * @param schema the compiled schema
   */
  public record Compiled(CompiledSchema schema) implements Result {}

  /**
   * The schema is not usable.
   *
   * @param limitation {@code SCHEMA_INVALID}, {@code SCHEMA_REF_UNRESOLVED} or {@code
   *     SCHEMA_UNSUPPORTED}
   */
  public record Rejected(CheckLimitation limitation) implements Result {}

  /**
   * Compiles the schema.
   *
   * @param bytes the verified bytes of the pinned schema
   * @return the compiled schema or the limitation
   */
  public static Result compile(byte[] bytes) {
    Validation<JsonValue> parsed = OffJson.parse(bytes, JsonLimits.DEFAULTS);
    if (!parsed.isValid()) {
      return new Rejected(CheckLimitation.SCHEMA_INVALID);
    }
    JsonValue root = parsed.value();
    if (!(root instanceof JsonObject) && !(root instanceof JsonBoolean)) {
      return new Rejected(CheckLimitation.SCHEMA_INVALID);
    }
    if (root instanceof JsonObject object
        && object.get("$schema").orElse(null) instanceof JsonString dialect
        && !dialect.value().equals(DIALECT)
        && !dialect.value().equals(DIALECT + "#")) {
      return new Rejected(CheckLimitation.SCHEMA_UNSUPPORTED);
    }
    JsonNode node;
    try {
      node = MAPPER.readTree(bytes);
    } catch (RuntimeException e) {
      return new Rejected(CheckLimitation.SCHEMA_INVALID);
    }
    if (!META_SCHEMA.validate(node).isEmpty()) {
      return new Rejected(CheckLimitation.SCHEMA_INVALID);
    }
    if (root instanceof JsonObject object
        && object.get("$vocabulary").orElse(null) instanceof JsonObject vocabularies) {
      for (Map.Entry<String, JsonValue> entry : vocabularies.members().entrySet()) {
        if (JsonBoolean.TRUE.equals(entry.getValue()) && !VOCABULARIES.contains(entry.getKey())) {
          return new Rejected(CheckLimitation.SCHEMA_UNSUPPORTED);
        }
      }
    }
    AtomicBoolean externalLoad = new AtomicBoolean();
    SchemaRegistry registry =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder ->
                builder
                    .schemaRegistryConfig(CONFIG)
                    .schemaLoader(loader ->
                        loader
                            .fetchRemoteResources(false)
                            .block(iri -> {
                              externalLoad.set(true);
                              return true;
                            })));
    try {
      Schema schema = registry.getSchema(SchemaLocation.of("urn:ofe:pinned-schema"), node);
      schema.initializeValidators();
      return new Compiled(new CompiledSchema(schema, declaredTypes(root), externalLoad));
    } catch (RuntimeException e) {
      return new Rejected(classify(e, externalLoad));
    }
  }

  /** The limitation for an exception of the validator. */
  static CheckLimitation classify(Throwable failure, AtomicBoolean externalLoad) {
    if (externalLoad.get()) {
      return CheckLimitation.SCHEMA_REF_UNRESOLVED;
    }
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof PatternSyntaxException) {
        return CheckLimitation.SCHEMA_UNSUPPORTED;
      }
    }
    return CheckLimitation.SCHEMA_INVALID;
  }

  /** The {@code type} names of each property in the root's {@code properties}. */
  private static Map<String, Set<String>> declaredTypes(JsonValue root) {
    Map<String, Set<String>> types = new HashMap<>();
    if (!(root instanceof JsonObject object)
        || !(object.get("properties").orElse(null) instanceof JsonObject properties)) {
      return types;
    }
    for (Map.Entry<String, JsonValue> property : properties.members().entrySet()) {
      if (!(property.getValue() instanceof JsonObject subschema)) {
        continue;
      }
      Set<String> names = new LinkedHashSet<>();
      switch (subschema.get("type").orElse(null)) {
        case JsonString type -> names.add(type.value());
        case JsonArray array ->
            array
                .elements()
                .forEach(e -> {
                  if (e instanceof JsonString s) {
                    names.add(s.value());
                  }
                });
        case null, default -> {}
      }
      names.retainAll(CONVERTIBLE);
      if (!names.isEmpty()) {
        types.put(property.getKey(), Set.copyOf(names));
      }
    }
    return types;
  }
}
