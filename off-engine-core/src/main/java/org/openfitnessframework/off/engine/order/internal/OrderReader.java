package org.openfitnessframework.off.engine.order.internal;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.Validation;
import org.openfitnessframework.off.core.Violation;
import org.openfitnessframework.off.core.ViolationCode;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonPointer;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.json.OffJson;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.core.model.AssetBinding;
import org.openfitnessframework.off.core.model.Statement;
import org.openfitnessframework.off.core.value.Identifiers;
import org.openfitnessframework.off.core.value.Uris;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.EngineViolation;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.binding.BindingCode;
import org.openfitnessframework.off.engine.binding.internal.PathRules;
import org.openfitnessframework.off.engine.order.ManifestLocation;
import org.openfitnessframework.off.engine.order.Order;
import org.openfitnessframework.off.engine.order.OrderFormat;
import org.openfitnessframework.off.engine.order.OrderSnapshot;
import org.openfitnessframework.off.engine.order.OrderStatement;
import org.openfitnessframework.off.engine.order.SnapshotLocation;

/** Reads order documents (format v1) and reports every violation with a JSON Pointer. */
public final class OrderReader {

  private static final Set<String> ORDER_MEMBERS =
      Set.of("format", "snapshot", "profile", "statements", "corrects");
  private static final Set<String> SNAPSHOT_MEMBERS =
      Set.of("binding", "assetId", "representationId", "snapshotId", "location", "manifest");
  private static final Set<String> STATEMENT_MEMBERS = Set.of("id", "definition", "parameters");
  private static final List<String> IDS = List.of("assetId", "representationId", "snapshotId");
  private static final List<String> LOCATION_FORMS = List.of("path", "url", "files");
  private static final List<String> MANIFEST_FORMS = List.of("path", "url");

  private final Path baseFolder;
  private final List<EngineViolation> violations = new ArrayList<>();

  private OrderReader(Path baseFolder) {
    this.baseFolder = baseFolder;
  }

  /**
   * Reads an order document.
   *
   * @param bytes the document
   * @param baseFolder the folder relative paths are resolved against
   * @return the order or every violation
   */
  public static EngineValidation<Order> read(byte[] bytes, Path baseFolder) {
    Validation<JsonValue> json = OffJson.parse(bytes);
    if (!json.isValid()) {
      return EngineValidation.invalid(
          json.violations().stream()
              .map(v -> EngineViolation.of(v, EngineViolation.ORDER))
              .toList());
    }
    return read(json.value(), baseFolder);
  }

  /**
   * Reads an order from a JSON tree.
   *
   * @param json the order
   * @param baseFolder the folder relative paths are resolved against
   * @return the order or every violation
   */
  public static EngineValidation<Order> read(JsonValue json, Path baseFolder) {
    OrderReader reader = new OrderReader(baseFolder.toAbsolutePath());
    Order order = reader.order(json);
    return order == null || !reader.violations.isEmpty()
        ? EngineValidation.invalid(reader.violations)
        : EngineValidation.valid(order);
  }

  private @Nullable Order order(JsonValue json) {
    JsonObject root = object(json, "");
    if (root == null) {
      return null;
    }
    members(root, "", List.of("format", "snapshot"), ORDER_MEMBERS);
    JsonValue format = root.members().get("format");
    if (format != null) {
      String value = string(format, "/format");
      if (value != null && !value.equals(OrderFormat.ID)) {
        add(
            ViolationCode.INVALID_VALUE.name(),
            "/format",
            "format must be " + OrderFormat.ID + " (order format v1)");
      }
    }
    JsonValue snapshotJson = root.members().get("snapshot");
    OrderSnapshot snapshot = snapshotJson == null ? null : snapshot(snapshotJson);

    JsonValue profileJson = root.members().get("profile");
    JsonValue statementsJson = root.members().get("statements");
    ArtifactRef profile = null;
    List<OrderStatement> statements = List.of();
    if (profileJson != null && statementsJson != null) {
      add(
          OfeCode.CONFLICTING_MEMBERS.name(),
          "",
          "an order names either a profile or statements, not both");
    } else if (profileJson == null && statementsJson == null) {
      add(
          ViolationCode.MISSING_MEMBER.name(),
          "",
          "missing member profile or statements (exactly one is required)");
    }
    if (profileJson != null) {
      profile = artifactRef(profileJson, "/profile");
    }
    if (statementsJson != null) {
      statements = statements(statementsJson);
    }
    String corrects = null;
    JsonValue correctsJson = root.members().get("corrects");
    if (correctsJson != null) {
      corrects = string(correctsJson, "/corrects");
    }
    if (!violations.isEmpty() || snapshot == null) {
      return null;
    }
    return new Order(snapshot, profile, statements, corrects);
  }

