package org.openfitnessframework.off.engine.order;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.EngineValidation;
import org.openfitnessframework.off.engine.order.internal.OrderReader;

/**
 * An assessment order in format v1 ({@value OrderFormat#ID}): which snapshot to assess and against
 * what, exactly one of a fitness profile or explicit statements, and optionally the report it
 * corrects.
 *
 * @param snapshot the snapshot
 * @param profile the profile reference, or {@code null} for an order with statements
 * @param statements the explicit statements; empty for an order with a profile
 * @param corrects the id of the report this one corrects, or {@code null}
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §5.2,
 *     §10.2</a>
 */
public record Order(
    OrderSnapshot snapshot,
    @Nullable ArtifactRef profile,
    List<OrderStatement> statements,
    @Nullable String corrects) {

  /**
   * Checks that exactly one of profile and statements is given.
   *
   * @throws IllegalArgumentException if both or neither are given
   */
  public Order {
    Objects.requireNonNull(snapshot, "snapshot");
    statements = List.copyOf(statements);
    if ((profile == null) == statements.isEmpty()) {
      throw new IllegalArgumentException("exactly one of profile and statements is required");
    }
  }

  /**
   * Reads an order document.
   *
   * <p>Violation codes (input {@code order}, JSON Pointers into the order): the strict JSON reader
   * codes of off-core, {@code WRONG_JSON_TYPE}, {@code MISSING_MEMBER}, {@code UNKNOWN_MEMBER},
   * {@code INVALID_VALUE} (another {@code format}, an empty path), {@code EMPTY_ARRAY}, {@code
   * CONFLICTING_MEMBERS} (both {@code profile} and {@code statements}, a binding together with ids,
   * a manifest without a binding), and the codes of off-core's {@code ArtifactRef}, {@code
   * AssetBinding} and {@code Statement} (e.g. {@code INVALID_URI}, {@code INVALID_DIGEST}, {@code
   * NOT_AN_INTEGER}); {@code INVALID_LOCAL_ID} for a statement id.
   *
   * @param bytes the document
   * @param baseFolder the folder relative paths are resolved against (the folder of the order file)
   * @return the order, or every violation
   */
  public static EngineValidation<Order> read(byte[] bytes, Path baseFolder) {
    return OrderReader.read(bytes, baseFolder);
  }

  /**
   * Reads an order from a JSON tree; see {@link #read(byte[], Path)}.
   *
   * @param json the order
   * @param baseFolder the folder relative paths are resolved against
   * @return the order, or every violation
   */
  public static EngineValidation<Order> read(JsonValue json, Path baseFolder) {
    return OrderReader.read(json, baseFolder);
  }
}
