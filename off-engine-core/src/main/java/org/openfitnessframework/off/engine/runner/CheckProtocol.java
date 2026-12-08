package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.ExternalCheckProtocol;

/**
 * An external check protocol artifact: one JSON Schema 2020-12 document per version that defines
 * the request, the response and the declaration, shipped with the engine, and its {@link
 * ArtifactRef}. Version 1 (PROJ-11) has {@code $id} {@value #ID}, version 2 (PROJ-24, artifact
 * access) {@value #V2_ID}.
 *
 * <p>The bytes of a version never change; an incompatible change is a new protocol id.
 */
public final class CheckProtocol {

  /** The id of protocol v1, also the value of {@code protocol} in every v1 protocol document. */
  public static final String ID = ExternalCheckProtocol.V1;

  /** The id of protocol v2, also the value of {@code protocol} in every v2 protocol document. */
  public static final String V2_ID = ExternalCheckProtocol.V2;

  private static final CheckProtocol V1 = load(1, ID, "/artifacts/check-protocol-v1.schema.json");
  private static final CheckProtocol V2 =
      load(2, V2_ID, "/artifacts/check-protocol-v2.schema.json");

  private final int version;
  private final byte[] bytes;
  private final ArtifactRef ref;

  private CheckProtocol(int version, String id, byte[] bytes) {
    this.version = version;
    this.bytes = bytes;
    this.ref = new ArtifactRef(id, Digests.sha256(bytes));
  }

  /**
   * Returns protocol v1.
   *
   * @return the artifact
   */
  public static CheckProtocol v1() {
    return V1;
  }

  /**
   * Returns protocol v2.
   *
   * @return the artifact
   */
  public static CheckProtocol v2() {
    return V2;
  }

  /**
   * Returns a protocol by its version number.
   *
   * @param version 1 or 2
   * @return the artifact, or empty for another number
   */
  public static Optional<CheckProtocol> of(int version) {
    return switch (version) {
      case 1 -> Optional.of(V1);
      case 2 -> Optional.of(V2);
      default -> Optional.empty();
    };
  }

  /**
   * Returns a protocol by its id.
   *
   * @param id a protocol id
   * @return the artifact, or empty if this OFE does not speak it
   */
  public static Optional<CheckProtocol> byId(String id) {
    if (ID.equals(id)) {
      return Optional.of(V1);
    }
    if (V2_ID.equals(id)) {
      return Optional.of(V2);
    }
    return Optional.empty();
  }

  /**
   * The version number.
   *
   * @return 1 or 2
   */
  public int version() {
    return version;
  }

  /**
   * The protocol id, the schema's {@code $id}.
   *
   * @return the id
   */
  public String id() {
    return ref.id();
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
   * Returns the reference that pins the schema: {@code id} the protocol id, {@code digest} the
   * SHA-256 of exactly {@link #bytes()}.
   *
   * @return the reference
   */
  public ArtifactRef ref() {
    return ref;
  }

  private static CheckProtocol load(int version, String id, String resource) {
    try (InputStream in = CheckProtocol.class.getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException("resource " + resource + " is missing from the engine");
      }
      return new CheckProtocol(version, id, in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