  private @Nullable OrderSnapshot snapshot(JsonValue json) {
    String base = "/snapshot";
    JsonObject o = object(json, base);
    if (o == null) {
      return null;
    }
    members(o, base, List.of("location"), SNAPSHOT_MEMBERS);
    int before = violations.size();
    JsonValue bindingJson = o.members().get("binding");
    AssetBinding binding = null;
    @Nullable String[] ids = new String[IDS.size()];
    boolean anyId = false;
    for (String name : IDS) {
      anyId |= o.members().containsKey(name);
    }
    if (bindingJson != null) {
      Validation<AssetBinding> read = AssetBinding.read(bindingJson);
      addAll(read.violations(), base + "/binding");
      binding = read.isValid() ? read.value() : null;
      if (anyId) {
        add(
            OfeCode.CONFLICTING_MEMBERS.name(),
            base,
            "a snapshot has either a binding or the three ids, not both");
      }
    } else {
      for (int i = 0; i < IDS.size(); i++) {
        String name = IDS.get(i);
        JsonValue value = o.members().get(name);
        String pointer = JsonPointer.append(base, name);
        if (value == null) {
          add(
              ViolationCode.MISSING_MEMBER.name(),
              base,
              "missing member " + name + " (or a binding)");
          continue;
        }
        Validation<String> uri = Uris.checkAbsolute(value, pointer);
        addAll(uri.violations(), "");
        ids[i] = uri.isValid() ? uri.value() : null;
      }
    }
    SnapshotLocation location = location(o.members().get("location"), base + "/location");
    ManifestLocation manifest = null;
    JsonValue manifestJson = o.members().get("manifest");
    if (manifestJson != null) {
      if (bindingJson == null) {
        add(
            OfeCode.CONFLICTING_MEMBERS.name(),
            base + "/manifest",
            "a manifest can only be given together with a manifest binding");
      } else {
        manifest = manifestLocation(manifestJson, base + "/manifest");
      }
    }
    if (violations.size() > before || location == null) {
      return null;
    }
    return new OrderSnapshot(binding, ids[0], ids[1], ids[2], location, manifest);
  }

  private @Nullable SnapshotLocation location(@Nullable JsonValue json, String pointer) {
    if (json == null) {
      return null; // reported as a missing member
    }
    JsonObject o = object(json, pointer);
    if (o == null) {
      return null;
    }
    String form = form(o, pointer, LOCATION_FORMS);
    if (form == null) {
      return null;
    }
    JsonValue value = o.members().get(form);
    String inner = JsonPointer.append(pointer, form);
    return switch (form) {
      case "path" -> {
        Path path = path(value, inner);
        yield path == null ? null : new SnapshotLocation.Local(path);
      }
      case "url" -> {
        String url = url(value, inner);
        yield url == null ? null : new SnapshotLocation.Url(url);
      }
      default -> files(value, inner);
    };
  }

  private @Nullable ManifestLocation manifestLocation(JsonValue json, String pointer) {
    JsonObject o = object(json, pointer);
    if (o == null) {
      return null;
    }
    String form = form(o, pointer, MANIFEST_FORMS);
    if (form == null) {
      return null;
    }
    JsonValue value = o.members().get(form);
    String inner = JsonPointer.append(pointer, form);
    if (form.equals("path")) {
      Path path = path(value, inner);
      return path == null ? null : new ManifestLocation.Local(path);
    }
    String url = url(value, inner);
    return url == null ? null : new ManifestLocation.Url(url);
  }

