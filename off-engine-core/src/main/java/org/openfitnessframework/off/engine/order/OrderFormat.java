package org.openfitnessframework.off.engine.order;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;

/**
 * The order format v1 artifact: one JSON Schema 2020-12 document with {@code $id} {@value #ID},
 * shipped with the engine, and its {@link ArtifactRef}.
 *
 * <p>The bytes never change for v1; an incompatible change is a new format id. Orders are the OFE's
 * own format; assessment requests are outside the OFF specification.
 *
 * @see <a href="https://github.com/open-fitness-framework/off-specification">OFF 0.3 §4.3, §5.2</a>
 */
public final class OrderFormat {

  /** The id of order format v1, also the value of an order's {@code format} member. */
  public static final String ID = "https://open-fitness-framework.org/ofe/order/v1";

  private static final String RESOURCE = "/artifacts/order-v1.schema.json";

  private static final OrderFormat V1 = load();

  private final byte[] bytes;
  private final ArtifactRef ref;

  private OrderFormat(byte[] bytes) {
    this.bytes = bytes;
    this.ref = new ArtifactRef(ID, Digests.sha256(bytes));
  }

  /**
   * Returns order format v1.
   *
   * @return the artifact
   */
  public static OrderFormat v1() {
    return V1;
  }

  /**
   * Returns the schema document.
   *
   * @return a fresh copy of the exact bytes
   */
  public byte[] bytes() {
    return bytes.clone();
  }

  /**
   * Returns the reference that pins the schema: {@code id} {@value #ID}, {@code digest} the SHA-256
   * of exactly {@link #bytes()}.
   *
   * @return the reference
   */
  public ArtifactRef ref() {
    return ref;
  }

  private static OrderFormat load() {
    try (InputStream in = OrderFormat.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + RESOURCE + " is missing from the engine");
      }
      return new OrderFormat(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
