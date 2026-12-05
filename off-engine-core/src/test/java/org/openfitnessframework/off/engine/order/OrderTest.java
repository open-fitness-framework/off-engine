package org.openfitnessframework.off.engine.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;

/** The order format v1 artifact and the order reader (AC-1, AC-2). */
@SuppressWarnings("NullAway") // members known to be present
class OrderTest {

  private static final Path BASE = Path.of("/orders").toAbsolutePath();

  private static final String DIGEST =
      "{\"algorithm\":\"sha-256\",\"value\":\""
          + "9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d\"}";
  private static final String REF =
      "{\"id\":\"https://profiles.example.org/p\",\"digest\":" + DIGEST + "}";
  private static final String IDS =
      "\"assetId\":\"https://d.example/a\",\"representationId\":\"https://d.example/a/r\","
          + "\"snapshotId\":\"https://d.example/a/s\"";
  private static final String BINDING =
      "{" + IDS + ",\"digestKind\":\"manifest\",\"digest\":" + DIGEST + "}";
  private static final String STATEMENT =
      "{\"id\":\"s1\",\"definition\":" + REF + ",\"parameters\":{\"n\":1}}";

  private static final Schema SCHEMA =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
          .getSchema(
              new String(OrderFormat.v1().bytes(), StandardCharsets.UTF_8), InputFormat.JSON);

  private static String order(String snapshot, String rest) {
    return "{\"format\":\"" + OrderFormat.ID + "\",\"snapshot\":" + snapshot + rest + "}";
  }

  private static String idsSnapshot() {
    return "{" + IDS + ",\"location\":{\"path\":\"data\"}}";
  }

  private static EngineValidation<Order> read(String json) {
    return Order.read(json.getBytes(StandardCharsets.UTF_8), BASE);
  }

  private static List<String> violations(String json) {
    return read(json).violations().stream().map(v -> v.code() + "@" + v.location()).toList();
  }

  private static boolean schemaAccepts(String json) {
    return SCHEMA.validate(json, InputFormat.JSON).isEmpty();
  }

  // ------------------------------------------------------------------------------ AC-1

  @Test
  void formatArtifactIsPinned() {
    OrderFormat format = OrderFormat.v1();
    assertThat(format.ref().id()).isEqualTo(OrderFormat.ID);
    assertThat(format.ref().digest()).isEqualTo(Digests.sha256(format.bytes()));
    // v1 bytes never change
    assertThat(format.ref().digest().value())
        .isEqualTo("ffdeba386d7417c843405f7fb3bded23fde470d7373e84a5c3c20d6a8e7f8d23");
    JsonObject schema = (JsonObject) OffJson.parse(format.bytes()).value();
    assertThat(schema.get("$id"))
        .hasValueSatisfying(v -> assertThat(v.toString()).contains(OrderFormat.ID));
    assertThat(format.bytes()).isNotSameAs(format.bytes());
  }

  // ------------------------------------------------------------------------------ valid orders

  @Test
  void readsAProfileOrderWithIds() {
    String json = order(idsSnapshot(), ",\"profile\":" + REF + ",\"corrects\":\"https://x/r/1\"");
    Order order = read(json).value();
    assertThat(order.profile().id()).isEqualTo("https://profiles.example.org/p");
    assertThat(order.statements()).isEmpty();
    assertThat(order.corrects()).isEqualTo("https://x/r/1");
    assertThat(order.snapshot().binding()).isNull();
    assertThat(order.snapshot().assetId()).isEqualTo("https://d.example/a");
    assertThat(order.snapshot().location()).isEqualTo(BASE.resolve("data"));
    assertThat(order.snapshot().manifest()).isNull();
    assertThat(schemaAccepts(json)).isTrue();
  }

  @Test
  void readsAStatementOrderWithBindingAndManifest() {
    String snapshot =
        "{\"binding\":"
            + BINDING
            + ",\"location\":{\"path\":\"/abs/data\"},\"manifest\":{\"path\":\"../m.json\"}}";
    String json = order(snapshot, ",\"statements\":[" + STATEMENT + "]");
    Order order = read(json).value();
    assertThat(order.profile()).isNull();
    assertThat(order.statements())
        .singleElement()
        .satisfies(s -> assertThat(s.id()).isEqualTo("s1"));
    assertThat(order.snapshot().binding())
        .isEqualTo(
            AssetBinding.read(OffJson.parse(BINDING.getBytes(StandardCharsets.UTF_8)).value())
                .value());
    assertThat(order.snapshot().location()).isEqualTo(Path.of("/abs/data"));
    assertThat(order.snapshot().manifest()).isEqualTo(BASE.resolveSibling("m.json"));
    assertThat(schemaAccepts(json)).isTrue();
  }

  // ------------------------------------------------------------------------------ AC-2