  /** Exactly one of the forms; unknown members and several forms are violations. */
  private @Nullable String form(JsonObject o, String pointer, List<String> forms) {
    members(o, pointer, List.of(), Set.copyOf(forms));
    List<String> present = forms.stream().filter(o.members()::containsKey).toList();
    if (present.isEmpty()) {
      add(
          ViolationCode.MISSING_MEMBER.name(),
          pointer,
          "missing member "
              + String.join(", ", forms.subList(0, forms.size() - 1))
              + " or "
              + forms.get(forms.size() - 1)
              + " (exactly one is required)");
      return null;
    }
    if (present.size() > 1) {
      add(
          OfeCode.CONFLICTING_MEMBERS.name(),
          pointer,
          "a location has exactly one of " + String.join(", ", forms));
      return null;
    }
    return present.get(0);
  }

  private @Nullable String url(@Nullable JsonValue value, String pointer) {
    if (value == null) {
      return null;
    }
    String text = string(value, pointer);
    if (text == null) {
      return null;
    }
    boolean ok;
    try {
      URI uri = new URI(text);
      ok = uri.isAbsolute() && !uri.isOpaque() && uri.getRawAuthority() != null;
    } catch (URISyntaxException e) {
      ok = false;
    }
    if (!ok) {
      add(
          ViolationCode.INVALID_URI.name(),
          pointer,
          "url must be an absolute URL with a host, e.g. https://data.example.org/file.csv");
      return null;
    }
    return text;
  }

