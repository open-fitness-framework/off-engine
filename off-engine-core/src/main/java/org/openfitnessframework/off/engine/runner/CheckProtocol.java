package org.openfitnessframework.off.engine.runner;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.model.ArtifactRef;
import org.openfitnessframework.off.engine.spi.ExternalCheckProtocol;

/**
 * The external check protocol v1 artifact (PROJ-11): one JSON Schema 2020-12 document with {@code
 * $id} {@value #ID} that defines the request, the response and the declaration, shipped with the
 * engine, and its {@link ArtifactRef}.
 *
 * <p>The bytes never change for v1; an incompatible change is a new protocol id.
 */
public final class CheckProtocol {

  /** The id of protocol v1, also the value of {@code protocol} in every protocol document. */
  public static final String ID = ExternalCheckProtocol.V1;

  private static final String RESOURCE = "/artifacts/check-protocol-v1.schema.json";

  private static final CheckProtocol V1 = load();

  private final byte[] bytes;
  private final ArtifactRef ref;

  private CheckProtocol(byte[] bytes) {
    this.bytes = bytes;
    this.ref = new ArtifactRef(ID, Digests.sha256(bytes));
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

  private static CheckProtocol load() {
    try (InputStream in = CheckProtocol.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new IllegalStateException("resource " + RESOURCE + " is missing from the engine");
      }
      return new CheckProtocol(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
