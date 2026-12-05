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
    // v1 bytes never change after the first release (extended for PROJ-12 before it)
    assertThat(format.ref().digest().value())
        .isEqualTo("c7488e530e5870f12b908754e53705a424b563c3e7be662145b07ff71921e505");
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
    assertThat(order.snapshot().location())
        .isEqualTo(new SnapshotLocation.Local(BASE.resolve("data")));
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
    assertThat(order.snapshot().location())
        .isEqualTo(new SnapshotLocation.Local(Path.of("/abs/data")));
    assertThat(order.snapshot().manifest())
        .isEqualTo(new ManifestLocation.Local(BASE.resolveSibling("m.json")));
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

  // ------------------------------------------------------------------------------ PROJ-12

  @Test
  void readsUrlLocationsAndManifests() {
    String content =
        order(
            "{" + IDS + ",\"location\":{\"url\":\"https://data.example.org/a.csv?v=1\"}}",
            ",\"profile\":" + REF);
    assertThat(read(content).value().snapshot().location())
        .isEqualTo(new SnapshotLocation.Url("https://data.example.org/a.csv?v=1"));
    assertThat(schemaAccepts(content)).isTrue();

    String files =
        order(
            "{\"binding\":"
                + BINDING
                + ",\"location\":{\"files\":[{\"path\":\"a/b.csv\",\"url\":"
                + "\"https://d.example/b.csv\"},{\"path\":\"c.txt\",\"url\":\"https://d.example/c\"}]},"
                + "\"manifest\":{\"url\":\"https://d.example/manifest.json\"}}",
            ",\"profile\":" + REF);
    OrderSnapshot snapshot = read(files).value().snapshot();
    assertThat(snapshot.location())
        .isEqualTo(
            new SnapshotLocation.FileList(
                List.of(
                    new SnapshotLocation.RemoteFile("a/b.csv", "https://d.example/b.csv"),
                    new SnapshotLocation.RemoteFile("c.txt", "https://d.example/c"))));
    assertThat(snapshot.manifest())
        .isEqualTo(new ManifestLocation.Url("https://d.example/manifest.json"));
    assertThat(schemaAccepts(files)).isTrue();
    // http URLs are valid order syntax; the network controls refuse them (DOWNLOAD_BLOCKED)
    String http =
        order("{" + IDS + ",\"location\":{\"url\":\"http://d.example/a\"}}", ",\"profile\":" + REF);
    assertThat(read(http).isValid()).isTrue();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{}|MISSING_MEMBER@/snapshot/location",
        "{\"path\":\"a\",\"url\":\"https://d.example/a\"}|CONFLICTING_MEMBERS@/snapshot/location",
        "{\"url\":\"https://d.example/a\",\"uri\":\"x\"}|UNKNOWN_MEMBER@/snapshot/location/uri",
        "{\"url\":\"relative/a.csv\"}|INVALID_URI@/snapshot/location/url",
        "{\"url\":\"mailto:x@d.example\"}|INVALID_URI@/snapshot/location/url",
        "{\"url\":\"https://bad host/\"}|INVALID_URI@/snapshot/location/url",
        "{\"url\":5}|WRONG_JSON_TYPE@/snapshot/location/url",
        "{\"files\":[]}|EMPTY_ARRAY@/snapshot/location/files",
        "{\"files\":{}}|WRONG_JSON_TYPE@/snapshot/location/files",
        "{\"files\":[5]}|WRONG_JSON_TYPE@/snapshot/location/files/0",
        "{\"files\":[{\"path\":\"a\"}]}|MISSING_MEMBER@/snapshot/location/files/0",
        "{\"files\":[{\"path\":\"/a\",\"url\":\"https://d.example/a\"}]}|INVALID_PATH@/snapshot/location/files/0/path",
        "{\"files\":[{\"path\":\"a/../b\",\"url\":\"https://d.example/a\"}]}|INVALID_PATH@/snapshot/location/files/0/path",
        "{\"files\":[{\"path\":\"a\",\"url\":\"https://d.example/a\",\"size\":1}]}|UNKNOWN_MEMBER@/snapshot/location/files/0/size",
        "{\"files\":[{\"path\":\"a\",\"url\":\"https://d.example/a\"},{\"path\":\"a\",\"url\":\"https://d.example/b\"}]}|DUPLICATE_ENTRY@/snapshot/location/files/1/path",
        "{\"files\":[{\"path\":\"A.csv\",\"url\":\"https://d.example/a\"},{\"path\":\"a.CSV\",\"url\":\"https://d.example/b\"}]}|CASE_COLLISION@/snapshot/location/files/1/path",
        "{\"files\":[{\"path\":\"a\",\"url\":\"https://d.example/a\"},{\"path\":\"a/b\",\"url\":\"https://d.example/b\"}]}|INVALID_PATH@/snapshot/location/files/1/path",
        "{\"files\":[{\"path\":7,\"url\":\"https://d.example/a\"}]}|WRONG_JSON_TYPE@/snapshot/location/files/0/path"
      })
  void refusesInvalidLocationsBeforeAnyDownload(String location, String expected) {
    String json = order("{" + IDS + ",\"location\":" + location + "}", ",\"profile\":" + REF);
    assertThat(violations(json)).containsExactly(expected);
  }

  @Test
  void manifestLocationsArePathOrUrl() {
    String files = "{\"files\":[{\"path\":\"a\",\"url\":\"https://d.example/a\"}]}";
    assertThat(
            violations(
                order(
                    "{\"binding\":"
                        + BINDING
                        + ",\"location\":"
                        + files
                        + ",\"manifest\":"
                        + files
                        + "}",
                    ",\"profile\":" + REF)))
        .containsExactly(
            "UNKNOWN_MEMBER@/snapshot/manifest/files", "MISSING_MEMBER@/snapshot/manifest");
    assertThat(
            violations(
                order(
                    "{\"binding\":"
                        + BINDING
                        + ",\"location\":"
                        + files
                        + ",\"manifest\":{\"url\":\"nope\"}}",
                    ",\"profile\":" + REF)))
        .containsExactly("INVALID_URI@/snapshot/manifest/url");
    assertThat(
            violations(
                order(
                    "{\"binding\":" + BINDING + ",\"location\":" + files + ",\"manifest\":[]}",
                    ",\"profile\":" + REF)))
        .containsExactly("WRONG_JSON_TYPE@/snapshot/manifest");
    assertThatThrownBy(() -> new SnapshotLocation.FileList(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void modelChecksItsInvariants() {
    OrderSnapshot snapshot =
        new OrderSnapshot(
            null, "https://a", "https://r", "https://s", new SnapshotLocation.Local(BASE), null);
    assertThatThrownBy(() -> new Order(snapshot, null, List.of(), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OrderSnapshot(
                null, "https://a", null, null, new SnapshotLocation.Local(BASE), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OrderSnapshot(
                null,
                "https://a",
                "https://r",
                "https://s",
                new SnapshotLocation.Local(BASE),
                new ManifestLocation.Local(BASE)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