  private @Nullable SnapshotLocation files(@Nullable JsonValue value, String pointer) {
    if (value == null) {
      return null;
    }
    if (!(value instanceof JsonArray array)) {
      add(
          ViolationCode.WRONG_JSON_TYPE.name(),
          pointer,
          "expected an array, found " + value.jsonType());
      return null;
    }
    if (array.elements().isEmpty()) {
      add(ViolationCode.EMPTY_ARRAY.name(), pointer, "files must list at least one file");
      return null;
    }
    int before = violations.size();
    List<SnapshotLocation.RemoteFile> files = new ArrayList<>();
    Map<String, String> pointers = new HashMap<>();
    Map<String, List<String>> folded = new LinkedHashMap<>();
    for (int i = 0; i < array.elements().size(); i++) {
      String entry = JsonPointer.append(pointer, i);
      JsonObject o = object(array.elements().get(i), entry);
      if (o == null) {
        continue;
      }
      members(o, entry, List.of("path", "url"), Set.of("path", "url"));
      String path = null;
      JsonValue pathJson = o.members().get("path");
      if (pathJson != null) {
        path = string(pathJson, entry + "/path");
      }
      if (path != null) {
        String problem = PathRules.problem(path);
        if (problem != null) {
          add(ViolationCode.INVALID_PATH.name(), entry + "/path", problem);
          path = null;
        } else if (pointers.containsKey(path)) {
          add(
              ViolationCode.DUPLICATE_ENTRY.name(),
              entry + "/path",
              "the path occurs more than once");
          path = null;
        } else {
          pointers.put(path, entry + "/path");
          folded
              .computeIfAbsent(
                  path.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT), k -> new ArrayList<>())
              .add(path);
        }
      }
      String url = url(o.members().get("url"), entry + "/url");
      if (path != null && url != null) {
        files.add(new SnapshotLocation.RemoteFile(path, url));
      }
    }
    for (List<String> group : folded.values()) {
      if (group.size() > 1) {
        for (String path : group.subList(1, group.size())) {
          add(
              BindingCode.CASE_COLLISION.name(),
              pointers.getOrDefault(path, pointer),
              "the path differs only in case from " + group.get(0));
        }
      }
    }
    for (String path : pointers.keySet()) {
      for (int slash = path.indexOf('/'); slash > 0; slash = path.indexOf('/', slash + 1)) {
        if (pointers.containsKey(path.substring(0, slash))) {
          add(
              ViolationCode.INVALID_PATH.name(),
              pointers.getOrDefault(path, pointer),
              "the path lies inside " + path.substring(0, slash) + ", which is a file");
          break;
        }
      }
    }
    return violations.size() > before ? null : new SnapshotLocation.FileList(files);
  }

  private @Nullable Path path(@Nullable JsonValue value, String pointer) {
    if (value == null) {
      return null;
    }
    String text = string(value, pointer);
    if (text == null) {
      return null;
    }
    if (text.isEmpty() || text.indexOf('\0') >= 0) {
      add(ViolationCode.INVALID_VALUE.name(), pointer, "path must be a non-empty path");
      return null;
    }
    try {
      return baseFolder.resolve(text).normalize();
    } catch (InvalidPathException e) {
      add(ViolationCode.INVALID_VALUE.name(), pointer, "path is not a valid path");
      return null;
    }
  }

  private @Nullable ArtifactRef artifactRef(JsonValue json, String pointer) {
    Validation<ArtifactRef> ref = ArtifactRef.read(json);
    addAll(ref.violations(), pointer);
    return ref.isValid() ? ref.value() : null;
  }

  private List<OrderStatement> statements(JsonValue json) {
    String base = "/statements";
    if (!(json instanceof JsonArray array)) {
      add(
          ViolationCode.WRONG_JSON_TYPE.name(),
          base,
          "expected an array, found " + json.jsonType());
      return List.of();
    }
    if (array.elements().isEmpty()) {
      add(ViolationCode.EMPTY_ARRAY.name(), base, "statements must not be empty");
      return List.of();
    }
    List<OrderStatement> out = new ArrayList<>();
    for (int i = 0; i < array.elements().size(); i++) {
      String pointer = JsonPointer.append(base, i);
      JsonObject o = object(array.elements().get(i), pointer);
      if (o == null) {
        continue;
      }
      members(o, pointer, List.of("id", "definition", "parameters"), STATEMENT_MEMBERS);
      String id = null;
      JsonValue idJson = o.members().get("id");
      if (idJson != null) {
        Validation<String> checked = Identifiers.checkLocalId(idJson, pointer + "/id");
        addAll(checked.violations(), "");
        id = checked.isValid() ? checked.value() : null;
      }
      JsonValue definition = o.members().get("definition");
      JsonValue parameters = o.members().get("parameters");
      if (definition == null || parameters == null) {
        continue;
      }
      Map<String, JsonValue> statementJson = new LinkedHashMap<>();
      statementJson.put("definition", definition);
      statementJson.put("parameters", parameters);
      Validation<Statement> statement = Statement.read(new JsonObject(statementJson));
      addAll(statement.violations(), pointer);
      if (id != null && statement.isValid()) {
        out.add(
            new OrderStatement(id, statement.value().definition(), statement.value().parameters()));
      }
    }
    return List.copyOf(out);
  }

  // ------------------------------------------------------------------------------ helpers

  private @Nullable JsonObject object(JsonValue json, String pointer) {
    if (json instanceof JsonObject o) {
      return o;
    }
    add(
        ViolationCode.WRONG_JSON_TYPE.name(),
        pointer,
        "expected an object, found " + json.jsonType());
    return null;
  }

  private @Nullable String string(JsonValue json, String pointer) {
    if (json instanceof JsonString s) {
      return s.value();
    }
    add(
        ViolationCode.WRONG_JSON_TYPE.name(),
        pointer,
        "expected a string, found " + json.jsonType());
    return null;
  }

  private void members(JsonObject o, String pointer, List<String> required, Set<String> allowed) {
    for (String name : required) {
      if (!o.members().containsKey(name)) {
        add(ViolationCode.MISSING_MEMBER.name(), pointer, "missing member " + name);
      }
    }
    for (String name : o.members().keySet()) {
      if (!allowed.contains(name)) {
        add(
            ViolationCode.UNKNOWN_MEMBER.name(),
            JsonPointer.append(pointer, name),
            "unknown member " + printable(name));
      }
    }
  }

  private static String printable(String name) {
    String cut = name.length() > 64 ? name.substring(0, 64) + "…" : name;
    return cut.replaceAll("\\p{Cntrl}", "?");
  }

  private void addAll(List<Violation> list, String prefix) {
    for (Violation v : list) {
      add(v.code().name(), prefix + v.pointer(), v.message());
    }
  }

  private void add(String code, String pointer, String message) {
    violations.add(new EngineViolation(code, EngineViolation.ORDER, pointer, message));
  }
}
