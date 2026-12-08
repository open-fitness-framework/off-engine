package org.openfitnessframework.off.engine.runner.worker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.engine.OfeCode;
import org.openfitnessframework.off.engine.Problem;
import org.openfitnessframework.off.engine.runner.internal.MessageChannel.ProtocolException;

/**
 * The internal worker protocol (PROJ-20): JSON lines over the worker's Unix socket. Not versioned
 * publicly; runner and worker always come from the same binary.
 *
 * <ul>
 *   <li>startup (runner to worker, on standard input, then closed): {@code token}, {@code socket},
 *       {@code mode} ({@value #JOB} or {@value #VERIFY}), {@code source}, {@code builtIn} (class
 *       names) or {@code jar} ({@code fileName}, {@code path}, {@code sha256}), {@code
 *       artifactDirectories};
 *   <li>{@value #HELLO} (worker to runner, first): {@code token};
 *   <li>{@value #LOAD} (runner to worker, once all workers of the job are connected): optional
 *       {@code snapshot} ({@code root}, {@code files}); answered by {@value #LOADED} with {@code
 *       problems} (empty when the source loaded);
 *   <li>{@value #EXECUTE}: {@code id}, {@code statement}, {@code outputDir}, {@code deadline};
 *       answered by {@value #RESULT}: {@code id} and {@code response} or {@code status} ({@code
 *       crashed}, {@code noResult}) with {@code cause};
 *   <li>{@value #CANCEL}: {@code id}; the statement is abandoned, no answer;
 *   <li>{@value #VALIDATE}: {@code id}, {@code subject}, {@code assessment}, {@code evidence},
 *       {@code records}; answered by {@value #VALIDATED}: {@code id} and {@code records}, each
 *       {@code id}, {@code violations} and, when the plug-in threw, {@code failure}.
 * </ul>
 */
final class WorkerMessages {

  static final String JOB = "job";
  static final String VERIFY = "verify";
  static final String BUILT_IN_CLASSES = "builtIn";
  static final String HELLO = "hello";
  static final String LOAD = "load";
  static final String LOADED = "loaded";
  static final String EXECUTE = "execute";
  static final String RESULT = "result";
  static final String CANCEL = "cancel";
  static final String VALIDATE = "validate";
  static final String VALIDATED = "validated";

  private WorkerMessages() {}

  static JsonObject message(String type, Map<String, JsonValue> members) {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("type", new JsonString(type));
    m.putAll(members);
    return new JsonObject(m);
  }

  static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().map(v -> (JsonValue) new JsonString(v)).toList());
  }

  static JsonArray problems(List<Problem> problems) {
    List<JsonValue> list = new ArrayList<>();
    for (Problem p : problems) {
      Map<String, JsonValue> m = new LinkedHashMap<>();
      m.put("code", new JsonString(p.code().name()));
      m.put("source", new JsonString(p.source()));
      m.put("message", new JsonString(p.message()));
      list.add(new JsonObject(m));
    }
    return new JsonArray(list);
  }

  static List<Problem> readProblems(JsonObject message) throws ProtocolException {
    List<Problem> problems = new ArrayList<>();
    for (JsonValue v : array(message, "problems")) {
      if (!(v instanceof JsonObject p)) {
        throw new ProtocolException("a problem is not an object");
      }
      OfeCode code;
      try {
        code = OfeCode.valueOf(string(p, "code"));
      } catch (IllegalArgumentException e) {
        throw new ProtocolException("an unknown problem code");
      }
      problems.add(new Problem(code, string(p, "source"), string(p, "message")));
    }
    return problems;
  }

  static String type(JsonObject message) throws ProtocolException {
    return string(message, "type");
  }

  static String string(JsonObject object, String name) throws ProtocolException {
    if (!(object.members().get(name) instanceof JsonString s)) {
      throw new ProtocolException("member " + name + " is not a string");
    }
    return s.value();
  }

  static @Nullable String optionalString(JsonObject object, String name) throws ProtocolException {
    JsonValue value = object.members().get(name);
    if (value == null) {
      return null;
    }
    if (!(value instanceof JsonString s)) {
      throw new ProtocolException("member " + name + " is not a string");
    }
    return s.value();
  }

  static JsonObject object(JsonObject object, String name) throws ProtocolException {
    if (!(object.members().get(name) instanceof JsonObject o)) {
      throw new ProtocolException("member " + name + " is not an object");
    }
    return o;
  }

  static List<JsonValue> array(JsonObject object, String name) throws ProtocolException {
    if (!(object.members().get(name) instanceof JsonArray a)) {
      throw new ProtocolException("member " + name + " is not an array");
    }
    return a.elements();
  }

  static List<String> stringArray(JsonObject object, String name) throws ProtocolException {
    List<String> values = new ArrayList<>();
    for (JsonValue v : array(object, name)) {
      if (!(v instanceof JsonString s)) {
        throw new ProtocolException("an element of " + name + " is not a string");
      }
      values.add(s.value());
    }
    return values;
  }
}