  @Test
  void profileAndStatementsExcludeEachOther() {
    String both =
        order(idsSnapshot(), ",\"profile\":" + REF + ",\"statements\":[" + STATEMENT + "]");
    assertThat(violations(both)).containsExactly("CONFLICTING_MEMBERS@");
    assertThat(schemaAccepts(both)).isFalse();
    String neither = order(idsSnapshot(), "");
    assertThat(violations(neither)).containsExactly("MISSING_MEMBER@");
    assertThat(schemaAccepts(neither)).isFalse();
    String empty = order(idsSnapshot(), ",\"statements\":[]");
    assertThat(violations(empty)).containsExactly("EMPTY_ARRAY@/statements");
    assertThat(schemaAccepts(empty)).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // other members, types and values
        "{\"format\":\"x\",\"snapshot\":SNAP,\"profile\":REF}|INVALID_VALUE@/format",
        "{\"format\":1,\"snapshot\":SNAP,\"profile\":REF}|WRONG_JSON_TYPE@/format",
        "{\"snapshot\":SNAP,\"profile\":REF}|MISSING_MEMBER@",
        "{\"format\":\"F\",\"profile\":REF}|MISSING_MEMBER@",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"profile\":REF,\"x\":1}|UNKNOWN_MEMBER@/x",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"profile\":{\"id\":\"p\"}}|INVALID_URI@/profile/id",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":{}}|WRONG_JSON_TYPE@/statements",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":[1]}|WRONG_JSON_TYPE@/statements/0",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"profile\":REF,\"corrects\":1}|WRONG_JSON_TYPE@"
            + "/corrects",
        "[]|WRONG_JSON_TYPE@",
        // snapshot
        "{\"format\":\"F\",\"snapshot\":1,\"profile\":REF}|WRONG_JSON_TYPE@/snapshot",
        "{\"format\":\"F\",\"snapshot\":{\"location\":{\"path\":\"d\"}},\"profile\":REF}"
            + "|MISSING_MEMBER@/snapshot",
        "{\"format\":\"F\",\"snapshot\":{IDS},\"profile\":REF}|MISSING_MEMBER@/snapshot",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":{\"path\":\"\"}},\"profile\":REF}"
            + "|INVALID_VALUE@/snapshot/location/path",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":{\"path\":1}},\"profile\":REF}"
            + "|WRONG_JSON_TYPE@/snapshot/location/path",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":{}},\"profile\":REF}"
            + "|MISSING_MEMBER@/snapshot/location",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":[]},\"profile\":REF}"
            + "|WRONG_JSON_TYPE@/snapshot/location",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":{\"path\":\"d\",\"x\":1}},"
            + "\"profile\":REF}|UNKNOWN_MEMBER@/snapshot/location/x",
        "{\"format\":\"F\",\"snapshot\":{\"binding\":BIND,IDS,\"location\":{\"path\":\"d\"}},"
            + "\"profile\":REF}|CONFLICTING_MEMBERS@/snapshot",
        "{\"format\":\"F\",\"snapshot\":{IDS,\"location\":{\"path\":\"d\"},"
            + "\"manifest\":{\"path\":\"m\"}},\"profile\":REF}|CONFLICTING_MEMBERS@"
            + "/snapshot/manifest",
        "{\"format\":\"F\",\"snapshot\":{\"binding\":{},\"location\":{\"path\":\"d\"}},"
            + "\"profile\":REF}|MISSING_MEMBER@/snapshot/binding",
        "{\"format\":\"F\",\"snapshot\":{\"assetId\":\"a\",\"representationId\":\"https://r\","
            + "\"snapshotId\":\"https://s\",\"location\":{\"path\":\"d\"}},\"profile\":REF}"
            + "|INVALID_URI@/snapshot/assetId",
        // statements
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":[{\"id\":\"1x\",\"definition\":REF,"
            + "\"parameters\":{}}]}|INVALID_LOCAL_ID@/statements/0/id",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":[{\"id\":\"a\",\"definition\":REF,"
            + "\"parameters\":{\"n\":1.5}}]}|NOT_AN_INTEGER@/statements/0/parameters/n",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":[{\"id\":\"a\",\"definition\":REF}]}"
            + "|MISSING_MEMBER@/statements/0",
        "{\"format\":\"F\",\"snapshot\":SNAP,\"statements\":[{\"id\":\"a\",\"definition\":REF,"
            + "\"parameters\":{},\"y\":1}]}|UNKNOWN_MEMBER@/statements/0/y",
      })
  void reportsViolationsWithPointers(String template, String expected) {
    String json =
        template
            .replace("SNAP", idsSnapshot())
            .replace("REF", REF)
            .replace("BIND", BINDING)
            .replace("IDS", IDS)
            .replace("\"F\"", "\"" + OrderFormat.ID + "\"");
    assertThat(violations(json)).contains(expected);
    assertThat(read(json).violations()).extracting(EngineViolation::input).containsOnly("order");
    if (!expected.startsWith("NOT_AN_INTEGER")) { // a rule the schema cannot express
      assertThat(schemaAccepts(json)).isFalse();
    }
  }

  @Test
  void invalidJsonIsReported() {
    assertThat(violations("{")).isNotEmpty();
    assertThat(violations("{\"a\":1,\"a\":2}")).contains("DUPLICATE_MEMBER@/a");
  }

  @Test
  void pathWithNulIsInvalid() {
    String json =
        order("{" + IDS + ",\"location\":{\"path\":\"a\\u0000b\"}}", ",\"profile\":" + REF);
    assertThat(violations(json)).containsExactly("INVALID_VALUE@/snapshot/location/path");
  }

  @Test
  void modelChecksItsInvariants() {
    OrderSnapshot snapshot =
        new OrderSnapshot(null, "https://a", "https://r", "https://s", BASE, null);
    assertThatThrownBy(() -> new Order(snapshot, null, List.of(), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OrderSnapshot(null, "https://a", null, null, BASE, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new OrderSnapshot(null, "https://a", "https://r", "https://s", BASE, BASE))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
